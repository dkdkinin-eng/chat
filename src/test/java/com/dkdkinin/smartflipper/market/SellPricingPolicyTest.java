package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SellPricingPolicyTest {
    @Test
    void startsAtMidpointWithoutOverflow() {
        assertEquals(105, SellPricingPolicy.initialMidpoint(100, 110));
        assertEquals(1_500_000_000L,
                SellPricingPolicy.initialMidpoint(1_000_000_000L, 2_000_000_000L));
    }

    @Test
    void reducesByConfiguredPercentWhileProtectingProfit() {
        assertEquals(98, SellPricingPolicy.nextPrice(
                "Feather", 100, 90, 2.0d, 1, 50, 80).orElseThrow());
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 100, 99, 2.0d, 1, 50, 80).isEmpty());
    }

    @Test
    void onePercentStepCanPreserveProfitWhenTwoPercentCannot() {
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 100, 97, 2.0d, 1, 50, 80).isEmpty());
        assertEquals(99, SellPricingPolicy.nextPrice(
                "Feather", 100, 97, 1.0d, 1, 50, 80).orElseThrow());
    }

    @Test
    void allowsAggressiveLossOnlyWhenNoGpRemains() {
        assertEquals(80, SellPricingPolicy.nextPrice(
                "Feather", 100, 120, 2.0d, 1, 0, 80).orElseThrow());
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 100, 120, 2.0d, 1, 1, 80).isEmpty());
    }

    @Test
    void lastResortDoesNotUndercutTheFastSellReference() {
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 70, 120, 2.0d, 1, 0, 80).isEmpty());
    }

    @Test
    void doesNotPretendToReduceBelowOneGp() {
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 1, 1, 2.0d, 1, 0, 1).isEmpty());
    }

    @Test
    void rejectsAdjustmentsOutsideOneToFivePercent() {
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 100, 90, 0.5d, 1, 50, 80).isEmpty());
        assertTrue(SellPricingPolicy.nextPrice(
                "Feather", 100, 90, 5.1d, 1, 50, 80).isEmpty());
    }
}
