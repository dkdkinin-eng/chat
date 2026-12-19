package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MarketScannerBudgetTest {
    @Test
    void includesItemsOnlyWhenBothQuotedSidesFitTheUnitBudget() {
        long now = 1_800_000_000L;
        PriceSnapshot affordable = new PriceSnapshot(1, 2_500, 3_900,
                now - 5, now - 5, now);
        PriceSnapshot tooExpensiveOnOneSide = new PriceSnapshot(2, 2_500, 4_500,
                now - 5, now - 5, now);
        PriceSnapshot tooExpensiveOnBothSides = new PriceSnapshot(3, 5_000, 5_500,
                now - 5, now - 5, now);

        assertTrue(MarketScanner.isWithinUnitBudget(affordable, 4_000));
        assertFalse(MarketScanner.isWithinUnitBudget(tooExpensiveOnOneSide, 4_000));
        assertFalse(MarketScanner.isWithinUnitBudget(tooExpensiveOnBothSides, 4_000));
    }

    @Test
    void rejectsMissingOrInvalidBudget() {
        assertFalse(MarketScanner.isWithinUnitBudget(null, 4_000));
        assertFalse(MarketScanner.isWithinUnitBudget(
                new PriceSnapshot(1, 100, 200, 1, 1, 1_800_000_000L), 4_000));
        assertFalse(MarketScanner.isWithinUnitBudget(
                new PriceSnapshot(1, 100, 200, 1_800_000_000L, 1_800_000_000L, 1_800_000_000L), 0));
    }
}
