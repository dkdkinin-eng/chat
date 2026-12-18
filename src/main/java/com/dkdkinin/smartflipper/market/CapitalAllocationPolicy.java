package com.dkdkinin.smartflipper.market;

/**
 * Conservative bankroll tiers for the future execution planner.
 *
 * This policy only describes limits; it does not place offers or assume fills.
 * Percentages cap a single item's commitment against currently available GP.
 */
public final class CapitalAllocationPolicy {
    private final long bankrollGp;
    private final int offerWaitSeconds;
    private final int maxConcurrentOffers;
    private final int maxCapitalPerItemPercent;

    private CapitalAllocationPolicy(long bankrollGp, int offerWaitSeconds,
                                    int maxConcurrentOffers, int maxCapitalPerItemPercent) {
        this.bankrollGp = bankrollGp;
        this.offerWaitSeconds = offerWaitSeconds;
        this.maxConcurrentOffers = maxConcurrentOffers;
        this.maxCapitalPerItemPercent = maxCapitalPerItemPercent;
    }

    public static CapitalAllocationPolicy forBankroll(long availableGp) {
        long bankroll = Math.max(0L, availableGp);
        if (bankroll < 1_000L) {
            return new CapitalAllocationPolicy(bankroll, 25, 1, 85);
        }
        if (bankroll < 10_000L) {
            return new CapitalAllocationPolicy(bankroll, 15, 2, 70);
        }
        if (bankroll < 100_000L) {
            return new CapitalAllocationPolicy(bankroll, 10, 3, 50);
        }
        return new CapitalAllocationPolicy(bankroll, 7, 5, 35);
    }

    /** Maximum GP budget for one item, rounded down and never above the bankroll. */
    public long maxGpPerItem() {
        return bankrollGp * maxCapitalPerItemPercent / 100L;
    }

    public long bankrollGp() { return bankrollGp; }
    public int offerWaitSeconds() { return offerWaitSeconds; }
    public int maxConcurrentOffers() { return maxConcurrentOffers; }
    public int maxCapitalPerItemPercent() { return maxCapitalPerItemPercent; }
}
