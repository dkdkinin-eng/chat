package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.GameState;
import net.runelite.api.WorldType;
import net.runelite.client.plugins.microbot.Microbot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Read-only view of the live Grand Exchange slots.
 *
 * Every client API read is performed on Microbot's client thread. This class
 * deliberately exposes no placement, cancellation, or collection methods.
 */
final class GrandExchangeReadOnlyGateway {
    private static final int SLOT_COUNT = 8;
    private volatile String lastSnapshotDiagnostic = "Not checked";
    private volatile List<SlotSnapshot> lastSnapshot = List.of();
    private volatile long lastSnapshotEpochMillis;

    String getLastSnapshotDiagnostic() {
        return lastSnapshotDiagnostic;
    }

    List<SlotSnapshot> getLastSnapshot() {
        return lastSnapshot;
    }

    long getLastSnapshotEpochMillis() {
        return lastSnapshotEpochMillis;
    }

    Optional<List<SlotSnapshot>> snapshot() {
        if (Microbot.getClientThread() == null) {
            lastSnapshotDiagnostic = "Client thread unavailable";
            return Optional.empty();
        }
        lastSnapshotDiagnostic = "Reading GE slots";
        Optional<List<SlotSnapshot>> result;
        try {
            result = Microbot.getClientThread().runOnClientThreadOptional(this::readOnClientThread);
        } catch (RuntimeException failure) {
            lastSnapshotDiagnostic = "Client GE snapshot threw "
                    + failure.getClass().getSimpleName() + ": " + failure.getMessage();
            return Optional.empty();
        }
        if (result.isPresent()) {
            lastSnapshot = result.get();
            lastSnapshotEpochMillis = System.currentTimeMillis();
        }
        if (!result.isPresent() && "Reading GE slots".equals(lastSnapshotDiagnostic)) {
            lastSnapshotDiagnostic = "Client-thread snapshot returned no value";
        }
        return result;
    }

