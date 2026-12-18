package com.dkdkinin.smartflipper.market;

/** An estimated flip. Values are estimates, not guaranteed executable prices. */
public record Opportunity(
        int itemId,
        String itemName,
        long estimatedBuyPrice,
        long estimatedSellPrice,
        long estimatedTax,
        long estimatedNetProfitPerItem,
        double estimatedReturnPercent,
        long estimatedBuyLimit,
        long volume5m,
        long quoteAgeSeconds) {
}
