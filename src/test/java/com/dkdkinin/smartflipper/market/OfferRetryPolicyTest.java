package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OfferRetryPolicyTest {
    @Test
    void raisesBuyOfferOnlyWhileProfitFloorSurvives() {
        assertEquals(102L, OfferRetryPolicy.buyRetryPrice(
                "Abyssal whip", 100, 120, 2.0, 10).orElseThrow());
        assertTrue(OfferRetryPolicy.buyRetryPrice(
                "Abyssal whip", 115, 120, 2.0, 10).isEmpty());
    }

    @Test
    void lowersSellOfferOnlyWhileProfitFloorSurvives() {
        assertEquals(117L, OfferRetryPolicy.sellRetryPrice(
                "Abyssal whip", 120, 100, 2.0, 10).orElseThrow());
        assertTrue(OfferRetryPolicy.sellRetryPrice(
                "Abyssal whip", 110, 100, 2.0, 10).isEmpty());
    }

    @Test
    void respectsTaxExemptItemsWhenRepricing() {
        assertEquals(102L, OfferRetryPolicy.buyRetryPrice(
                "Bronze arrow", 100, 112, 2.0, 10).orElseThrow());
        assertEquals(117L, OfferRetryPolicy.sellRetryPrice(
                "Bronze arrow", 120, 100, 2.0, 17).orElseThrow());
    }

    @Test
    void rejectsUnsafeAdjustmentPercentagesAndInvalidPrices() {
        assertTrue(OfferRetryPolicy.buyRetryPrice(
                "Any item", 100, 200, 0.0, 1).isEmpty());
        assertTrue(OfferRetryPolicy.sellRetryPrice(
                "Any item", 100, 10, 6.0, 1).isEmpty());
        assertTrue(OfferRetryPolicy.buyRetryPrice(
                "Any item", 0, 200, 2.0, 1).isEmpty());
    }

    @Test
    void retryTimingIsBoundedToOneAttempt() {
        assertEquals(8, OfferRetryPolicy.DEFAULT_INITIAL_WAIT_SECONDS);
        assertEquals(4, OfferRetryPolicy.FINAL_WAIT_SECONDS);
        assertEquals(9, OfferRetryPolicy.BUY_RETRY_WAIT_SECONDS);
        assertEquals(1, OfferRetryPolicy.MAX_REPRICE_ATTEMPTS);
    }
}
