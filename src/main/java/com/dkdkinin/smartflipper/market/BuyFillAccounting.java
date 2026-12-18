package com.dkdkinin.smartflipper.market;

/**
 * Validates a live buy-offer fill snapshot and derives conservative accounting values.
 * Values must come from a fresh Grand Exchange offer observation, never market estimates.
 */
public final class BuyFillAccounting {
    private final long requestedQuantity;
    private final long filledQuantity;
    private final long totalSpentGp;

    public BuyFillAccounting(long requestedQuantity, long filledQuantity, long totalSpentGp) {
        if (requestedQuantity <= 0) {
            throw new IllegalArgumentException("requested quantity must be positive");
        }
        if (filledQuantity < 0 || filledQuantity > requestedQuantity) {
            throw new IllegalArgumentException("filled quantity must be between zero and requested quantity");
        }
        if (totalSpentGp < 0) {
            throw new IllegalArgumentException("total spent GP cannot be negative");
        }
        if (filledQuantity == 0 && totalSpentGp != 0) {
            throw new IllegalArgumentException("an unfilled buy offer cannot have spend");
        }
        if (filledQuantity > 0 && totalSpentGp == 0) {
            throw new IllegalArgumentException("a filled buy offer must have positive spend");
        }
        this.requestedQuantity = requestedQuantity;
        this.filledQuantity = filledQuantity;
        this.totalSpentGp = totalSpentGp;
    }

    public long requestedQuantity() {
        return requestedQuantity;
    }

    public long filledQuantity() {
        return filledQuantity;
    }

    public long unfilledQuantity() {
        return requestedQuantity - filledQuantity;
    }

    public long totalSpentGp() {
        return totalSpentGp;
    }

    public boolean hasFill() {
        return filledQuantity > 0;
    }

    public boolean isComplete() {
        return filledQuantity == requestedQuantity;
    }

    /**
     * Returns the conservative per-item acquisition cost, rounded up.
     * Returns zero when no items were filled.
     */
    public long averageUnitCostRoundedUp() {
        if (filledQuantity == 0) {
            return 0;
        }
        return totalSpentGp / filledQuantity
                + (totalSpentGp % filledQuantity == 0 ? 0 : 1);
    }
}
