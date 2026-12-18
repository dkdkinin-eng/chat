package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.GameState;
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

    Optional<List<SlotSnapshot>> snapshot() {
        if (Microbot.getClientThread() == null) {
            return Optional.empty();
        }
        return Microbot.getClientThread().runOnClientThreadOptional(this::readOnClientThread);
    }

    private List<SlotSnapshot> readOnClientThread() {
        if (Microbot.getClient() == null
                || Microbot.getClient().getGameState() != GameState.LOGGED_IN) {
            return null;
        }

        GrandExchangeOffer[] offers = Microbot.getClient().getGrandExchangeOffers();
        if (offers == null || offers.length < SLOT_COUNT) {
            // Fail closed rather than treating an incomplete view as empty slots.
            return null;
        }

        List<SlotSnapshot> result = new ArrayList<>(SLOT_COUNT);
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            GrandExchangeOffer offer = offers[slot];
            if (offer == null) {
                result.add(SlotSnapshot.empty(slot));
                continue;
            }

            GrandExchangeOfferState state = offer.getState();
            int itemId = offer.getItemId();
            if (state == GrandExchangeOfferState.EMPTY) {
                if (itemId != 0) return null;
                result.add(SlotSnapshot.empty(slot));
                continue;
            }
            int filled = offer.getQuantitySold();
            int total = offer.getTotalQuantity();
            long price = offer.getPrice();
            long spent = offer.getSpent();

            if (state == null || itemId <= 0 || total <= 0 || filled < 0
                    || filled > total || price <= 0 || spent < 0) {
                // A contradictory slot invalidates the entire snapshot.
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
                return null;
            }

            result.add(new SlotSnapshot(slot, true, itemId, stateName, selling,
                    filled, total, price, spent));
        }
        return Collections.unmodifiableList(result);
    }

    static final class SlotSnapshot {
        private final int slot;
        private final boolean occupied;
        private final int itemId;
        private final String state;
        private final boolean selling;
        private final int filledQuantity;
        private final int totalQuantity;
        private final long limitPrice;
        private final long transactedGp;

        private SlotSnapshot(int slot, boolean occupied, int itemId, String state,
                             boolean selling, int filledQuantity, int totalQuantity,
                             long limitPrice, long transactedGp) {
            this.slot = slot;
            this.occupied = occupied;
            this.itemId = itemId;
            this.state = state;
            this.selling = selling;
            this.filledQuantity = filledQuantity;
            this.totalQuantity = totalQuantity;
            this.limitPrice = limitPrice;
            this.transactedGp = transactedGp;
        }

        private static SlotSnapshot empty(int slot) {
            return new SlotSnapshot(slot, false, 0, "EMPTY", false, 0, 0, 0, 0);
        }

        int getSlot() { return slot; }
        boolean isOccupied() { return occupied; }
        int getItemId() { return itemId; }
        String getState() { return state; }
        boolean isSelling() { return selling; }
        int getFilledQuantity() { return filledQuantity; }
        int getTotalQuantity() { return totalQuantity; }
        long getLimitPrice() { return limitPrice; }
        long getTransactedGp() { return transactedGp; }
    }
}
