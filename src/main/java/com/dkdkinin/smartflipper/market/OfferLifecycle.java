package com.dkdkinin.smartflipper.market;

/**
 * Pure, conservative lifecycle for one plugin-owned flip.
 *
 * This class does not interact with the client. Callers must feed it fresh GE
 * observations and must separately verify slot ownership before performing actions.
 */
public final class OfferLifecycle {
    public enum State {
        NEW,
        BUY_PENDING,
        BUY_CANCEL_PENDING,
        BUY_COLLECT_PENDING,
        INVENTORY_READY,
        SELL_PENDING,
        SELL_CANCEL_PENDING,
        SELL_COLLECT_PENDING,
        COMPLETE,
        RECOVERY_REQUIRED
    }

    private final int itemId;
    private final int buySlot;
    private final long requestedQuantity;
    private State state = State.NEW;
    private long buyFilled;
    private long buySpentGp;
    private long sellFilled;
    private int sellSlot = -1;
    private long sellReceivedGp;
    private long activeSellFilled;
    private long activeSellReceivedGp;
    private long remainingInventory;
    private long lastObservationMillis;

    public OfferLifecycle(int itemId, int buySlot, long requestedQuantity) {
        if (itemId <= 0) throw new IllegalArgumentException("itemId must be positive");
        if (buySlot < 0 || buySlot > 7) throw new IllegalArgumentException("buy slot must be 0..7");
        if (requestedQuantity <= 0) throw new IllegalArgumentException("quantity must be positive");
        this.itemId = itemId;
        this.buySlot = buySlot;
        this.requestedQuantity = requestedQuantity;
    }

    public synchronized boolean startBuy(long observedAtMillis) {
        if (state != State.NEW || !validTime(observedAtMillis)) return false;
        lastObservationMillis = observedAtMillis;
        state = State.BUY_PENDING;
        return true;
    }

    /** Record a fresh observation of this exact buy offer. */
    public synchronized boolean observeBuy(int slot, int observedItemId, long filledQuantity,
                                           long spentGp, boolean offerActive, long observedAtMillis) {
        if (state != State.BUY_PENDING || !matches(slot, observedItemId, buySlot)
                || !validTime(observedAtMillis)) return false;
        if (filledQuantity < buyFilled || filledQuantity > requestedQuantity || spentGp < buySpentGp
                || (filledQuantity == 0 && spentGp != 0)
                || (filledQuantity > 0 && spentGp == 0)) return false;
        if (filledQuantity == buyFilled && spentGp < buySpentGp) return false;
        buyFilled = filledQuantity;
        buySpentGp = spentGp;
        lastObservationMillis = observedAtMillis;
        if (!offerActive) {
            remainingInventory = buyFilled;
            state = buyFilled > 0 ? State.BUY_COLLECT_PENDING : State.COMPLETE;
        }
        return true;
    }

    public synchronized boolean requestBuyCancel(long nowMillis) {
        if (state != State.BUY_PENDING || !validTime(nowMillis)) return false;
        lastObservationMillis = nowMillis;
        state = State.BUY_CANCEL_PENDING;
        return true;
    }

    /** Cancellation is not assumed from a timeout; a fresh empty-slot observation is required. */
    public synchronized boolean confirmBuyCancelled(int slot, int observedItemId,
                                                     boolean slotConfirmedEmpty, long finalFilledQuantity,
                                                     long finalSpentGp, long observedAtMillis) {
        if (state != State.BUY_CANCEL_PENDING || slot != buySlot || !slotConfirmedEmpty
                || !validTime(observedAtMillis)) return false;
        // A non-empty slot must never be treated as a successful cancellation.
        if (observedItemId != 0 || finalFilledQuantity < buyFilled
                || finalFilledQuantity > requestedQuantity || finalSpentGp < buySpentGp
                || (finalFilledQuantity == 0 && finalSpentGp != 0)
                || (finalFilledQuantity > 0 && finalSpentGp == 0)) return false;
        buyFilled = finalFilledQuantity;
        buySpentGp = finalSpentGp;
        lastObservationMillis = observedAtMillis;
        remainingInventory = buyFilled;
        state = buyFilled > 0 ? State.BUY_COLLECT_PENDING : State.COMPLETE;
        return true;
    }

    /** Confirm collection against the actual inventory quantity, including partial fills. */
    public synchronized boolean confirmBuyCollected(long observedInventoryQuantity, long observedAtMillis) {
        if (state != State.BUY_COLLECT_PENDING || observedInventoryQuantity != buyFilled
                || !validTime(observedAtMillis)) return false;
        remainingInventory = observedInventoryQuantity;
        lastObservationMillis = observedAtMillis;
        state = remainingInventory > 0 ? State.INVENTORY_READY : State.COMPLETE;
        return true;
    }

    public synchronized boolean startSell(int sellSlot, long observedAtMillis) {
        if (state != State.INVENTORY_READY || sellSlot < 0 || sellSlot > 7
                || !validTime(observedAtMillis)) return false;
        lastObservationMillis = observedAtMillis;
        activeSellFilled = 0;
        activeSellReceivedGp = 0;
        this.sellSlot = sellSlot;
        state = State.SELL_PENDING;
        return true;
    }

