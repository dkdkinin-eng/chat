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
import com.dkdkinin.smartflipper.market.PendingSellPosition;
import com.dkdkinin.smartflipper.market.SellPricingPolicy;
import com.dkdkinin.smartflipper.market.Opportunity;
import com.dkdkinin.smartflipper.market.WikiPriceClient;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.client.plugins.microbot.util.Global;
import net.runelite.client.plugins.microbot.util.input.InputArbiter;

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
        SELL_PENDING,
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
        Optional<Boolean> loggedInSnapshot = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> {
                    net.runelite.api.Client client = Microbot.getClient();
                    return client != null
                            && client.getGameState() == net.runelite.api.GameState.LOGGED_IN;
                });
        if (!loggedInSnapshot.orElse(false)) {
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
            PendingSellPosition held = new PendingSellPosition(-1, initial.itemId(),
                    initial.itemName(), buyCollection.getFilledQuantity(),
                    buyCollection.getFilledQuantity(), buyCollection.getTransactedGp(),
                    actualBuyCostPerItem, 0, System.currentTimeMillis(), 0, 0);
            return ExecutionResult.pending(held, "Items collected; waiting for a fresh sell quote.");
        }
        long firstSellPrice = SellPricingPolicy.initialMidpoint(
                freshSellQuote.estimatedBuyPrice(), freshSellQuote.estimatedSellPrice());
        if (!safeSellPrice(initial.itemName(), firstSellPrice, actualBuyCostPerItem,
                minimumNetProfitPerItem) || firstSellPrice > Integer.MAX_VALUE) {
            PendingSellPosition held = new PendingSellPosition(-1, initial.itemId(),
                    initial.itemName(), buyCollection.getFilledQuantity(),
                    buyCollection.getFilledQuantity(), buyCollection.getTransactedGp(),
                    actualBuyCostPerItem, 0, System.currentTimeMillis(), 0, 0);
            return ExecutionResult.pending(held,
                    "Midpoint would breach profit protection; holding items while trading continues.");
        }
        if (!awaitResumeOrStop()) {
            return inventoryHeld(lifecycle, buyCollection.getTransactedGp(),
                    "Paused or shutting down before sell placement; items remain in inventory.");
        }
        GrandExchangeOfferSubmitter.PlacementResult firstSell =
                submitter.placeSell(initial.itemName(), initial.itemId(),
                        Math.toIntExact(buyCollection.getFilledQuantity()), Math.toIntExact(firstSellPrice));
        if (!firstSell.isConfirmed()) {
            if (firstSell.isActionAttempted() || isPermanentSellPlacementFailure(firstSell.getMessage())) {
                return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                        "Sell submission could not be safely confirmed: " + firstSell.getMessage());
            }
            PendingSellPosition held = new PendingSellPosition(-1, initial.itemId(),
                    initial.itemName(), buyCollection.getFilledQuantity(),
                    buyCollection.getFilledQuantity(), buyCollection.getTransactedGp(),
                    actualBuyCostPerItem, 0, System.currentTimeMillis(), 0, 0);
            return ExecutionResult.pending(held,
                    "Items collected; sell offer will be retried when a GE slot is available.");
        }
        long placedAt = System.currentTimeMillis();
        if (!lifecycle.startSell(firstSell.getSlot(), nextTimestamp(lifecycle))) {
            return ExecutionResult.failed(Status.RECOVERY_REQUIRED,
                    "Sell offer was placed but lifecycle registration failed; inspect the owned slot.");
        }
        PendingSellPosition pending = new PendingSellPosition(firstSell.getSlot(), initial.itemId(),
                initial.itemName(), buyCollection.getFilledQuantity(),
                buyCollection.getFilledQuantity(), buyCollection.getTransactedGp(),
                actualBuyCostPerItem, firstSellPrice, placedAt, 0, 0);
        return ExecutionResult.pending(pending,
                "Sell offer resting near midpoint at " + firstSellPrice
                        + " GP; trading can continue while it fills.");
    }

    SellMaintenanceResult maintainPendingSell(PendingSellPosition position,
                                               long minimumNetProfitPerItem,
                                               List<Opportunity> currentBuyCandidates) {
        if (position == null || minimumNetProfitPerItem < 0) {
            return SellMaintenanceResult.recovery("Invalid pending sell position.");
        }
        if (!awaitResumeOrStop()) {
            return SellMaintenanceResult.waiting("Paused or shutting down; pending sell left untouched.");
        }

        long filledSinceLastCheck = 0;
        long netGpSinceLastCheck = 0;
        long availableGp;
        if (position.slot() >= 0) {
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
            if (!snapshot.isPresent()) return SellMaintenanceResult.waiting("Waiting for a fresh GE snapshot.");
            GrandExchangeReadOnlyGateway.SlotSnapshot offer = snapshot.get().get(position.slot());
            if (!offer.isOccupied() || offer.getItemId() != position.itemId()
                    || !offer.isSelling() || offer.getTotalQuantity() != position.remainingQuantity()
                    || offer.getLimitPrice() != position.currentSellPrice()) {
                return SellMaintenanceResult.recovery("Pending sell slot identity no longer matches the saved position.");
            }
            boolean terminal = isTerminalOfferState(offer.getState());
            if (!terminal && System.currentTimeMillis() - position.sellPlacedAtMillis() < 30_000L) {
                return SellMaintenanceResult.notDue();
            }
            if (!terminal) {
                Optional<Integer> currentGp = Microbot.getClientThread()
                        .runOnClientThreadOptional(() -> net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory.itemQuantity(995));
                if (!currentGp.isPresent()) {
                    return SellMaintenanceResult.waiting("Waiting for free-GP snapshot before repricing.");
                }
                Opportunity currentQuote = freshSellOpportunity(position.itemName(), position.itemId());
                if (currentQuote == null) {
                    return SellMaintenanceResult.waiting("No fresh sell quote; leaving the resting offer untouched.");
                }
                long fastReference = Math.max(1L, currentQuote.estimatedBuyPrice() - 1L);
                long deployableGp = hasFundableBuyCandidate(currentGp.get(),
                        currentBuyCandidates, minimumNetProfitPerItem) ? currentGp.get() : 0L;
                OptionalLong possibleReduction = SellPricingPolicy.nextPrice(position.itemName(),
                        position.currentSellPrice(), position.actualBuyCostPerItem(),
                        retryAdjustmentPercent, minimumNetProfitPerItem,
                        deployableGp, fastReference);
                if (!possibleReduction.isPresent() && deployableGp > 0) {
                    possibleReduction = SellPricingPolicy.nextPrice(position.itemName(),
                            position.currentSellPrice(), position.actualBuyCostPerItem(),
                            1.0d, minimumNetProfitPerItem, deployableGp, fastReference);
                }
                if (!possibleReduction.isPresent()) {
                    return SellMaintenanceResult.notDue();
                }
            }
            if (!awaitResumeOrStop()) {
                return SellMaintenanceResult.waiting("Paused before sell maintenance; offer remains active.");
            }
            GrandExchangeOwnedOfferController.Result collection = controller.cancelAndCollect(
                    position.slot(), position.itemId(),
                    com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL);
            if (!collection.isSuccess()) {
                return SellMaintenanceResult.recovery("Could not safely collect pending sell: " + collection.getMessage());
            }
            filledSinceLastCheck = collection.getFilledQuantity();
            netGpSinceLastCheck = collection.getGpDelta();
            availableGp = collection.getGpBalanceAfter();
        } else {
            Optional<Integer> gp = Microbot.getClientThread()
                    .runOnClientThreadOptional(() -> net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory.itemQuantity(995));
            if (!gp.isPresent()) return SellMaintenanceResult.waiting("Waiting for inventory GP snapshot.");
            availableGp = gp.get();
        }

        long remaining = position.remainingQuantity() - filledSinceLastCheck;
        if (remaining == 0) return SellMaintenanceResult.completed("Sell fully collected; position closed.");
        long deployableGpAfterCollection = hasFundableBuyCandidate(
                availableGp, currentBuyCandidates, minimumNetProfitPerItem) ? availableGp : 0L;
        int freeSlotsAfterCollection = countAvailableGeSlots();
        if (freeSlotsAfterCollection < 0) {
            return position.slot() >= 0
                    ? SellMaintenanceResult.recovery("Sell was collected but the follow-up GE snapshot failed; inspect inventory and slots.")
                    : SellMaintenanceResult.waiting("Waiting for a fresh GE slot snapshot.");
        }
        if (freeSlotsAfterCollection <= 0) {
            PendingSellPosition held = position.reoffer(-1, 0, System.currentTimeMillis(),
                    filledSinceLastCheck, netGpSinceLastCheck);
            return SellMaintenanceResult.updated(held, "No sell slot is available; inventory held safely.");
        }
        Opportunity quote = freshSellOpportunity(position.itemName(), position.itemId());
        if (quote == null) {
            PendingSellPosition held = position.reoffer(-1, 0, System.currentTimeMillis(),
                    filledSinceLastCheck, netGpSinceLastCheck);
            return SellMaintenanceResult.updated(held,
                    "Remaining items safely collected; waiting for fresh sell-market data.");
        }

        long nextPrice;
        if (position.currentSellPrice() <= 0) {
            if (deployableGpAfterCollection <= 0) {
                nextPrice = Math.max(1L, quote.estimatedBuyPrice() - 1L);
            } else {
                nextPrice = SellPricingPolicy.initialMidpoint(
                        quote.estimatedBuyPrice(), quote.estimatedSellPrice());
            }
            if (deployableGpAfterCollection > 0 && !safeSellPrice(position.itemName(), nextPrice,
                    position.actualBuyCostPerItem(), minimumNetProfitPerItem)) {
                PendingSellPosition held = position.reoffer(-1, 0, System.currentTimeMillis(),
                        filledSinceLastCheck, netGpSinceLastCheck);
                return SellMaintenanceResult.updated(held,
                        "Fresh midpoint would breach profit protection; holding inventory.");
            }
        } else {
            long fastSellReference = Math.max(1L, quote.estimatedBuyPrice() - 1L);
            OptionalLong reduced = SellPricingPolicy.nextPrice(position.itemName(),
                    position.currentSellPrice(), position.actualBuyCostPerItem(),
                    retryAdjustmentPercent, minimumNetProfitPerItem,
                    deployableGpAfterCollection, fastSellReference);
            if (!reduced.isPresent() && deployableGpAfterCollection > 0) {
                reduced = SellPricingPolicy.nextPrice(position.itemName(),
                        position.currentSellPrice(), position.actualBuyCostPerItem(),
                        1.0d, minimumNetProfitPerItem, deployableGpAfterCollection, fastSellReference);
            }
            nextPrice = reduced.orElse(position.currentSellPrice());
        }
        if (nextPrice <= 0 || nextPrice > Integer.MAX_VALUE || remaining > Integer.MAX_VALUE) {
            PendingSellPosition held = position.reoffer(-1, 0, System.currentTimeMillis(),
                    filledSinceLastCheck, netGpSinceLastCheck);
            return SellMaintenanceResult.updated(held, "Sell price or quantity is outside supported range; inventory held safely.");
        }
        if (!awaitResumeOrStop()) {
            return position.slot() >= 0
                    ? SellMaintenanceResult.recovery("Shutdown interrupted sell repricing after collection; inspect held inventory.")
                    : SellMaintenanceResult.waiting("Paused before placing a held inventory sell.");
        }
        GrandExchangeOfferSubmitter.PlacementResult placement = submitter.placeSell(
                position.itemName(), position.itemId(), (int) remaining, (int) nextPrice);
        if (!placement.isConfirmed()) {
            if (placement.isActionAttempted() || isPermanentSellPlacementFailure(placement.getMessage())) {
                return SellMaintenanceResult.recovery(
                        "Repriced sell could not be safely confirmed: " + placement.getMessage());
            }
            PendingSellPosition held = position.reoffer(-1, 0, System.currentTimeMillis(),
                    filledSinceLastCheck, netGpSinceLastCheck);
            return SellMaintenanceResult.updated(held,
                    "Items collected; waiting for an available sell slot: " + placement.getMessage());
        }
        PendingSellPosition updated = position.reoffer(placement.getSlot(), nextPrice,
                System.currentTimeMillis(), filledSinceLastCheck, netGpSinceLastCheck);
        if (updated == null) return SellMaintenanceResult.completed("Sell position fully reconciled.");
        return SellMaintenanceResult.updated(updated,
                "Sell repriced to " + nextPrice + " GP; remaining items are resting in the GE.");
    }

    private boolean isPermanentSellPlacementFailure(String message) {
        if (message == null) return true;
        return message.contains("Not enough matching items")
                || message.contains("Item name does not exactly match")
                || message.contains("Invalid offer request")
                || message.contains("GE ownership mismatch");
    }

    private int countAvailableGeSlots() {
        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
        if (!snapshot.isPresent()) return -1;
        return (int) snapshot.get().stream()
                .filter(slot -> !slot.isOccupied() && slot.isAvailable())
                .count();
    }

    private boolean hasFundableBuyCandidate(long availableGp,
                                              List<Opportunity> candidates,
                                              long minimumNetProfitPerItem) {
        if (availableGp <= 0) return false;
        // A missing/stale market scan is unknown, not proof that capital is idle.
        if (candidates == null) return true;
        if (candidates.isEmpty()) return false;
        for (Opportunity candidate : candidates) {
            if (candidate != null && FlipPlanBuilder.build(
                    candidate, availableGp, minimumNetProfitPerItem).isPresent()) return true;
        }
        return false;
    }

    private Opportunity freshOpportunity(int itemId) {
        try {
            if (Microbot.getClientThread() == null) return null;
            Optional<Boolean> membersWorldSnapshot = Microbot.getClientThread()
                    .runOnClientThreadOptional(() -> {
                        net.runelite.api.Client client = Microbot.getClient();
                        if (client == null || client.getWorldType() == null) return null;
                        return client.getWorldType().contains(net.runelite.api.WorldType.MEMBERS);
                    });
            if (!membersWorldSnapshot.isPresent()) return null;
            List<Opportunity> fresh = new MarketScanner(priceClient,
                    maxQuoteAgeSeconds, minimumVolume5m, minimumReturnPercent)
                    .scan(Long.MAX_VALUE, null, membersWorldSnapshot.get());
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
        java.util.concurrent.atomic.AtomicBoolean sawMatchingSnapshot =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<String> outcome =
                new java.util.concurrent.atomic.AtomicReference<>("WAITING");

        boolean observed = Global.sleepUntil(() -> {
            if (!awaitResumeOrStop()) {
                outcome.set("STOPPED");
                return true;
            }
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
            if (!snapshot.isPresent()) return false;
            GrandExchangeReadOnlyGateway.SlotSnapshot offer = snapshot.get().get(slot);
            if (!offer.isOccupied() || offer.getItemId() != itemId
                    || offer.isSelling() != selling
                    || offer.getTotalQuantity() != requestedQuantity) {
                outcome.set("IDENTITY_CHANGED");
                return true;
            }
            sawMatchingSnapshot.set(true);
            if (offer.getFilledQuantity() >= requestedQuantity
                    || isTerminalOfferState(offer.getState())) {
                outcome.set("FILLED_OR_TERMINAL");
                return true;
            }
            return false;
        }, (int) TimeUnit.SECONDS.toMillis(Math.max(1, maximumWaitSeconds)));

        if ("FILLED_OR_TERMINAL".equals(outcome.get())) return true;
        if ("IDENTITY_CHANGED".equals(outcome.get()) || "STOPPED".equals(outcome.get())) return false;
        // A normal timeout is the intended point to cancel a still-matching offer.
        // An early return caused by manual input, pause, or interruption is not.
        return !observed && sawMatchingSnapshot.get()
                && !InputArbiter.isHuman()
                && !Thread.currentThread().isInterrupted()
                && !stopRequested.get();
    }

    /**
     * Custom executor threads do not inherit Microbot's Script-loop pause.
     * Await resume only from this worker thread, never the client/UI thread.
     */
    private boolean awaitResumeOrStop() {
        if (stopRequested.get() || Thread.currentThread().isInterrupted()) return false;
        if (!ScriptPauseController.awaitResume()) return false;
        if (stopRequested.get() || Thread.currentThread().isInterrupted()) return false;
        if (Microbot.getClientThread() == null) return false;
        Optional<Boolean> session = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            net.runelite.api.Player player = client == null ? null : client.getLocalPlayer();
            return client != null
                    && client.getGameState() == net.runelite.api.GameState.LOGGED_IN
                    && player != null && player.getWorldLocation() != null;
        });
        return session.orElse(false)
                && !stopRequested.get() && !Thread.currentThread().isInterrupted();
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

    static final class SellMaintenanceResult {
        enum Status { NOT_DUE, UPDATED, COMPLETED, WAITING, RECOVERY_REQUIRED }
        private final Status status;
        private final PendingSellPosition position;
        private final String message;
        private SellMaintenanceResult(Status status, PendingSellPosition position, String message) {
            this.status = status; this.position = position; this.message = message;
        }
        static SellMaintenanceResult notDue() { return new SellMaintenanceResult(Status.NOT_DUE, null, "Not due."); }
        static SellMaintenanceResult waiting(String message) { return new SellMaintenanceResult(Status.WAITING, null, message); }
        static SellMaintenanceResult completed(String message) { return new SellMaintenanceResult(Status.COMPLETED, null, message); }
        static SellMaintenanceResult updated(PendingSellPosition position, String message) { return new SellMaintenanceResult(Status.UPDATED, position, message); }
        static SellMaintenanceResult recovery(String message) { return new SellMaintenanceResult(Status.RECOVERY_REQUIRED, null, message); }
        Status getStatus() { return status; }
        PendingSellPosition getPosition() { return position; }
        String getMessage() { return message; }
    }

    static final class ExecutionResult {
        private final Status status;
        private final long boughtQuantity;
        private final long soldQuantity;
        private final long spentGp;
        private final long netProceedsGp;
        private final long remainingInventory;
        private final String message;
        private final PendingSellPosition pendingSellPosition;

        private ExecutionResult(Status status, long boughtQuantity, long soldQuantity,
                                long spentGp, long netProceedsGp, long remainingInventory,
                                String message) {
            this(status, boughtQuantity, soldQuantity, spentGp, netProceedsGp, remainingInventory, message, null);
        }

        private ExecutionResult(Status status, long boughtQuantity, long soldQuantity,
                                long spentGp, long netProceedsGp, long remainingInventory,
                                String message, PendingSellPosition pendingSellPosition) {
            this.status = status;
            this.boughtQuantity = boughtQuantity;
            this.soldQuantity = soldQuantity;
            this.spentGp = spentGp;
            this.netProceedsGp = netProceedsGp;
            this.remainingInventory = remainingInventory;
            this.message = message;
            this.pendingSellPosition = pendingSellPosition;
        }

        private static ExecutionResult pending(PendingSellPosition position, String message) {
            return new ExecutionResult(Status.SELL_PENDING, position.originalBoughtQuantity(),
                    position.cumulativeSoldQuantity(), position.totalBuyCostGp(),
                    position.cumulativeNetProceedsGp(), position.remainingQuantity(), message, position);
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
        PendingSellPosition getPendingSellPosition() { return pendingSellPosition; }
    }
}
