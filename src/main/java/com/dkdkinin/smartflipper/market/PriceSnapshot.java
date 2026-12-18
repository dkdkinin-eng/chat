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
        return itemId > 0 && lowPrice > 0 && highPrice > 0;
    }

    public long ageOfNewestQuoteSeconds() {
        long newest = Math.max(lowTime, highTime);
        return newest <= 0 ? Long.MAX_VALUE : Math.max(0, fetchedAtEpochSeconds - newest);
    }
}
