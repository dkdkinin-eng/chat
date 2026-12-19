package com.dkdkinin.smartflipper.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;

/**
 * Staged sell pricing: begin near the midpoint, step down after a resting
 * interval while protecting the minimum net profit, and permit fast liquidation
 * only when no deployable GP remains.
 */
public final class SellPricingPolicy {
    private SellPricingPolicy() {}

    public static long initialMidpoint(long buySidePrice, long sellSidePrice) {
        if (buySidePrice <= 0 || sellSidePrice < buySidePrice) return 0;
        return buySidePrice + (sellSidePrice - buySidePrice) / 2;
    }

    public static OptionalLong nextPrice(String itemName, long currentPrice,
                                         long actualBuyCostPerItem,
                                         double adjustmentPercent,
                                         long minimumNetProfitPerItem,
                                         long availableGp,
                                         long fastSellReference) {
        if (currentPrice <= 1 || actualBuyCostPerItem < 0
                || minimumNetProfitPerItem < 0 || !Double.isFinite(adjustmentPercent)
                || adjustmentPercent < 1.0d || adjustmentPercent > 5.0d
                || fastSellReference <= 0) {
            return OptionalLong.empty();
        }
        long reduced;
        try {
            reduced = BigDecimal.valueOf(currentPrice)
                    .multiply(BigDecimal.ONE.subtract(
                            BigDecimal.valueOf(adjustmentPercent)
                                    .divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP)))
                    .setScale(0, RoundingMode.FLOOR).longValueExact();
        } catch (ArithmeticException invalid) {
            return OptionalLong.empty();
        }
        reduced = Math.max(1L, Math.min(currentPrice - 1L, reduced));
        if (availableGp <= 0) {
            // Do not undercut the observed best-buy reference indefinitely.
            // If our ask is already at or below it, further reductions are
            // unlikely to improve execution and would only deepen the loss.
            if (currentPrice <= fastSellReference) return OptionalLong.empty();
            return OptionalLong.of(Math.max(1L, Math.min(reduced, fastSellReference)));
        }
        long tax = GrandExchangeTax.calculate(itemName, reduced);
        return reduced - tax - actualBuyCostPerItem >= minimumNetProfitPerItem
                ? OptionalLong.of(reduced) : OptionalLong.empty();
    }
}
