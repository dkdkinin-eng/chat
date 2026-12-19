package com.dkdkinin.smartflipper.market;

import java.util.Comparator;
import java.util.Optional;

/**
 * Conservative first-pass spread calculator.
 * Uses conservative price references derived from the latest low/high
 * transaction prints and five-minute average low/high prices. These are historical prints, not live
 * order-book quotes, and neither guarantees that an offer will fill.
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

        // Last traded prints are not an order book. Lean one GP toward the
        // opposite side so offers are more competitive, while retaining the
        // tax/profit checks below. This also rejects paper-thin 1 GP spreads.
        if (price.lowPrice() >= Long.MAX_VALUE || price.highPrice() <= 1L) {
            return Optional.empty();
        }
        long buy = price.lowPrice() + 1L;
        long sell = price.highPrice() - 1L;
        if (sell <= buy) {
            return Optional.empty();
        }

        long tax = GrandExchangeTax.calculate(itemName, sell);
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
