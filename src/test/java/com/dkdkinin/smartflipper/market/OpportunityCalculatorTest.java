package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpportunityCalculatorTest {
    @Test void calculatesNetProfitAfterGeTax() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(4151, 100_000, 110_000,
                now - 10, now - 10, now);
        Opportunity result = OpportunityCalculator.calculate(
                price, 8, 500, 60, 10, 1.0).orElseThrow();
        assertEquals(7_800, result.estimatedNetProfitPerItem());
        assertEquals(2_200, result.estimatedTax());
    }

    @Test void rejectsStaleQuotes() {
        PriceSnapshot price = new PriceSnapshot(4151, 100, 120, 1, 1, 1_800_000_000L);
        assertTrue(OpportunityCalculator.calculate(price, 100, 100, 60, 1, 0.1).isEmpty());
    }

    @Test void rejectsUnprofitableAfterTaxSpread() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(1, 100, 101, now, now, now);
        assertTrue(OpportunityCalculator.calculate(price, 100, 100, 60, 1, 0.0).isEmpty());
    }

    @Test void rejectsLowVolume() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(1, 100, 150, now, now, now);
        assertTrue(OpportunityCalculator.calculate(price, 100, 2, 60, 10, 0.1).isEmpty());
    }
    @Test void rejectsWhenOnlyOneQuoteSideIsFresh() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(4151, 100_000, 110_000,
                now - 600, now - 10, now);
        assertTrue(OpportunityCalculator.calculate(
                price, 8, 500, 60, 10, 1.0).isEmpty());
    }

    @Test void rejectsMissingQuoteTimestamp() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(4151, 100_000, 110_000,
                0, now - 10, now);
        assertTrue(OpportunityCalculator.calculate(
                price, 8, 500, 60, 10, 1.0).isEmpty());
    }

    @Test void appliesTaxExemptionToOpportunityProfit() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(882, 100, 150, now, now, now);
        Opportunity result = OpportunityCalculator.calculate(
                "Bronze arrow", price, 100, 100, 60, 1, 0.1).orElseThrow();
        assertEquals(0L, result.estimatedTax());
        assertEquals(50L, result.estimatedNetProfitPerItem());
    }

    @Test void rejectsFutureQuoteTimestamps() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(4151, 100_000, 110_000,
                now - 10, now + 120, now);
        assertTrue(OpportunityCalculator.calculate(
                price, 8, 500, 60, 10, 1.0).isEmpty());
    }

    @Test void allowsSmallClockSkewButNeverTreatsItAsNegativeAge() {
        long now = 1_800_000_000L;
        PriceSnapshot price = new PriceSnapshot(4151, 100_000, 110_000,
                now - 10, now + 30, now);
        Opportunity result = OpportunityCalculator.calculate(
                price, 8, 500, 60, 10, 1.0).orElseThrow();
        assertEquals(10L, result.quoteAgeSeconds());
    }

}
