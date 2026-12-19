package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.OfferOwnershipReconciler;
import com.dkdkinin.smartflipper.market.OfferPlacementVerifier;
import com.dkdkinin.smartflipper.market.OwnedOfferLedger;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.Global;
import net.runelite.client.plugins.microbot.util.input.InputArbiter;
import net.runelite.client.plugins.microbot.ScriptPauseController;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.util.widget.Rs2Widget;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeAction;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeRequest;
import net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeSlots;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Guarded offer submission adapter. It is not scheduled or invoked by the
 * scanner. A caller must explicitly request one offer from a worker thread.
 *
 * The adapter requires an already-open GE screen, snapshots all slots before
 * and after submission, and grants ownership only after strict verification.
 */
final class GrandExchangeOfferSubmitter {
    private static final long POST_SUBMIT_TIMEOUT_MILLIS = 5_000;
    private final GrandExchangeReadOnlyGateway readOnlyGateway;
    private final OwnedOfferLedger ownedOfferLedger;
    private final OfferOwnershipReconciler ownershipReconciler;
    private final OfferPlacementVerifier placementVerifier;

    GrandExchangeOfferSubmitter(GrandExchangeReadOnlyGateway readOnlyGateway,
                                OwnedOfferLedger ownedOfferLedger) {
        if (readOnlyGateway == null || ownedOfferLedger == null) {
            throw new IllegalArgumentException("gateway and ownership ledger are required");
        }
        this.readOnlyGateway = readOnlyGateway;
        this.ownedOfferLedger = ownedOfferLedger;
        this.ownershipReconciler = new OfferOwnershipReconciler();
        this.placementVerifier = new OfferPlacementVerifier();
    }

