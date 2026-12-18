package com.dkdkinin.smartflipper.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reconciles the plugin's in-memory ownership ledger against one complete,
 * fresh client snapshot. Unknown offers are never adopted.
 */
public final class OfferOwnershipReconciler {
    public enum Status {
        AVAILABLE,
        RELEASED_EMPTY,
        OWNED_MATCH,
        OWNED_MISMATCH,
        FOREIGN_OCCUPIED
    }

    public static final class SlotObservation {
        private final int slot;
        private final boolean occupied;
        private final int itemId;
        private final OwnedOfferLedger.Side side;
        private final int totalQuantity;
        private final long limitPrice;

        public SlotObservation(int slot, boolean occupied, int itemId, OwnedOfferLedger.Side side,
                               int totalQuantity, long limitPrice) {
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
        public long limitPrice() { return limitPrice; }
    }

    public static final class SlotResult {
        private final int slot;
        private final Status status;

        private SlotResult(int slot, Status status) {
            this.slot = slot;
            this.status = status;
        }

        public int slot() { return slot; }
        public Status status() { return status; }
    }

    public static final class Result {
        private final boolean validSnapshot;
        private final List<SlotResult> slots;

        private Result(boolean validSnapshot, List<SlotResult> slots) {
            this.validSnapshot = validSnapshot;
            this.slots = Collections.unmodifiableList(new ArrayList<>(slots));
        }

        public boolean validSnapshot() { return validSnapshot; }
        public List<SlotResult> slots() { return slots; }
    }

    public Result reconcile(OwnedOfferLedger ledger, List<SlotObservation> observations) {
        if (ledger == null || !isCompleteSnapshot(observations)) {
            return new Result(false, Collections.emptyList());
        }

        SlotObservation[] bySlot = new SlotObservation[8];
        for (SlotObservation observation : observations) bySlot[observation.slot()] = observation;

        List<SlotResult> results = new ArrayList<>(8);
        for (int slot = 0; slot < bySlot.length; slot++) {
            SlotObservation observed = bySlot[slot];
            java.util.Optional<OwnedOfferLedger.OwnedOffer> owned = ledger.get(slot);

            if (!observed.occupied()) {
                if (owned.isPresent() && ledger.releaseAfterConfirmedEmpty(slot, true)) {
                    results.add(new SlotResult(slot, Status.RELEASED_EMPTY));
                } else {
                    results.add(new SlotResult(slot, Status.AVAILABLE));
                }
            } else if (!owned.isPresent()) {
                results.add(new SlotResult(slot, Status.FOREIGN_OCCUPIED));
            } else if (owned.get().matches(observed.itemId(), observed.side())
                    && owned.get().requestedQuantity() == observed.totalQuantity()
                    && owned.get().limitPrice() == observed.limitPrice()) {
                results.add(new SlotResult(slot, Status.OWNED_MATCH));
            } else {
                // Keep the ledger entry so a mismatch cannot silently transfer ownership.
                results.add(new SlotResult(slot, Status.OWNED_MISMATCH));
            }
        }
        return new Result(true, results);
    }

    private boolean isCompleteSnapshot(List<SlotObservation> observations) {
        if (observations == null || observations.size() != 8) return false;
        boolean[] seen = new boolean[8];
        for (SlotObservation observation : observations) {
            if (observation == null || seen[observation.slot()]) return false;
            seen[observation.slot()] = true;
        }
        for (boolean present : seen) if (!present) return false;
        return true;
    }
}
