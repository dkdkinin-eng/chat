package com.dkdkinin.smartflipper.market;

import java.util.Comparator;
import java.util.Optional;

/**
 * Conservative first-pass spread calculator.
 * Uses the API's low quote as an estimated buy-in and high quote as an
 * estimated sell-out; neither quote guarantees a fill.
 */
public final class OpportunityCalculator {
    private OpportunityCalculator() {}

    public static Optional<Opportunity> calculate(
            PriceSnapshot price,
            long buyLimit,
            long volume5m,
            long maxQuoteAgeSeconds,
            long minimumVolume5m,
            double minimumReturnPercent) {
        return calculate(Integer.toString(price == null ? 0 : price.itemId()), price, buyLimit,
                volume5m, maxQuoteAgeSeconds, minimumVolume5m, minimumReturnPercent);
    }

    public static Optional<Opportunity> calculate(
            String itemName,
            PriceSnapshot price,
            long buyLimit,
            long volume5m,
            long maxQuoteAgeSeconds,
            long minimumVolume5m,
            double minimumReturnPercent) {

        if (price == null || !price.hasUsablePrices() || buyLimit <= 0) {
            return Optional.empty();
        }

        long age = price.ageOfOldestQuoteSeconds();
        if (age > maxQuoteAgeSeconds || volume5m < minimumVolume5m) {
            return Optional.empty();
        }

        long buy = price.lowPrice();
        long sell = price.highPrice();
        if (sell <= buy) {
            return Optional.empty();
        }

        // OSRS GE tax is 2% of the sale price, capped at 5m GP.
        long tax = Math.min(5_000_000L, (long) Math.floor(sell * 0.02d));
        long net = sell - buy - tax;
        if (net <= 0) {
            return Optional.empty();
        }

        double roi = (net * 100.0d) / buy;
        if (roi < minimumReturnPercent) {
            return Optional.empty();
        }

        return Optional.of(new Opportunity(
                price.itemId(), itemName == null || itemName.isBlank() ? Integer.toString(price.itemId()) : itemName,
                buy, sell, tax, net, roi,
                buyLimit, volume5m, age));
    }

    public static Comparator<Opportunity> byEstimatedNetProfitPerItem() {
        return Comparator.comparingLong(Opportunity::estimatedNetProfitPerItem).reversed();
    }

    public static Comparator<Opportunity> byReturnPercent() {
        return Comparator.comparingDouble(Opportunity::estimatedReturnPercent).reversed();
    }
}
