package com.dkdkinin.smartflipper.market;

/** A timestamped snapshot from the OSRS Wiki Real-Time Prices API. */
public final class PriceSnapshot {
    private static final long ALLOWED_FUTURE_CLOCK_SKEW_SECONDS = 60L;
    private final int itemId;
    private final long lowPrice;
    private final long highPrice;
    private final long lowTime;
    private final long highTime;
    private final long fetchedAtEpochSeconds;

    public PriceSnapshot(int itemId, long lowPrice, long highPrice,
                         long lowTime, long highTime, long fetchedAtEpochSeconds) {
        this.itemId = itemId;
        this.lowPrice = lowPrice;
        this.highPrice = highPrice;
        this.lowTime = lowTime;
        this.highTime = highTime;
        this.fetchedAtEpochSeconds = fetchedAtEpochSeconds;
    }

    public int itemId() { return itemId; }
    public long lowPrice() { return lowPrice; }
    public long highPrice() { return highPrice; }
    public long lowTime() { return lowTime; }
    public long highTime() { return highTime; }
    public long fetchedAtEpochSeconds() { return fetchedAtEpochSeconds; }

    public boolean hasUsablePrices() {
        return itemId > 0 && lowPrice > 0 && highPrice > 0
                && lowTime > 0 && highTime > 0
                && lowTime <= fetchedAtEpochSeconds + ALLOWED_FUTURE_CLOCK_SKEW_SECONDS
                && highTime <= fetchedAtEpochSeconds + ALLOWED_FUTURE_CLOCK_SKEW_SECONDS;
    }

    /** Age of the older side: both instant-buy and instant-sell quotes must be fresh. */
    public long ageOfOldestQuoteSeconds() {
        long oldest = Math.min(lowTime, highTime);
        long newest = Math.max(lowTime, highTime);
        if (oldest <= 0 || newest > fetchedAtEpochSeconds + ALLOWED_FUTURE_CLOCK_SKEW_SECONDS) {
            return Long.MAX_VALUE;
        }
        return Math.max(0, fetchedAtEpochSeconds - oldest);
    }
}