    private List<SlotSnapshot> readOnClientThread() {
        if (Microbot.getClient() == null) {
            lastSnapshotDiagnostic = "Client unavailable";
            return null;
        }
        if (Microbot.getClient().getGameState() != GameState.LOGGED_IN) {
            lastSnapshotDiagnostic = "Game state: " + Microbot.getClient().getGameState();
            return null;
        }

        GrandExchangeOffer[] offers = Microbot.getClient().getGrandExchangeOffers();
        if (offers == null || offers.length < SLOT_COUNT) {
            // Fail closed rather than treating an incomplete view as empty slots.
            lastSnapshotDiagnostic = offers == null ? "GE offer array is null"
                    : "GE offer array has " + offers.length + "/8 slots";
            return null;
        }

        // Slot access depends on the world currently being played, not the
        // account's membership-credit varbit. Microbot 2.6.74's getMaxSlots()
        // uses Rs2Player.isMember(), which can misreport the five extra slots
        // while the client is already in a members world.
        boolean membersWorld = Microbot.getClient().getWorldType() != null
                && Microbot.getClient().getWorldType().contains(WorldType.MEMBERS);
        int maxAccessibleSlots = membersWorld ? 8 : 3;
        java.util.Set<Integer> nativeAvailable = new java.util.HashSet<>();
        String availabilityDiagnostic = "world=" + (membersWorld ? "MEMBERS" : "F2P")
                + ", accessible slots=" + maxAccessibleSlots;
        try {
            net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeSlots[] availableSlots =
                    net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange.getAvailableSlots();
            if (availableSlots != null) {
                for (net.runelite.client.plugins.microbot.util.grandexchange.GrandExchangeSlots available : availableSlots) {
                    if (available != null) nativeAvailable.add(available.ordinal());
                }
                availabilityDiagnostic += ", native helper reports=" + nativeAvailable;
            }
        } catch (RuntimeException availabilityFailure) {
            // Preserve a useful F2P/member slot view even if Microbot's helper
            // fails. The offer array remains authoritative for occupancy.
            for (int slot = 0; slot < maxAccessibleSlots; slot++) {
                GrandExchangeOffer offer = offers[slot];
                if (offer == null || offer.getState() == GrandExchangeOfferState.EMPTY) {
                    nativeAvailable.add(slot);
                }
            }
            availabilityDiagnostic = "native availability read failed; used offer-array fallback: "
                    + availabilityFailure.getClass().getSimpleName() + ": " + availabilityFailure.getMessage();
        }

        List<SlotSnapshot> result = new ArrayList<>(SLOT_COUNT);
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            GrandExchangeOffer offer = offers[slot];
            if (offer == null) {
                result.add(SlotSnapshot.empty(slot, slot < maxAccessibleSlots));
                continue;
            }

            GrandExchangeOfferState state = offer.getState();
            int itemId = offer.getItemId();
            // Match Microbot's own isSlotAvailable() semantics: EMPTY state is
            // authoritative. The client can retain a stale item ID in an empty slot.
            if (state == GrandExchangeOfferState.EMPTY) {
                result.add(SlotSnapshot.empty(slot, slot < maxAccessibleSlots));
                continue;
            }
            if (state == null) {
                lastSnapshotDiagnostic = "Slot " + slot + " has null state (item " + itemId + ")";
                return null;
            }
            int filled = offer.getQuantitySold();
            int total = offer.getTotalQuantity();
            long price = offer.getPrice();
            long spent = offer.getSpent();

            if (itemId <= 0 || total <= 0 || filled < 0
                    || filled > total || price <= 0 || spent < 0) {
                // A contradictory active slot invalidates the entire snapshot.
                lastSnapshotDiagnostic = "Slot " + slot + " invalid: state=" + state
                        + ", item=" + itemId + ", filled=" + filled + "/" + total
                        + ", price=" + price + ", spent=" + spent;
                return null;
            }

            String stateName = state.name();
            boolean selling;
            if (stateName.endsWith("_SELL") || stateName.equals("SELLING")
                    || stateName.equals("SOLD")) {
                selling = true;
            } else if (stateName.endsWith("_BUY") || stateName.equals("BUYING")
                    || stateName.equals("BOUGHT")) {
                selling = false;
            } else {
                // Unknown active states must never be guessed.
                lastSnapshotDiagnostic = "Slot " + slot + " has unsupported state " + stateName;
                return null;
            }

            String itemName = Microbot.getRs2ItemManager() == null ? null
                    : Optional.ofNullable(Microbot.getRs2ItemManager().getItemComposition(itemId))
                            .map(net.runelite.api.ItemComposition::getName).orElse(null);
            result.add(new SlotSnapshot(slot, true, itemId, false, itemName, stateName, selling,
                    filled, total, price, spent));
        }
        StringBuilder summary = new StringBuilder("8 slots: ");
        for (SlotSnapshot slot : result) {
            if (summary.length() > 8) summary.append(' ');
            summary.append(slot.slot).append(':');
            summary.append(slot.occupied ? slot.state + "#" + slot.itemId : "EMPTY");
        }
        lastSnapshotDiagnostic = summary + " | " + availabilityDiagnostic;
        return Collections.unmodifiableList(result);
    }

    static final class SlotSnapshot {
        private final int slot;
        private final boolean occupied;
        private final int itemId;
        private final boolean available;
        private final String itemName;
        private final String state;
        private final boolean selling;
        private final int filledQuantity;
        private final int totalQuantity;
        private final long limitPrice;
        private final long transactedGp;

        private SlotSnapshot(int slot, boolean occupied, int itemId, boolean available,
                             String itemName, String state, boolean selling,
                             int filledQuantity, int totalQuantity, long limitPrice, long transactedGp) {
            this.slot = slot;
            this.occupied = occupied;
            this.itemId = itemId;
            this.available = available;
            this.itemName = itemName;
            this.state = state;
            this.selling = selling;
            this.filledQuantity = filledQuantity;
            this.totalQuantity = totalQuantity;
            this.limitPrice = limitPrice;
            this.transactedGp = transactedGp;
        }

        private static SlotSnapshot empty(int slot, boolean available) {
            return new SlotSnapshot(slot, false, 0, available, null, "EMPTY", false, 0, 0, 0, 0);
        }

        int getSlot() { return slot; }
        boolean isOccupied() { return occupied; }
        int getItemId() { return itemId; }
        boolean isAvailable() { return available; }
        String getItemName() { return itemName; }
        String getState() { return state; }
        boolean isSelling() { return selling; }
        int getFilledQuantity() { return filledQuantity; }
        int getTotalQuantity() { return totalQuantity; }
        long getLimitPrice() { return limitPrice; }
        long getTransactedGp() { return transactedGp; }
    }
}
