package com.dkdkinin.smartflipper.market;

/** A timestamped snapshot from the OSRS Wiki Real-Time Prices API. */
public record PriceSnapshot(
        int itemId,
        long lowPrice,
        long highPrice,
        long lowTime,
        long highTime,
        long fetchedAtEpochSeconds) {

    public boolean hasUsablePrices() {
        return itemId > 0 && lowPrice > 0 && highPrice > 0
                && lowTime > 0 && highTime > 0;
    }

    /** Age of the older side: both instant-buy and instant-sell quotes must be fresh. */
    public long ageOfOldestQuoteSeconds() {
        long oldest = Math.min(lowTime, highTime);
        return oldest <= 0 ? Long.MAX_VALUE : Math.max(0, fetchedAtEpochSeconds - oldest);
    }
}
