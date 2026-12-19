package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.api.MenuAction;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Global;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeSlots;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.menu.NewMenuEntry;
import net.runelite.client.plugins.microbot.util.misc.Rs2UiHelper;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;

import java.awt.Rectangle;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Slot-specific cancellation and collection. Never calls Microbot's
 * cancelSpecificOffers/collectAll helpers because those can collect unrelated
 * completed offers.
 */
final class GrandExchangeOwnedOfferController {
    private static final long CANCEL_TIMEOUT_MILLIS = 5_000;
    private static final long POLL_INTERVAL_MILLIS = 150;

    private final GrandExchangeReadOnlyGateway gateway;
    private final com.dkdkinin.smartflipper.market.OwnedOfferLedger ledger;

    GrandExchangeOwnedOfferController(GrandExchangeReadOnlyGateway gateway,
                                      com.dkdkinin.smartflipper.market.OwnedOfferLedger ledger) {
        if (gateway == null || ledger == null) {
            throw new IllegalArgumentException("gateway and ownership ledger are required");
        }
        this.gateway = gateway;
        this.ledger = ledger;
    }

    Result cancelAndCollect(int slot, int itemId,
                            com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side side) {
        if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()
                    || Thread.currentThread().isInterrupted()) {
            return Result.failed("Paused or interrupted before managing the owned offer.");
        }
        // Ledger methods synchronize their own short reads/writes. Do not hold
        // the ledger monitor while waiting for the user to resume the client.
        return cancelAndCollectLocked(slot, itemId, side);
    }

    private Result cancelAndCollectLocked(int slot, int itemId,
            com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side side) {
        if (slot < 0 || slot > 7 || itemId <= 0 || side == null) {
            return Result.failed("Invalid owned-offer identity.");
        }
        if (Microbot.getClient() == null || Microbot.getClientThread() == null
                || Microbot.getClient().isClientThread()) {
            return Result.failed("Offer management must run off the client thread.");
        }
        Optional<Boolean> overviewReady = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            return client != null && client.getGameState() == net.runelite.api.GameState.LOGGED_IN
                    && Rs2GrandExchange.isOpen() && !Rs2GrandExchange.isOfferScreenOpen()
                    && !Rs2Widget.isWidgetVisible(InterfaceID.GeOffers.SETUP);
        });
        if (!overviewReady.orElse(false)) {
            return Result.failed("Log in and open the GE overview before managing an offer.");
        }
        Optional<com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer> ownedOptional =
                ledger.get(slot);
        if (!ownedOptional.isPresent() || !ownedOptional.get().matches(itemId, side)) {
            return Result.failed("Refusing to touch a slot not owned by this plugin.");
        }
        com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer owned = ownedOptional.get();

        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> beforeOptional = gateway.snapshot();
        if (!beforeOptional.isPresent()) return Result.failed("Could not read the GE slot.");
        GrandExchangeReadOnlyGateway.SlotSnapshot before = beforeOptional.get().get(slot);
        if (!matchesOwned(before, owned)) {
            return Result.failed("The live GE slot details no longer match the ownership ledger.");
        }

        Optional<Long> inventoryBefore = inventoryQuantityIncludingNotes(itemId);
        Optional<Integer> gpBefore = inventoryGp();
        if (!inventoryBefore.isPresent() || !gpBefore.isPresent()) {
            return Result.failed("Could not read inventory and GP before collection.");
        }

        if (isActive(before.getState())) {
            if (!ScriptPauseController.awaitResume()) {
                return Result.failed("Paused before aborting the owned offer; it remains tracked.");
            }
            if (!abortSpecificSlot(slot)) {
                return Result.failed("Could not safely invoke Abort offer on the owned slot.");
            }
            if (!waitForTerminalState(slot, owned)) {
                return Result.failed("Cancellation was not confirmed. The offer remains tracked; do not retry blindly.");
            }
        } else if (!isTerminal(before.getState())) {
            return Result.failed("Unknown offer state; refusing to cancel or collect.");
        }

        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> terminalOptional = gateway.snapshot();
        if (!terminalOptional.isPresent()) return Result.failed("Could not confirm terminal offer state.");
        GrandExchangeReadOnlyGateway.SlotSnapshot terminal = terminalOptional.get().get(slot);
        if (!matchesOwned(terminal, owned) || !isTerminal(terminal.getState())) {
            return Result.failed("Terminal slot identity changed; manual recovery required.");
        }

        long filledQuantity = terminal.getFilledQuantity();
        long transactedGp = terminal.getTransactedGp();
        long expectedItemDelta = expectedInventoryDelta(side, filledQuantity);

        // Collection can fail transiently when the GE details widget has not
        // finished opening or the first click is not accepted. Re-read the exact
        // slot after every attempt; retry only while the same owned terminal offer
        // is still present. Never use collect-all or touch a different slot.
        boolean emptied = false;
        for (int attempt = 1; attempt <= 3; attempt++) {
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> currentOptional = gateway.snapshot();
            if (!currentOptional.isPresent()) {
                return Result.failed("Could not re-read the owned slot during collection recovery.");
            }
            GrandExchangeReadOnlyGateway.SlotSnapshot current = currentOptional.get().get(slot);
            if (!current.isOccupied()) {
                emptied = true;
                break;
            }
            if (!matchesOwned(current, owned) || !isTerminal(current.getState())) {
                return Result.failed("Owned slot changed during collection recovery; refusing another click.");
            }

            if (!ScriptPauseController.awaitResume()) {
                return Result.failed("Paused before collecting the owned offer; it remains tracked.");
            }
            boolean collectionStarted = Rs2GrandExchange.collectOffer(GrandExchangeSlots.values()[slot], false);
            if (collectionStarted && waitForEmptySlot(slot)) {
                emptied = true;
                break;
            }

            // collectOffer may have opened the detail page but failed to observe
            // the close. Return to the overview before the next verified attempt.
            Optional<Boolean> detailOpen = Microbot.getClientThread()
                    .runOnClientThreadOptional(Rs2GrandExchange::isOfferScreenOpen);
            if (detailOpen.orElse(false)) {
                Rs2GrandExchange.backToOverview();
            }
            if (attempt < 3) {
                Global.sleep(450, 650);
                if (Thread.currentThread().isInterrupted()) {
                    return Result.failed("Collection recovery was interrupted; the owned offer remains tracked.");
                }
            }
        }
        if (!emptied) {
            return Result.failed("Could not collect the owned offer after three verified attempts; it remains tracked for recovery.");
        }
        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> afterOptional = gateway.snapshot();
        if (!afterOptional.isPresent()) {
            return Result.failed("Post-collection snapshot unavailable; ownership remains tracked.");
        }
        GrandExchangeReadOnlyGateway.SlotSnapshot after = afterOptional.get().get(slot);
        if (after.isOccupied()) {
            return Result.failed("The slot changed after collection; ownership remains tracked.");
        }

        Optional<Long> inventoryAfter = inventoryQuantityIncludingNotes(itemId);
        Optional<Integer> gpAfter = inventoryGp();
        boolean released = ledger.releaseAfterConfirmedEmpty(slot, true);
        if (!released) {
            return Result.failed("Slot is empty, but the ownership ledger could not be reconciled.");
        }
        if (!inventoryAfter.isPresent()
                || inventoryAfter.get() - inventoryBefore.get() != expectedItemDelta) {
            return Result.failed("Slot cleared, but collected item quantity did not match the offer fills; manual recovery required.");
        }
        if (!gpAfter.isPresent()) {
            return Result.failed("Slot cleared, but collected GP could not be verified; manual recovery required.");
        }
        long gpDelta = (long) gpAfter.get() - gpBefore.get();
        if (side == com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL
                && filledQuantity > 0) {
            if (gpDelta <= 0 || transactedGp <= 0 || gpDelta > transactedGp) {
                return Result.failed("Sell GP delta does not match the GE transaction counter; manual recovery required.");
            }
            long maximumPossibleTax = filledQuantity * 5_000_000L;
            if (transactedGp - gpDelta > maximumPossibleTax) {
                return Result.failed("Collected GP differs from the GE transaction counter by more than the maximum possible tax; manual recovery required.");
            }
        }
        return new Result(true, slot, filledQuantity, transactedGp, expectedItemDelta,
                gpDelta, gpAfter.get(), "Owned offer collected and empty slot confirmed.");
    }

    private boolean abortSpecificSlot(int slot) {
        Optional<WidgetTarget> target = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            if (!Rs2Widget.isWidgetVisible(InterfaceID.GE_OFFERS, 7 + slot)) return null;
            Widget widget = Rs2Widget.getWidget(InterfaceID.GE_OFFERS, 7 + slot);
            if (widget == null) return null;
            Rectangle bounds = widget.getBounds();
            if (bounds == null || !Rs2UiHelper.isRectangleWithinCanvas(bounds)) return null;
            return new WidgetTarget(widget.getId(), new Rectangle(bounds));
        });
        if (!target.isPresent()) return false;

        NewMenuEntry abort = new NewMenuEntry()
                .option("Abort offer")
                .target("")
                .identifier(2)
                .type(MenuAction.CC_OP)
                .param0(2)
                .param1(target.get().widgetId)
                .itemId(-1)
                .forceLeftClick(false);
        Microbot.doInvoke(abort, target.get().bounds);
        return true;
    }

    private static final class WidgetTarget {
        private final int widgetId;
        private final Rectangle bounds;

        private WidgetTarget(int widgetId, Rectangle bounds) {
            this.widgetId = widgetId;
            this.bounds = bounds;
        }
    }

    private boolean waitForTerminalState(int slot,
            com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer owned) {
        java.util.concurrent.atomic.AtomicBoolean identityChanged =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicBoolean stopped =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        boolean observed = Global.sleepUntil(() -> {
            if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()) {
                stopped.set(true);
                return true;
            }
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
            if (!snapshot.isPresent()) return false;
            GrandExchangeReadOnlyGateway.SlotSnapshot current = snapshot.get().get(slot);
            if (!matchesOwned(current, owned)) {
                identityChanged.set(true);
                return true;
            }
            return isTerminal(current.getState());
        }, (int) CANCEL_TIMEOUT_MILLIS);
        return observed && !identityChanged.get() && !stopped.get();
    }

    private boolean waitForEmptySlot(int slot) {
        java.util.concurrent.atomic.AtomicBoolean stopped =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        boolean emptied = Global.sleepUntil(() -> {
            if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()) {
                stopped.set(true);
                return true;
            }
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
            return snapshot.isPresent() && !snapshot.get().get(slot).isOccupied();
        }, (int) CANCEL_TIMEOUT_MILLIS);
        return emptied && !stopped.get();
    }

    private Optional<Integer> inventoryGp() {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> Rs2Inventory.itemQuantity(995));
    }

    private Optional<Long> inventoryQuantityIncludingNotes(int itemId) {
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            int unnotedCount = Rs2Inventory.itemQuantity(itemId);
            if (Microbot.getRs2ItemManager() == null) return null;
            net.runelite.api.ItemComposition composition =
                    Microbot.getRs2ItemManager().getItemComposition(itemId);
            if (composition == null) return null;
            int linkedNoteId = composition.getLinkedNoteId();
            long total = unnotedCount;
            if (linkedNoteId > 0 && linkedNoteId != itemId) {
                total += Rs2Inventory.itemQuantity(linkedNoteId);
            }
            return total;
        });
    }

    static long expectedInventoryDelta(
            com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side side,
            long filledQuantity) {
        if (side == null || filledQuantity < 0) {
            throw new IllegalArgumentException("side and non-negative fill quantity are required");
        }
        // A buy adds filled items to inventory; a sell removes filled items.
        return side == com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.BUY
                ? filledQuantity : -filledQuantity;
    }

    private boolean matchesOwned(GrandExchangeReadOnlyGateway.SlotSnapshot snapshot,
            com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer owned) {
        return snapshot != null && snapshot.isOccupied()
                && snapshot.getSlot() == owned.slot()
                && snapshot.getItemId() == owned.itemId()
                && snapshot.isSelling() == (owned.side()
                        == com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL)
                && snapshot.getTotalQuantity() == owned.requestedQuantity()
                && snapshot.getLimitPrice() == owned.limitPrice();
    }

    private boolean isActive(String state) {
        return "BUYING".equals(state) || "SELLING".equals(state);
    }

    private boolean isTerminal(String state) {
        return "BOUGHT".equals(state) || "SOLD".equals(state)
                || "CANCELLED_BUY".equals(state) || "CANCELLED_SELL".equals(state);
    }

    static final class Result {
        private final boolean success;
        private final int slot;
        private final long filledQuantity;
        private final long transactedGp;
        private final long itemQuantityDelta;
        private final long gpDelta;
        private final long gpBalanceAfter;
        private final String message;

        private Result(boolean success, int slot, long filledQuantity, long transactedGp,
                       long itemQuantityDelta, long gpDelta, long gpBalanceAfter, String message) {
            this.success = success;
            this.slot = slot;
            this.filledQuantity = filledQuantity;
            this.transactedGp = transactedGp;
            this.itemQuantityDelta = itemQuantityDelta;
            this.gpDelta = gpDelta;
            this.gpBalanceAfter = gpBalanceAfter;
            this.message = message;
        }

        static Result failed(String message) {
            return new Result(false, -1, 0, 0, 0, 0, 0, message);
        }
        boolean isSuccess() { return success; }
        int getSlot() { return slot; }
        long getFilledQuantity() { return filledQuantity; }
        long getTransactedGp() { return transactedGp; }
        long getItemQuantityDelta() { return itemQuantityDelta; }
        long getGpDelta() { return gpDelta; }
        long getGpBalanceAfter() { return gpBalanceAfter; }
        String getMessage() { return message; }
    }
}
