package com.dkdkinin.smartflipper.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** Tracks only GE offers positively identified as belonging to this running plugin. */
public final class OwnedOfferLedger {
    public enum Side { BUY, SELL }

    public static final class OwnedOffer {
        private final int slot;
        private final int itemId;
        private final Side side;
        private final int requestedQuantity;
        private final int limitPrice;
        private final long registeredAtMillis;

        public OwnedOffer(int slot, int itemId, Side side, int requestedQuantity,
                          int limitPrice, long registeredAtMillis) {
            if (slot < 0 || slot > 7) throw new IllegalArgumentException("GE slot must be 0..7");
            if (itemId <= 0) throw new IllegalArgumentException("itemId must be positive");
            if (side == null) throw new IllegalArgumentException("side is required");
            if (requestedQuantity <= 0) throw new IllegalArgumentException("quantity must be positive");
            if (limitPrice <= 0) throw new IllegalArgumentException("limit price must be positive");
            if (registeredAtMillis <= 0) throw new IllegalArgumentException("registration time must be positive");
            this.slot = slot;
            this.itemId = itemId;
            this.side = side;
            this.requestedQuantity = requestedQuantity;
            this.limitPrice = limitPrice;
            this.registeredAtMillis = registeredAtMillis;
        }

        public int slot() { return slot; }
        public int itemId() { return itemId; }
        public Side side() { return side; }
        public int requestedQuantity() { return requestedQuantity; }
        public int limitPrice() { return limitPrice; }
        public long registeredAtMillis() { return registeredAtMillis; }

        public boolean matches(int observedItemId, Side observedSide) {
            return itemId == observedItemId && side == observedSide;
        }
    }

    private final OwnedOffer[] offers = new OwnedOffer[8];

    /** Register only after the client confirms the offer exists in this slot. */
    public synchronized boolean register(OwnedOffer offer) {
        if (offer == null || offers[offer.slot()] != null) return false;
        offers[offer.slot()] = offer;
        return true;
    }

    public synchronized Optional<OwnedOffer> get(int slot) {
        if (!validSlot(slot)) return Optional.empty();
        return Optional.ofNullable(offers[slot]);
    }

    public synchronized boolean isOwnedAndMatches(int slot, int observedItemId, Side observedSide) {
        if (!validSlot(slot) || observedSide == null || offers[slot] == null) return false;
        return offers[slot].matches(observedItemId, observedSide);
    }

    /** Release ownership only after a fresh observation confirms the slot is empty. */
    public synchronized boolean releaseAfterConfirmedEmpty(int slot, boolean confirmedEmpty) {
        if (!validSlot(slot) || !confirmedEmpty || offers[slot] == null) return false;
        offers[slot] = null;
        return true;
    }

    public synchronized List<OwnedOffer> snapshot() {
        List<OwnedOffer> result = new ArrayList<>();
        for (OwnedOffer offer : offers) if (offer != null) result.add(offer);
        return Collections.unmodifiableList(result);
    }

    public synchronized int size() {
        int count = 0;
        for (OwnedOffer offer : offers) if (offer != null) count++;
        return count;
    }

    public synchronized void clear() {
        for (int i = 0; i < offers.length; i++) offers[i] = null;
    }

    private static boolean validSlot(int slot) { return slot >= 0 && slot < 8; }
}
