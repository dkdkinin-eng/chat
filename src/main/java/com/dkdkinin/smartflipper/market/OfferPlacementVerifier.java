package com.dkdkinin.smartflipper.market;

import java.util.ArrayList;
import java.util.List;

/**
 * Verifies that a submitted offer appeared in exactly one previously empty
 * slot before granting the plugin ownership of that slot.
 */
public final class OfferPlacementVerifier {
    public enum Failure {
        NONE,
        INVALID_REQUEST,
        INVALID_SNAPSHOT,
        EXISTING_SLOT_CHANGED,
        NO_NEW_OFFER,
        MULTIPLE_NEW_OFFERS,
        WRONG_SLOT,
        DETAILS_MISMATCH,
        OWNERSHIP_CONFLICT
    }

    public static final class SlotObservation {
        private final int slot;
        private final boolean occupied;
        private final int itemId;
        private final OwnedOfferLedger.Side side;
        private final int totalQuantity;
        private final int limitPrice;

        public SlotObservation(int slot, boolean occupied, int itemId, OwnedOfferLedger.Side side,
                               int totalQuantity, int limitPrice) {
            if (slot < 0 || slot > 7) throw new IllegalArgumentException("slot must be 0..7");
            if (occupied && (itemId <= 0 || side == null || totalQuantity <= 0 || limitPrice <= 0)) {
                throw new IllegalArgumentException("occupied slots require complete offer details");
            }
            if (!occupied && (itemId != 0 || side != null || totalQuantity != 0 || limitPrice != 0)) {
                throw new IllegalArgumentException("empty slots cannot contain offer details");
            }
            this.slot = slot;
            this.occupied = occupied;
            this.itemId = itemId;
            this.side = side;
            this.totalQuantity = totalQuantity;
            this.limitPrice = limitPrice;
        }

        public int slot() { return slot; }
        public boolean occupied() { return occupied; }
        public int itemId() { return itemId; }
        public OwnedOfferLedger.Side side() { return side; }
        public int totalQuantity() { return totalQuantity; }
        public int limitPrice() { return limitPrice; }
    }

    public static final class Result {
        private final boolean success;
        private final int slot;
        private final Failure failure;

        private Result(boolean success, int slot, Failure failure) {
            this.success = success;
            this.slot = slot;
            this.failure = failure;
        }

        public boolean success() { return success; }
        public int slot() { return slot; }
        public Failure failure() { return failure; }
    }

    public Result verifyAndRegister(OwnedOfferLedger ledger,
                                    List<SlotObservation> before,
                                    List<SlotObservation> after,
                                    int expectedItemId,
                                    OwnedOfferLedger.Side expectedSide,
                                    int expectedQuantity,
                                    int expectedPrice,
                                    int requiredSlot,
                                    long registeredAtMillis) {
        if (ledger == null || expectedItemId <= 0 || expectedSide == null
                || expectedQuantity <= 0 || expectedPrice <= 0
                || requiredSlot < -1 || requiredSlot > 7 || registeredAtMillis <= 0) {
            return failure(Failure.INVALID_REQUEST);
        }
        SlotObservation[] oldSlots = indexComplete(before);
        SlotObservation[] newSlots = indexComplete(after);
        if (oldSlots == null || newSlots == null) return failure(Failure.INVALID_SNAPSHOT);

        List<SlotObservation> added = new ArrayList<>(1);
        for (int i = 0; i < 8; i++) {
            SlotObservation oldSlot = oldSlots[i];
            SlotObservation newSlot = newSlots[i];
            if (oldSlot.occupied()) {
                if (!newSlot.occupied()
                        || oldSlot.itemId() != newSlot.itemId()
                        || oldSlot.side() != newSlot.side()
                        || oldSlot.totalQuantity() != newSlot.totalQuantity()
                        || oldSlot.limitPrice() != newSlot.limitPrice()) {
                    return failure(Failure.EXISTING_SLOT_CHANGED);
                }
            } else if (newSlot.occupied()) {
                added.add(newSlot);
            }
        }

        if (added.isEmpty()) return failure(Failure.NO_NEW_OFFER);
        if (added.size() != 1) return failure(Failure.MULTIPLE_NEW_OFFERS);

        SlotObservation offer = added.get(0);
        if (requiredSlot >= 0 && offer.slot() != requiredSlot) return failure(Failure.WRONG_SLOT);
        if (offer.itemId() != expectedItemId || offer.side() != expectedSide
                || offer.totalQuantity() != expectedQuantity || offer.limitPrice() != expectedPrice) {
            return failure(Failure.DETAILS_MISMATCH);
        }

        OwnedOfferLedger.OwnedOffer owned = new OwnedOfferLedger.OwnedOffer(
                offer.slot(), offer.itemId(), offer.side(), offer.totalQuantity(),
                offer.limitPrice(), registeredAtMillis);
        if (!ledger.register(owned)) return failure(Failure.OWNERSHIP_CONFLICT);
        return new Result(true, offer.slot(), Failure.NONE);
    }

    private SlotObservation[] indexComplete(List<SlotObservation> slots) {
        if (slots == null || slots.size() != 8) return null;
        SlotObservation[] indexed = new SlotObservation[8];
        for (SlotObservation slot : slots) {
            if (slot == null || indexed[slot.slot()] != null) return null;
            indexed[slot.slot()] = slot;
        }
        for (SlotObservation slot : indexed) if (slot == null) return null;
        return indexed;
    }

    private Result failure(Failure failure) {
        return new Result(false, -1, failure);
    }
}