    /** Record a fresh observation of the plugin's sell offer. */
    public synchronized boolean observeSell(int sellSlot, int observedItemId, long soldQuantity,
                                            long receivedGp, boolean offerActive, long observedAtMillis) {
        if (state != State.SELL_PENDING || sellSlot != this.sellSlot
                || !matches(sellSlot, observedItemId, this.sellSlot) || !validTime(observedAtMillis)) return false;
        if (soldQuantity < activeSellFilled || soldQuantity > remainingInventory
                || receivedGp < activeSellReceivedGp
                || (soldQuantity == 0 && receivedGp != 0)
                || (soldQuantity > 0 && receivedGp == 0)) return false;

        long nextSellFilled = sellFilled;
        if (!offerActive) {
            try {
                nextSellFilled = Math.addExact(sellFilled, soldQuantity);
            } catch (ArithmeticException overflow) {
                return false;
            }
        }

        lastObservationMillis = observedAtMillis;
        if (offerActive) {
            activeSellFilled = soldQuantity;
            activeSellReceivedGp = receivedGp;
        } else {
            // Proceeds are committed only after collection verifies actual net GP.
            sellFilled = nextSellFilled;
            remainingInventory -= soldQuantity;
            activeSellFilled = 0;
            activeSellReceivedGp = 0;
            state = State.SELL_COLLECT_PENDING;
        }
        return true;
    }

    public synchronized boolean requestSellCancel(long nowMillis) {
        if (state != State.SELL_PENDING || !validTime(nowMillis)) return false;
        lastObservationMillis = nowMillis;
        state = State.SELL_CANCEL_PENDING;
        return true;
    }

    public synchronized boolean confirmSellCancelled(int slot, int observedItemId,
                                                       boolean slotConfirmedEmpty,
                                                       long finalSoldQuantity, long finalReceivedGp,
                                                       long inventoryQuantity,
                                                       long observedAtMillis) {
        if (state != State.SELL_CANCEL_PENDING || slot != sellSlot
                || !slotConfirmedEmpty || observedItemId != 0
                || !validTime(observedAtMillis)) return false;
        if (finalSoldQuantity < activeSellFilled || finalSoldQuantity > remainingInventory
                || finalReceivedGp < activeSellReceivedGp
                || (finalSoldQuantity == 0 && finalReceivedGp != 0)
                || (finalSoldQuantity > 0 && finalReceivedGp == 0)) return false;
        long expectedRemaining = remainingInventory - finalSoldQuantity;
        if (inventoryQuantity != expectedRemaining) return false;

        final long nextSellFilled;
        try {
            nextSellFilled = Math.addExact(sellFilled, finalSoldQuantity);
        } catch (ArithmeticException overflow) {
            return false;
        }
        sellFilled = nextSellFilled;
        activeSellFilled = 0;
        activeSellReceivedGp = 0;
        remainingInventory = inventoryQuantity;
        lastObservationMillis = observedAtMillis;
        state = State.SELL_COLLECT_PENDING;
        return true;
    }

    /** Commit actual net GP only after the slot-specific collection is verified. */
    public synchronized boolean confirmSellCollected(long inventoryQuantity, long netReceivedGp,
                                                      long observedAtMillis) {
        if (state != State.SELL_COLLECT_PENDING || inventoryQuantity != remainingInventory
                || netReceivedGp < 0 || !validTime(observedAtMillis)) return false;
        final long nextSellReceivedGp;
        try {
            nextSellReceivedGp = Math.addExact(sellReceivedGp, netReceivedGp);
        } catch (ArithmeticException overflow) {
            return false;
        }
        sellReceivedGp = nextSellReceivedGp;
        lastObservationMillis = observedAtMillis;
        state = inventoryQuantity > 0 ? State.INVENTORY_READY : State.COMPLETE;
        return true;
    }

    /** Use when observations contradict the tracked offer or a safe recovery is impossible. */
    public synchronized void requireRecovery() {
        if (state != State.COMPLETE) state = State.RECOVERY_REQUIRED;
    }

    private boolean matches(int slot, int observedItemId, int expectedSlot) {
        return slot == expectedSlot && observedItemId == itemId;
    }

    private boolean validTime(long observedAtMillis) {
        return observedAtMillis > lastObservationMillis && observedAtMillis > 0;
    }

    public synchronized State state() { return state; }
    public synchronized long buyFilled() { return buyFilled; }
    public synchronized long buySpentGp() { return buySpentGp; }
    public synchronized long sellFilled() { return sellFilled; }
    public synchronized long sellReceivedGp() { return sellReceivedGp; }
    public synchronized long remainingInventory() { return remainingInventory; }
    public synchronized long requestedQuantity() { return requestedQuantity; }
    public synchronized int itemId() { return itemId; }
    public synchronized int buySlot() { return buySlot; }
    public synchronized long lastObservationMillis() { return lastObservationMillis; }
}
