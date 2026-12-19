package com.dkdkinin.smartflipper.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalLong;

/**
 * Pure pricing guard for the single permitted offer retry.
 * Callers must refresh market data and inspect the actual GE offer state
 * before applying a returned price.
 */
public final class OfferRetryPolicy {
    public static final int DEFAULT_INITIAL_WAIT_SECONDS = 8;
    public static final int FINAL_WAIT_SECONDS = 4;
    public static final int BUY_RETRY_WAIT_SECONDS = 9;
    public static final int MAX_REPRICE_ATTEMPTS = 1;

    private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);

    private OfferRetryPolicy() {
    }

    /**
     * Raises a buy offer only when the updated price still preserves the
     * requested minimum net profit at the freshly checked expected sale price.
     */
    public static OptionalLong buyRetryPrice(String itemName, long currentBuyPrice,
                                             long expectedSellPrice, double adjustmentPercent,
                                             long minimumNetProfit) {
        if (currentBuyPrice <= 0 || expectedSellPrice <= 0 || minimumNetProfit < 0
                || expectedSellPrice <= currentBuyPrice || !validPercent(adjustmentPercent)) {
            return OptionalLong.empty();
        }

        OptionalLong adjusted = adjust(currentBuyPrice, adjustmentPercent, RoundingMode.CEILING);
        if (adjusted.isEmpty() || adjusted.getAsLong() <= currentBuyPrice) {
            return OptionalLong.empty();
        }

        long saleAfterTax = expectedSellPrice - GrandExchangeTax.calculate(itemName, expectedSellPrice);
        return saleAfterTax - adjusted.getAsLong() >= minimumNetProfit
                ? adjusted : OptionalLong.empty();
    }

    /**
     * Lowers a sell offer only when the new price still covers actual buy cost,
     * GE tax, and the requested minimum net profit.
     */
    public static OptionalLong sellRetryPrice(String itemName, long currentSellPrice,
                                              long actualBuyCostPerItem, double adjustmentPercent,
                                              long minimumNetProfit) {
        if (currentSellPrice <= 0 || actualBuyCostPerItem < 0 || minimumNetProfit < 0
                || currentSellPrice <= actualBuyCostPerItem || !validPercent(adjustmentPercent)) {
            return OptionalLong.empty();
        }

        OptionalLong adjusted = adjust(currentSellPrice, -adjustmentPercent, RoundingMode.FLOOR);
        if (adjusted.isEmpty() || adjusted.getAsLong() <= 0
                || adjusted.getAsLong() >= currentSellPrice) {
            return OptionalLong.empty();
        }

        long saleAfterTax = adjusted.getAsLong()
                - GrandExchangeTax.calculate(itemName, adjusted.getAsLong());
        return saleAfterTax - actualBuyCostPerItem >= minimumNetProfit
                ? adjusted : OptionalLong.empty();
    }

    private static OptionalLong adjust(long currentPrice, double signedPercent, RoundingMode rounding) {
        try {
            BigDecimal multiplier = BigDecimal.ONE.add(
                    BigDecimal.valueOf(signedPercent).divide(ONE_HUNDRED, 8, RoundingMode.HALF_UP));
            long adjusted = BigDecimal.valueOf(currentPrice)
                    .multiply(multiplier)
                    .setScale(0, rounding)
                    .longValueExact();
            return adjusted > 0 ? OptionalLong.of(adjusted) : OptionalLong.empty();
        } catch (ArithmeticException | NumberFormatException invalid) {
            return OptionalLong.empty();
        }
    }

    private static boolean validPercent(double percent) {
        return Double.isFinite(percent) && percent > 0.0d && percent <= 5.0d;
    }
}
