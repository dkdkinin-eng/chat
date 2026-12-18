package com.dkdkinin.smartflipper.market;

/**
 * Completed/active five-minute aggregate used to sanity-check the latest
 * transaction prints. Average prices are rounded against us: buy reference
 * up, sell reference down.
 */
public final class FiveMinuteSnapshot {
    private final long averageLowPriceCeiling;
    private final long averageHighPriceFloor;
    private final long balancedVolume;
    private final long bucketTimestamp;

    public FiveMinuteSnapshot(long averageLowPriceCeiling, long averageHighPriceFloor,
                               long highPriceVolume, long lowPriceVolume, long bucketTimestamp) {
        this.averageLowPriceCeiling = averageLowPriceCeiling;
        this.averageHighPriceFloor = averageHighPriceFloor;
        this.balancedVolume = Math.min(Math.max(0L, highPriceVolume), Math.max(0L, lowPriceVolume));
        this.bucketTimestamp = bucketTimestamp;
    }

    public long averageLowPriceCeiling() { return averageLowPriceCeiling; }
    public long averageHighPriceFloor() { return averageHighPriceFloor; }
    public long balancedVolume() { return balancedVolume; }
    public long bucketTimestamp() { return bucketTimestamp; }

    public boolean hasUsableAverages() {
        return averageLowPriceCeiling > 0 && averageHighPriceFloor > 0;
    }

    /**
     * Produces a deliberately cautious reference: use the higher buy-side
     * reference and lower sell-side reference from the latest print and the
     * five-minute average. This is still not an executable quote.
     */
    public PriceSnapshot applyConservativeBounds(PriceSnapshot latest) {
        if (latest == null || !latest.hasUsablePrices() || !hasUsableAverages()) {
            return null;
        }
        long buyReference = Math.max(latest.lowPrice(), averageLowPriceCeiling);
        long sellReference = Math.min(latest.highPrice(), averageHighPriceFloor);
        return new PriceSnapshot(latest.itemId(), buyReference, sellReference,
                latest.lowTime(), latest.highTime(), latest.fetchedAtEpochSeconds());
    }
}