    /**
     * The submitter owns slot selection and placement as one operation. The
     * confirmed slot is returned to the coordinator after post-submit verification.
     */
    PlacementResult placeBuy(String itemName, int itemId,
                                           int quantity, int price) {
        if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()
                || Thread.currentThread().isInterrupted()) return PlacementResult.failed("Paused or interrupted before buy offer placement.");
        synchronized (ownedOfferLedger) {
            return place(itemName, itemId, OwnedOfferLedger.Side.BUY, -1, quantity, price);
        }
    }

    PlacementResult placeSell(String itemName, int itemId,
                                            int quantity, int price) {
        if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()
                || Thread.currentThread().isInterrupted()) return PlacementResult.failed("Paused or interrupted before sell offer placement.");
        synchronized (ownedOfferLedger) {
            return place(itemName, itemId, OwnedOfferLedger.Side.SELL, -1, quantity, price);
        }
    }

    private PlacementResult place(String itemName, int itemId, OwnedOfferLedger.Side side,
                                  int requestedSlot, int quantity, int price) {
        if (itemName == null || itemName.trim().isEmpty() || itemId <= 0
                || side == null || quantity <= 0 || price <= 0
                || requestedSlot < -1 || requestedSlot > 7) {
            return PlacementResult.failed("Invalid offer request.");
        }
        if (Microbot.getClient() == null || Microbot.getClientThread() == null
                || Microbot.getClient().isClientThread()) {
            return PlacementResult.failed("Offer submission must run off the client thread.");
        }
        Optional<Boolean> overviewReady = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            return client != null && client.getGameState() == net.runelite.api.GameState.LOGGED_IN
                    && Rs2GrandExchange.isOpen() && !Rs2GrandExchange.isOfferScreenOpen()
                    && !Rs2Widget.isWidgetVisible(InterfaceID.GeOffers.SETUP);
        });
        if (!overviewReady.orElse(false)) {
            return PlacementResult.failed("Log in and open the GE overview before submitting an offer.");
        }
        Optional<String> resolvedItemName = Microbot.getClientThread().runOnClientThreadOptional(() -> {
            if (Microbot.getRs2ItemManager() == null) return null;
            net.runelite.api.ItemComposition composition =
                    Microbot.getRs2ItemManager().getItemComposition(itemId);
            return composition == null ? null : composition.getName();
        });
        if (!resolvedItemName.isPresent() || !itemName.equalsIgnoreCase(resolvedItemName.get())) {
            return PlacementResult.failed("Item name does not exactly match Microbot's item ID mapping.");
        }
        if (side == OwnedOfferLedger.Side.BUY) {
            long requiredGp = (long) quantity * price;
            Optional<Long> gpBalance = Microbot.getClientThread().runOnClientThreadOptional(
                    () -> (long) net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory.itemQuantity(995));
            if (!gpBalance.isPresent() || gpBalance.get() < requiredGp) {
                return PlacementResult.failed("Not enough unreserved GP is present in inventory for this buy offer.");
            }
        }
        if (side == OwnedOfferLedger.Side.SELL) {
            Optional<Long> sellableQuantity = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                long count = net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory.itemQuantity(itemId);
                net.runelite.api.ItemComposition composition =
                        Microbot.getRs2ItemManager().getItemComposition(itemId);
                if (composition == null) return -1L;
                int linkedNoteId = composition.getLinkedNoteId();
                if (linkedNoteId > 0 && linkedNoteId != itemId) {
                    count += net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory.itemQuantity(linkedNoteId);
                }
                return count;
            });
            if (!sellableQuantity.isPresent() || sellableQuantity.get() < quantity) {
                return PlacementResult.failed("Not enough matching items are present in inventory to sell.");
            }
        }

        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> beforeOptional =
                readOnlyGateway.snapshot();
        if (!beforeOptional.isPresent()) {
            return PlacementResult.failed("Could not read all GE slots before submission.");
        }
        List<GrandExchangeReadOnlyGateway.SlotSnapshot> before = beforeOptional.get();
        List<OfferOwnershipReconciler.SlotObservation> beforeObservations = toOwnershipObservations(before);
        OfferOwnershipReconciler.Result ownership =
                ownershipReconciler.reconcile(ownedOfferLedger, beforeObservations);
        if (!ownership.validSnapshot() || ownership.slots().stream()
                .anyMatch(slot -> slot.status() == OfferOwnershipReconciler.Status.OWNED_MISMATCH)) {
            return PlacementResult.failed("GE ownership mismatch; refusing to place another offer.");
        }

        int targetSlot = selectAvailableSlot(before, requestedSlot, side);
        if (targetSlot < 0) {
            return PlacementResult.failed("No slot is simultaneously available in Microbot and the ownership snapshot.");
        }

        // Match Microbot's own BUY implementation: it opens a slot by fetching
        // child 0 from that slot widget. Check it before invoking processOffer
        // so a missing widget is a clean pre-action failure, not a false recovery.
        if (side == OwnedOfferLedger.Side.BUY) {
            Optional<Boolean> buyButtonAvailable = Microbot.getClientThread()
                    .runOnClientThreadOptional(() -> {
                        Widget slotWidget = Rs2Widget.getWidget(InterfaceID.GE_OFFERS, 7 + targetSlot);
                        return slotWidget != null && slotWidget.getChild(0) != null;
                    });
            if (!buyButtonAvailable.orElse(false)) {
                return PlacementResult.failed("Microbot's Buy button widget is missing for GE slot "
                        + (targetSlot + 1) + "; no offer action was attempted.");
            }
        }

        // Microbot's SELL path deliberately chooses the first available slot
        // itself after interacting with the inventory item. The slot is still
        // predicted here for post-action verification, but is not a SELL input.
        GrandExchangeRequest request = GrandExchangeRequest.builder()
                .slot(side == OwnedOfferLedger.Side.BUY ? GrandExchangeSlots.values()[targetSlot] : null)
                .action(side == OwnedOfferLedger.Side.BUY ? GrandExchangeAction.BUY : GrandExchangeAction.SELL)
                .itemName(itemName)
                .exact(true)
                .quantity(quantity)
                .price(price)
                .percent(0)
                .closeAfterCompletion(false)
                .toBank(false)
                .build();

        boolean requestAccepted = false;
        String actionError = null;
        try {
            // Microbot's GE request helpers are blocking script-thread operations.
            requestAccepted = Rs2GrandExchange.processOffer(request);
        } catch (RuntimeException failure) {
            actionError = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        }

        // Microbot's helper can return false after opening the buy setup screen
        // (for example, when search widgets do not appear in time). Do not assume
        // that false means no offer was submitted: reconcile the actual GE slots
        // even when the helper did not report success.
        AtomicReference<PlacementResult> terminalResult = new AtomicReference<>();
        Global.sleepUntil(() -> {
            if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()) {
                terminalResult.set(PlacementResult.failedAfterAction(
                        "Interrupted or paused while confirming the new GE offer. Inspect the GE manually."));
                return true;
            }
            Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> afterOptional =
                    readOnlyGateway.snapshot();
            if (!afterOptional.isPresent()) return false;
            OfferPlacementVerifier.Result verified = placementVerifier.verifyAndRegister(
                    ownedOfferLedger,
                    toPlacementObservations(before),
                    toPlacementObservations(afterOptional.get()),
                    itemId, side, quantity, price, targetSlot, System.currentTimeMillis());
            if (verified.success()) {
                terminalResult.set(new PlacementResult(true, verified.slot(), true, true,
                        "Microbot confirmed submission and the exact offer appeared in the expected slot."));
                return true;
            }
            if (verified.failure() != OfferPlacementVerifier.Failure.NO_NEW_OFFER
                    && verified.failure() != OfferPlacementVerifier.Failure.INVALID_SNAPSHOT) {
                terminalResult.set(PlacementResult.failedAfterAction(
                        "Offer not safely verified: " + verified.failure()
                                + ". Inspect the GE manually; do not retry."));
                return true;
            }
            return false;
        }, (int) POST_SUBMIT_TIMEOUT_MILLIS);

        PlacementResult result = terminalResult.get();
        if (result != null && result.isConfirmed()) return result;
        String reason = result == null
                ? "No matching new offer appeared within the confirmation window."
                : result.getMessage();
        if (!requestAccepted && actionError != null) reason += " (" + actionError + ")";
        return recoverOfferScreen(reason + " Inspect the GE manually; do not retry blindly.");
    }

    /**
     * A failed Microbot request can leave the GE on the buy/sell setup screen.
     * Returning to the overview is non-destructive: it does not cancel or collect
     * an offer. First verify the screen state, then use Microbot's supported
     * navigation helper and confirm the overview before returning control.
     */
    private PlacementResult recoverOfferScreen(String reason) {
        if (Thread.currentThread().isInterrupted() || !ScriptPauseController.awaitResume()
                || InputArbiter.isHuman()) {
            return PlacementResult.failedAfterAction(reason
                    + " Worker interrupted, paused, or human input detected; leaving the GE screen untouched.");
        }
        if (Microbot.getClientThread() == null) {
            return PlacementResult.failedAfterAction(reason + " Client thread unavailable; GE screen needs manual inspection.");
        }
        Optional<Boolean> onOfferScreen = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> Rs2GrandExchange.isOfferScreenOpen()
                        || Rs2Widget.isWidgetVisible(InterfaceID.GeOffers.SETUP));
        if (!onOfferScreen.isPresent() || !onOfferScreen.get()) {
            return PlacementResult.failedAfterAction(reason + " GE screen state was not confirmed; inspect manually.");
        }

        try {
            Rs2GrandExchange.backToOverview();
        } catch (RuntimeException navigationFailure) {
            return PlacementResult.failedAfterAction(reason + " Could not return from GE setup: "
                    + navigationFailure.getClass().getSimpleName() + ": " + navigationFailure.getMessage());
        }

        boolean overviewConfirmed = Global.sleepUntil(() ->
                Microbot.getClientThread().runOnClientThreadOptional(() ->
                        Rs2GrandExchange.isOpen() && !Rs2GrandExchange.isOfferScreenOpen()
                                && !Rs2Widget.isWidgetVisible(InterfaceID.GeOffers.SETUP))
                        .orElse(false), 4_000);
        return PlacementResult.failedAfterAction(reason + (overviewConfirmed
                ? " Returned to the GE overview; no blind retry was made."
                : " GE overview could not be confirmed; inspect the interface manually."));
    }

    private int selectAvailableSlot(List<GrandExchangeReadOnlyGateway.SlotSnapshot> snapshot,
                                    int preferredSlot, OwnedOfferLedger.Side side) {
        Optional<List<Integer>> nativeSlots = Optional.empty();
        try {
            nativeSlots = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                GrandExchangeSlots[] available = Rs2GrandExchange.getAvailableSlots();
                List<Integer> slots = new ArrayList<>();
                if (available != null) {
                    for (GrandExchangeSlots slot : available) {
                        if (slot != null) slots.add(slot.ordinal());
                    }
                }
                return slots;
            });
        } catch (RuntimeException failure) {
            // Fall through to the slot-widget check below. A failure in the
            // convenience helper must not hide a visibly empty GE buy button.
        }

        List<Integer> candidates = nativeSlots.orElse(List.of());
        int selected = firstUsableSlot(candidates, snapshot, preferredSlot);
        if (selected >= 0) return selected;

        // A non-empty native list can still be stale relative to the complete
        // offer snapshot. For BUY, the request carries an explicit slot, so
        // recover from the actual empty-slot Buy widgets instead of giving up
        // merely because the native list contained unusable entries.
        if (side == OwnedOfferLedger.Side.BUY) {
            Optional<List<Integer>> widgetSlots = Microbot.getClientThread().runOnClientThreadOptional(() -> {
                int maxSlots = Microbot.getClient().getWorldType() != null
                        && Microbot.getClient().getWorldType().contains(net.runelite.api.WorldType.MEMBERS)
                        ? 8 : 3;
                List<Integer> slots = new ArrayList<>();
                for (int slot = 0; slot < maxSlots; slot++) {
                    Widget slotWidget = Rs2Widget.getWidget(InterfaceID.GE_OFFERS, 7 + slot);
                    if (slotWidget != null && slotWidget.getChild(0) != null) slots.add(slot);
                }
                return slots;
            });
            if (!widgetSlots.isPresent()) return -1;
            return firstUsableSlot(widgetSlots.get(), snapshot, preferredSlot);
        }

        // SELL has no slot parameter in Microbot's processOffer path: it
        // independently chooses the first native available slot. Never guess
        // a different slot from the one that Microbot will actually use.
        return -1;
    }

    private int firstUsableSlot(List<Integer> candidates,
                                List<GrandExchangeReadOnlyGateway.SlotSnapshot> snapshot,
                                int preferredSlot) {
        for (int selected : candidates) {
            if (preferredSlot >= 0 && selected != preferredSlot) continue;
            if (selected < 0 || selected >= snapshot.size()) continue;
            if (snapshot.get(selected).isOccupied()) continue;
            if (ownedOfferLedger.get(selected).isPresent()) continue;
            return selected;
        }
        return -1;
    }

    private List<OfferOwnershipReconciler.SlotObservation> toOwnershipObservations(
            List<GrandExchangeReadOnlyGateway.SlotSnapshot> slots) {
        List<OfferOwnershipReconciler.SlotObservation> observations = new ArrayList<>(8);
        for (GrandExchangeReadOnlyGateway.SlotSnapshot slot : slots) {
            OwnedOfferLedger.Side side = null;
            if (slot.isOccupied()) {
                side = slot.isSelling() ? OwnedOfferLedger.Side.SELL : OwnedOfferLedger.Side.BUY;
            }
            observations.add(new OfferOwnershipReconciler.SlotObservation(
                    slot.getSlot(), slot.isOccupied(), slot.getItemId(), side,
                    slot.isOccupied() ? slot.getTotalQuantity() : 0,
                    slot.isOccupied() ? slot.getLimitPrice() : 0));
        }
        return observations;
    }

    private List<OfferPlacementVerifier.SlotObservation> toPlacementObservations(
            List<GrandExchangeReadOnlyGateway.SlotSnapshot> slots) {
        List<OfferPlacementVerifier.SlotObservation> observations = new ArrayList<>(8);
        for (GrandExchangeReadOnlyGateway.SlotSnapshot slot : slots) {
            OwnedOfferLedger.Side side = null;
            if (slot.isOccupied()) {
                side = slot.isSelling() ? OwnedOfferLedger.Side.SELL : OwnedOfferLedger.Side.BUY;
            }
            observations.add(new OfferPlacementVerifier.SlotObservation(
                    slot.getSlot(), slot.isOccupied(), slot.getItemId(), side,
                    slot.isOccupied() ? slot.getTotalQuantity() : 0,
                    slot.isOccupied() ? Math.toIntExact(slot.getLimitPrice()) : 0));
        }
        return observations;
    }

    static final class PlacementResult {
        private final boolean confirmed;
        private final int slot;
        private final boolean requestAccepted;
        private final boolean actionAttempted;
        private final String message;

        private PlacementResult(boolean confirmed, int slot, boolean requestAccepted,
                                boolean actionAttempted, String message) {
            this.confirmed = confirmed;
            this.slot = slot;
            this.requestAccepted = requestAccepted;
            this.actionAttempted = actionAttempted;
            this.message = message;
        }

        static PlacementResult failed(String message) {
            return new PlacementResult(false, -1, false, false, message);
        }

        static PlacementResult failedAfterAction(String message) {
            return new PlacementResult(false, -1, false, true, message);
        }

        boolean isConfirmed() { return confirmed; }
        int getSlot() { return slot; }
        boolean isRequestAccepted() { return requestAccepted; }
        boolean isActionAttempted() { return actionAttempted; }
        String getMessage() { return message; }
    }
}
