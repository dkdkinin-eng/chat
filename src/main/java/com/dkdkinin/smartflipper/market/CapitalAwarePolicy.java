package com.dkdkinin.smartflipper.market;

/**
 * Progressive order sizing against the available bankroll.
 * This class only plans a possible order; it never places or simulates a fill.
 */
public final class CapitalAwarePolicy {
    private CapitalAwarePolicy() {}

    public static final class Plan {
        private final long quantity;
        private final long maximumSpend;
        private final int offerWaitSeconds;
        private final int maxConcurrentOffers;
        private final int allocationPercent;

        private Plan(long quantity, long maximumSpend, int offerWaitSeconds,
                     int maxConcurrentOffers, int allocationPercent) {
            this.quantity = quantity;
            this.maximumSpend = maximumSpend;
            this.offerWaitSeconds = offerWaitSeconds;
            this.maxConcurrentOffers = maxConcurrentOffers;
            this.allocationPercent = allocationPercent;
        }

        public long quantity() { return quantity; }
        public long maximumSpend() { return maximumSpend; }
        public int offerWaitSeconds() { return offerWaitSeconds; }
        public int maxConcurrentOffers() { return maxConcurrentOffers; }
        public int allocationPercent() { return allocationPercent; }
        public boolean isFundable() { return quantity > 0 && maximumSpend > 0; }
    }

    /**
     * Uses the full currently free GP, bounded by the item's GE buy limit.
     * The executor must subtract active offer commitments before calling this method.
     */
    public static Plan plan(long availableGp, long unitBuyPrice, long itemBuyLimit) {
        if (availableGp <= 0 || unitBuyPrice <= 0 || itemBuyLimit <= 0) {
            return new Plan(0, 0, waitFor(availableGp), slotsFor(availableGp), allocationFor(availableGp));
        }

        int allocation = allocationFor(availableGp);
        long budget = (availableGp / 100L) * allocation
                + ((availableGp % 100L) * allocation) / 100L;
        long quantity = Math.min(itemBuyLimit, budget / unitBuyPrice);
        long spend = quantity * unitBuyPrice;
        return new Plan(quantity, spend, waitFor(availableGp),
                slotsFor(availableGp), allocation);
    }

    public static int waitFor(long availableGp) {
        // High-volume starter items should not leave the engine idle for
        // 25 seconds before it can reprice and move to another candidate.
        if (availableGp < 1_000L) return 8;
        if (availableGp < 10_000L) return 7;
        if (availableGp < 100_000L) return 6;
        return 6;
    }

    public static int allocationFor(long availableGp) {
        // The user explicitly wants the available bankroll put to work.
        // Buy quantity is still capped by the item GE limit and integer bounds.
        return availableGp > 0 ? 100 : 0;
    }

    public static int slotsFor(long availableGp) {
        if (availableGp < 1_000L) return 1;
        if (availableGp < 10_000L) return 2;
        if (availableGp < 100_000L) return 3;
        return 5;
    }
}
