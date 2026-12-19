package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.BuyFillAccounting;
import com.dkdkinin.smartflipper.market.FlipPlanBuilder;
import com.dkdkinin.smartflipper.market.GrandExchangeTax;
import com.dkdkinin.smartflipper.market.FiveMinuteSnapshot;
import com.dkdkinin.smartflipper.market.OpportunityCalculator;
import com.dkdkinin.smartflipper.market.PriceSnapshot;
import com.dkdkinin.smartflipper.market.MarketScanner;
import com.dkdkinin.smartflipper.market.OfferLifecycle;
import com.dkdkinin.smartflipper.market.OfferRetryPolicy;
import com.dkdkinin.smartflipper.market.Opportunity;
import com.dkdkinin.smartflipper.market.WikiPriceClient;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.ScriptPauseController;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates one bounded flip from a dedicated worker thread. Every blocking
 * wait and every GE action cooperates with Microbot's global manual-pause control.
 */
final class FlipExecutionCoordinator {
    enum Status {
        COMPLETE,
        NO_FILL,
        INVENTORY_HELD,
        PARTIAL_UNSOLD,
        PROFIT_FLOOR_BREACH,
        RECOVERY_REQUIRED,
        FAILED
    }

    private final GrandExchangeReadOnlyGateway gateway;
    private final GrandExchangeOfferSubmitter submitter;
    private final GrandExchangeOwnedOfferController controller;
    private final WikiPriceClient priceClient;
    private final long maxQuoteAgeSeconds;
    private final long minimumVolume5m;
    private final double minimumReturnPercent;
    private final double retryAdjustmentPercent;
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);

    FlipExecutionCoordinator(GrandExchangeReadOnlyGateway gateway,
                             GrandExchangeOfferSubmitter submitter,
                             GrandExchangeOwnedOfferController controller,
                             WikiPriceClient priceClient,
                             long maxQuoteAgeSeconds,
                             long minimumVolume5m,
                             double minimumReturnPercent,
                             double retryAdjustmentPercent) {
        if (gateway == null || submitter == null || controller == null || priceClient == null
                || maxQuoteAgeSeconds <= 0 || minimumVolume5m < 0
                || !Double.isFinite(minimumReturnPercent) || minimumReturnPercent < 0
                || minimumReturnPercent > 100 || !Double.isFinite(retryAdjustmentPercent)
                || retryAdjustmentPercent <= 0 || retryAdjustmentPercent > 5) {
            throw new IllegalArgumentException("invalid execution coordinator dependencies or limits");
        }
        this.gateway = gateway;
        this.submitter = submitter;
        this.controller = controller;
        this.priceClient = priceClient;
        this.maxQuoteAgeSeconds = maxQuoteAgeSeconds;
        this.minimumVolume5m = minimumVolume5m;
        this.minimumReturnPercent = minimumReturnPercent;
        this.retryAdjustmentPercent = retryAdjustmentPercent;
    }

    void requestStop() {
        stopRequested.set(true);
    }

    ExecutionResult executeOne(FlipPlanBuilder.Plan plan, long minimumNetProfitPerItem) {
        if (!awaitResumeOrStop()) {
            return ExecutionResult.failed(Status.FAILED, "Execution paused or plugin is shutting down before a new offer.");
        }
        if (plan == null || minimumNetProfitPerItem < 0) {
            return ExecutionResult.failed(Status.FAILED, "Invalid flip plan.");
        }
        if (Microbot.getClient() == null || Microbot.getClientThread() == null
                || Microbot.getClient().isClientThread()) {
            return ExecutionResult.failed(Status.FAILED, "Execution must run on a worker thread.");
        }
        if (!Microbot.isLoggedIn()) {
            return ExecutionResult.failed(Status.FAILED, "Waiting for a logged-in game session.");
        }

        Opportunity initial = freshOpportunity(plan.opportunity().itemId());
        if (initial == null) {
            return ExecutionResult.failed(Status.FAILED, "No fresh market quote is available for this item.");
        }
        if (!awaitResumeOrStop()) {
            return ExecutionResult.failed(Status.FAILED, "Execution paused or plugin is shutting down before buy submission.");
        }
        long currentNetPerItem = initial.estimatedSellPrice() - initial.estimatedTax()
                - initial.estimatedBuyPrice();
        if (currentNetPerItem < minimumNetProfitPerItem
                || initial.estimatedNetProfitPerItem() < minimumNetProfitPerItem
                || initial.estimatedBuyPrice() > Integer.MAX_VALUE
                || initial.estimatedSellPrice() > Integer.MAX_VALUE) {
            return ExecutionResult.failed(Status.FAILED, "Fresh prices no longer meet the minimum-profit rule.");
        }
        long buyQuantity = Math.min(plan.quantity(),
                Math.min(initial.estimatedBuyLimit(), plan.maximumSpend() / initial.estimatedBuyPrice()));
        if (buyQuantity <= 0 || buyQuantity > Integer.MAX_VALUE) {
            return ExecutionResult.failed(Status.FAILED, "Fresh buy price is outside the available capital budget.");
        }

        if (!awaitResumeOrStop()) {
            return ExecutionResult.failed(Status.FAILED, "Execution paused or shutdown requested before buy submission.");
        }
        GrandExchangeOfferSubmitter.PlacementResult buyPlacement = submitter.placeBuy(
                initial.itemName(), initial.itemId(),
                Math.toIntExact(buyQuantity), Math.toIntExact(initial.estimatedBuyPrice()));
        if (!buyPlacement.isConfirmed()) {
            return ExecutionResult.failed(
                    buyPlacement.isActionAttempted() ? Status.RECOVERY_REQUIRED : Status.FAILED,
                    buyPlacement.getMessage());
        }

        // Slot selection, placement and verification are owned by the submitter.
        // Start the lifecycle only after it returns the exact confirmed slot.
        OfferLifecycle lifecycle = new OfferLifecycle(
                initial.itemId(), buyPlacement.getSlot(), buyQuantity);
        if (!lifecycle.startBuy(nextTimestamp(lifecycle))) {
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                    "Buy offer was placed, but its lifecycle could not be initialized.");
        }

        if (!waitForOfferFillOrTimeout(buyPlacement.getSlot(), initial.itemId(), false,
                buyQuantity, plan.initialWaitSeconds())) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                    "Buy offer identity changed or monitoring was interrupted; inspect the GE.");
        }
        if (!lifecycle.requestBuyCancel(nextTimestamp(lifecycle))) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Could not transition buy offer to cancellation.");
        }

        if (!awaitResumeOrStop()) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Paused or shutting down before buy collection; offer remains tracked.");
        }
        GrandExchangeOwnedOfferController.Result buyCollection =
                controller.cancelAndCollect(buyPlacement.getSlot(), initial.itemId(),
                        com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.BUY);
        if (!buyCollection.isSuccess()) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, buyCollection.getMessage());
        }
        if (!lifecycle.confirmBuyCancelled(buyPlacement.getSlot(), 0, true,
                buyCollection.getFilledQuantity(), buyCollection.getTransactedGp(), nextTimestamp(lifecycle))) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Final buy fill did not reconcile.");
        }

        if (buyCollection.getFilledQuantity() == 0) {
            if (stopRequested.get()) {
                return new ExecutionResult(Status.NO_FILL, 0, 0, 0, 0, 0,
                        "Shutdown requested; the empty buy offer was cleared without retry.");
            }
            Opportunity retryQuote = freshOpportunity(initial.itemId());
            if (retryQuote != null && !stopRequested.get()) {
                OptionalLong adjustedBuyPrice = OfferRetryPolicy.buyRetryPrice(initial.itemName(),
                        initial.estimatedBuyPrice(), retryQuote.estimatedSellPrice(),
                        retryAdjustmentPercent, minimumNetProfitPerItem);
                if (adjustedBuyPrice.isPresent()) {
                    long retryPrice = Math.max(adjustedBuyPrice.getAsLong(),
                            retryQuote.estimatedBuyPrice());
                    long retryNetPerItem = retryQuote.estimatedSellPrice()
                            - retryQuote.estimatedTax() - retryPrice;
                    long retryBudget = Math.min(plan.maximumSpend(),
                            buyCollection.getGpBalanceAfter());
                    long retryQuantity = retryPrice > 0
                            ? Math.min(plan.quantity(), Math.min(retryQuote.estimatedBuyLimit(),
                                    retryBudget / retryPrice))
                            : 0;
                    if (retryNetPerItem >= minimumNetProfitPerItem
                            && retryPrice <= Integer.MAX_VALUE
                            && retryQuote.estimatedSellPrice() <= Integer.MAX_VALUE
                            && retryQuantity > 0 && retryQuantity <= Integer.MAX_VALUE) {
                        if (stopRequested.get()) {
                            return new ExecutionResult(Status.NO_FILL, 0, 0, 0, 0, 0,
                                    "Shutdown requested before the bounded buy retry.");
                        }
                        if (!awaitResumeOrStop()) {
                            return ExecutionResult.failed(Status.NO_FILL, "Paused or shutting down before the bounded buy retry.");
                        }
                        GrandExchangeOfferSubmitter.PlacementResult retryPlacement =
                                submitter.placeBuy(retryQuote.itemName(), retryQuote.itemId(),
                                        (int) retryQuantity, (int) retryPrice);
                        if (!retryPlacement.isConfirmed()) {
                            return ExecutionResult.failed(
                                    retryPlacement.isActionAttempted()
                                            ? Status.RECOVERY_REQUIRED : Status.NO_FILL,
                                    retryPlacement.getMessage());
                        }
                        OfferLifecycle retryLifecycle = new OfferLifecycle(
                                retryQuote.itemId(), retryPlacement.getSlot(), retryQuantity);
                        if (!retryLifecycle.startBuy(nextTimestamp(retryLifecycle))) {
                            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                                    "Buy retry was placed, but its lifecycle could not be initialized.");
                        }
                        if (!waitForOfferFillOrTimeout(retryPlacement.getSlot(), retryQuote.itemId(),
                                false, retryQuantity, OfferRetryPolicy.BUY_RETRY_WAIT_SECONDS)
                                || !retryLifecycle.requestBuyCancel(nextTimestamp(retryLifecycle))) {
                            retryLifecycle.requireRecovery();
                            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                                    "Bounded buy retry was interrupted before cancellation.");
                        }
                        if (!awaitResumeOrStop()) {
                            retryLifecycle.requireRecovery();
                            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Paused or shutting down before buy-retry collection.");
                        }
                        GrandExchangeOwnedOfferController.Result retryCollection =
                                controller.cancelAndCollect(retryPlacement.getSlot(), retryQuote.itemId(),
                                        com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.BUY);
                        if (!retryCollection.isSuccess()
                                || !retryLifecycle.confirmBuyCancelled(retryPlacement.getSlot(), 0, true,
                                        retryCollection.getFilledQuantity(),
                                        retryCollection.getTransactedGp(), nextTimestamp(retryLifecycle))) {
                            retryLifecycle.requireRecovery();
                            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                                    retryCollection.isSuccess()
                                            ? "Buy retry fills did not reconcile."
                                            : retryCollection.getMessage());
                        }
                        if (retryCollection.getFilledQuantity() > 0) {
                            lifecycle = retryLifecycle;
                            buyCollection = retryCollection;
                            buyQuantity = retryQuantity;
                            initial = retryQuote;
                        } else {
                            return new ExecutionResult(Status.NO_FILL, 0, 0, 0, 0, 0,
                                    "Both bounded buy attempts were cleared without a fill.");
                        }
                    }
                }
            }
            if (buyCollection.getFilledQuantity() == 0) {
                return new ExecutionResult(Status.NO_FILL, 0, 0, 0, 0, 0,
                        "No items were bought; the owned offer was cleared and its slot released.");
            }
        }
        if (!lifecycle.confirmBuyCollected(buyCollection.getItemQuantityDelta(), nextTimestamp(lifecycle))) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Collected buy quantity did not match actual fills.");
        }

        if (stopRequested.get()) {
            return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                    "Buy completed and items were collected; shutdown requested before selling.");
        }

        BuyFillAccounting buyAccounting;
        try {
            buyAccounting = new BuyFillAccounting(buyQuantity,
                    buyCollection.getFilledQuantity(), buyCollection.getTransactedGp());
        } catch (IllegalArgumentException invalidFill) {
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, "Actual buy accounting was invalid.");
        }
        long actualBuyCostPerItem = buyAccounting.averageUnitCostRoundedUp();

        Opportunity freshSellQuote = freshSellOpportunity(initial.itemName(), initial.itemId());
        if (freshSellQuote == null) {
            return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                    "Items are safely collected, but no fresh sell quote passed the market filters.");
        }
        long firstSellPrice = freshSellQuote.estimatedSellPrice();
        if (!safeSellPrice(initial.itemName(), firstSellPrice, actualBuyCostPerItem,
                minimumNetProfitPerItem)) {
            return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                    "Fresh sell price does not preserve the minimum after-tax profit; inventory left untouched.");
        }
        if (stopRequested.get()) {
            return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                    "Shutdown requested; bought items remain safely in inventory.");
        }

        BatchResult firstSell = runSellBatch(lifecycle, initial.itemName(), initial.itemId(),
                buyCollection.getFilledQuantity(), firstSellPrice, plan.initialWaitSeconds());
        if (!firstSell.success) {
            if (firstSell.stopped) {
                return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                        firstSell.message);
            }
            lifecycle.requireRecovery();
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, firstSell.message);
        }

        if (lifecycle.remainingInventory() > 0 && !stopRequested.get()) {
            Opportunity retryQuote = freshSellOpportunity(initial.itemName(), initial.itemId());
            if (retryQuote != null && !stopRequested.get()) {
                OptionalLong adjusted = OfferRetryPolicy.sellRetryPrice(initial.itemName(),
                        firstSellPrice, actualBuyCostPerItem, retryAdjustmentPercent,
                        minimumNetProfitPerItem);
                if (adjusted.isPresent()) {
                    long retryPrice = Math.min(adjusted.getAsLong(), retryQuote.estimatedSellPrice());
                    if (safeSellPrice(initial.itemName(), retryPrice, actualBuyCostPerItem,
                            minimumNetProfitPerItem)) {
                        BatchResult retry = runSellBatch(lifecycle, initial.itemName(), initial.itemId(),
                                lifecycle.remainingInventory(), retryPrice,
                                OfferRetryPolicy.FINAL_WAIT_SECONDS);
                        if (!retry.success && !retry.stopped) {
                            lifecycle.requireRecovery();
                            return ExecutionResult.failed(Status.RECOVERY_REQUIRED, retry.message);
                        }
                    }
                }
            }
        }

        long sold = lifecycle.sellFilled();
        long proceeds = lifecycle.sellReceivedGp();
        long spent = lifecycle.buySpentGp();
        long cashflow = proceeds - spent;
        long remaining = lifecycle.remainingInventory();
        if (remaining > 0) {
            return new ExecutionResult(Status.PARTIAL_UNSOLD, buyCollection.getFilledQuantity(),
                    sold, spent, proceeds, remaining,
                    "One bounded sell retry completed. Residual items remain in inventory.");
        }
        long requiredNetProfit;
        try {
            requiredNetProfit = Math.multiplyExact(minimumNetProfitPerItem,
                    buyCollection.getFilledQuantity());
        } catch (ArithmeticException overflow) {
            requiredNetProfit = Long.MAX_VALUE;
        }
        if (cashflow < requiredNetProfit) {
            return new ExecutionResult(Status.PROFIT_FLOOR_BREACH,
                    buyCollection.getFilledQuantity(), sold, spent, proceeds, 0,
                    "Flip completed, but actual net GP fell below the configured profit floor. Net cash flow: "
                            + cashflow + " GP.");
        }
        return new ExecutionResult(Status.COMPLETE, buyCollection.getFilledQuantity(),
                sold, spent, proceeds, 0,
                "Flip completed. Net GP is based on actual collected coins, not estimated prices. Net cash flow: "
                        + cashflow + " GP.");
    }

    private BatchResult runSellBatch(OfferLifecycle lifecycle, String itemName, int itemId,
                                     long quantity, long price, int waitSeconds) {
        if (stopRequested.get()) {
            return BatchResult.stopped("Shutdown requested before sell offer placement; items remain in inventory.");
        }
        if (quantity <= 0 || quantity > Integer.MAX_VALUE || price <= 0 || price > Integer.MAX_VALUE) {
            return BatchResult.failed("Sell quantity or price is outside Microbot's supported range.");
        }
        if (!awaitResumeOrStop()) {
            return BatchResult.stopped("Paused or shutting down before sell offer placement; items remain in inventory.");
        }
        GrandExchangeOfferSubmitter.PlacementResult placement = submitter.placeSell(
                itemName, itemId, (int) quantity, (int) price);
        if (!placement.isConfirmed()) return BatchResult.failed(placement.getMessage());
        if (!lifecycle.startSell(placement.getSlot(), nextTimestamp(lifecycle))) {
            return BatchResult.failed("Could not register the sell offer in the lifecycle.");
        }
        if (!waitForOfferFillOrTimeout(placement.getSlot(), itemId, true,
                quantity, waitSeconds)) {
            return BatchResult.failed("Sell offer identity changed or monitoring was interrupted; inspect the GE.");
        }
        if (!lifecycle.requestSellCancel(nextTimestamp(lifecycle))) {
            return BatchResult.failed("Could not transition sell offer to cancellation.");
        }

        if (!awaitResumeOrStop()) {
            return BatchResult.stopped("Paused or shutting down before sell collection; offer remains tracked.");
        }
        GrandExchangeOwnedOfferController.Result collection = controller.cancelAndCollect(
                placement.getSlot(), itemId,
                com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL);
        if (!collection.isSuccess()) return BatchResult.failed(collection.getMessage());

        if (!lifecycle.confirmSellCancelled(placement.getSlot(), 0, true,
                collection.getFilledQuantity(), collection.getTransactedGp(),
                collection.getItemQuantityDelta(), nextTimestamp(lifecycle))) {
            return BatchResult.failed("Final sell fill or returned inventory did not reconcile.");
        }
        if (!lifecycle.confirmSellCollected(collection.getItemQuantityDelta(),
                collection.getGpDelta(), nextTimestamp(lifecycle))) {
            return BatchResult.failed("Collected net GP or residual inventory did not reconcile.");
        }
        return new BatchResult(true, false, "Sell batch collected.");
    }

    private Opportunity freshOpportunity(int itemId) {
        try {
            boolean membersWorld = Microbot.getClient() != null
                    && Microbot.getClient().getWorldType().contains(net.runelite.api.WorldType.MEMBERS);
            List<Opportunity> fresh = new MarketScanner(priceClient,
                    maxQuoteAgeSeconds, minimumVolume5m, minimumReturnPercent)
                    .scan(Long.MAX_VALUE, null, membersWorld);
            return fresh.stream().filter(item -> item.itemId() == itemId).findFirst().orElse(null);
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Selling already-owned stock must not depend on buy-side discovery filters
     * such as the one-hour liquidity threshold or a fresh buy opportunity.
     * Use fresh two-sided prices and current five-minute activity only.
     */
    private Opportunity freshSellOpportunity(String itemName, int itemId) {
        try {
            PriceSnapshot latest = priceClient.fetchLatest().get(itemId);
            FiveMinuteSnapshot activity = priceClient.fetchFiveMinuteSnapshots().get(itemId);
            if (latest == null || activity == null || activity.balancedVolume() < 1) {
                return null;
            }
            PriceSnapshot conservative = activity.applyConservativeBounds(latest);
            if (conservative == null) return null;
            return OpportunityCalculator.calculate(itemName, conservative, Long.MAX_VALUE,
                    activity.balancedVolume(), maxQuoteAgeSeconds, 1, 0.0d).orElse(null);
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return null;
        }
    }

    private boolean safeSellPrice(String itemName, long sellPrice, long actualBuyCost,
                                  long minimumNetProfitPerItem) {
        if (sellPrice <= 0 || sellPrice > Integer.MAX_VALUE) return false;
        long tax = GrandExchangeTax.calculate(itemName, sellPrice);
        return sellPrice - tax - actualBuyCost >= minimumNetProfitPerItem;
    }

    /**
     * Monitor an exact newly placed offer and move on as soon as it is fully
     * filled. Partially filled offers retain their normal maximum wait window.
     * Any slot identity change fails closed so we never cancel an unrelated offer.
     */
    private boolean waitForOfferFillOrTimeout(int slot, int itemId, boolean selling,
                                               long requestedQuantity, int maximumWaitSeconds) {
        if (slot < 0 || slot > 7 || itemId <= 0 || requestedQuantity <= 0) return false;
        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(Math.max(1, maximumWaitSeconds));
        while (System.nanoTime() < deadline) {
            if (!awaitResumeOrStop()) return false;
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
            if (snapshot.isPresent()) {
                GrandExchangeReadOnlyGateway.SlotSnapshot offer = snapshot.get().get(slot);
                if (!offer.isOccupied() || offer.getItemId() != itemId
                        || offer.isSelling() != selling
                        || offer.getTotalQuantity() != requestedQuantity) {
                    return false;
                }
                if (offer.getFilledQuantity() >= requestedQuantity
                        || isTerminalOfferState(offer.getState())) {
                    return true;
                }
            }
            try {
                TimeUnit.MILLISECONDS.sleep(250);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /**
     * Custom executor threads do not inherit Microbot's Script-loop pause.
     * Await resume only from this worker thread, never the client/UI thread.
     */
    private boolean awaitResumeOrStop() {
        return !stopRequested.get() && ScriptPauseController.awaitResume() && !stopRequested.get();
    }

    private boolean isTerminalOfferState(String state) {
        return "BOUGHT".equals(state) || "SOLD".equals(state)
                || "CANCELLED_BUY".equals(state) || "CANCELLED_SELL".equals(state);
    }

    private long nextTimestamp(OfferLifecycle lifecycle) {
        return Math.max(System.currentTimeMillis(), lifecycle.lastObservationMillis() + 1);
    }

    private ExecutionResult inventoryHeld(OfferLifecycle lifecycle, long spent, String message) {
        return new ExecutionResult(Status.INVENTORY_HELD, lifecycle.buyFilled(),
                lifecycle.sellFilled(), spent, lifecycle.sellReceivedGp(),
                lifecycle.remainingInventory(), message);
    }

    private static final class BatchResult {
        private final boolean success;
        private final boolean stopped;
        private final String message;

        private BatchResult(boolean success, boolean stopped, String message) {
            this.success = success;
            this.stopped = stopped;
            this.message = message;
        }

        private static BatchResult failed(String message) {
            return new BatchResult(false, false, message);
        }

        private static BatchResult stopped(String message) {
            return new BatchResult(false, true, message);
        }
    }

    static final class ExecutionResult {
        private final Status status;
        private final long boughtQuantity;
        private final long soldQuantity;
        private final long spentGp;
        private final long netProceedsGp;
        private final long remainingInventory;
        private final String message;

        private ExecutionResult(Status status, long boughtQuantity, long soldQuantity,
                                long spentGp, long netProceedsGp, long remainingInventory,
                                String message) {
            this.status = status;
            this.boughtQuantity = boughtQuantity;
            this.soldQuantity = soldQuantity;
            this.spentGp = spentGp;
            this.netProceedsGp = netProceedsGp;
            this.remainingInventory = remainingInventory;
            this.message = message;
        }

        private static ExecutionResult failed(Status status, String message) {
            return new ExecutionResult(status, 0, 0, 0, 0, 0, message);
        }

        Status getStatus() { return status; }
        long getBoughtQuantity() { return boughtQuantity; }
        long getSoldQuantity() { return soldQuantity; }
        long getSpentGp() { return spentGp; }
        long getNetProceedsGp() { return netProceedsGp; }
        long getRemainingInventory() { return remainingInventory; }
        long getNetCashflowGp() { return netProceedsGp - spentGp; }
        String getMessage() { return message; }
    }
}
