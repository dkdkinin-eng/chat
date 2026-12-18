package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BuyFillAccountingTest {
    @Test
    void fullFillHasNoRemainderAndUsesActualSpend() {
        BuyFillAccounting fill = new BuyFillAccounting(10, 10, 1_003);
        assertTrue(fill.hasFill());
        assertTrue(fill.isComplete());
        assertEquals(0, fill.unfilledQuantity());
        assertEquals(1_003, fill.totalSpentGp());
        assertEquals(101, fill.averageUnitCostRoundedUp());
    }

    @Test
    void partialFillKeepsFilledItemsAndReportsOnlyUnfilledRemainder() {
        BuyFillAccounting fill = new BuyFillAccounting(20, 7, 1_001);
        assertTrue(fill.hasFill());
        assertFalse(fill.isComplete());
        assertEquals(13, fill.unfilledQuantity());
        assertEquals(143, fill.averageUnitCostRoundedUp());
    }

    @Test
    void noFillHasZeroCostAndEntireQuantityRemaining() {
        BuyFillAccounting fill = new BuyFillAccounting(5, 0, 0);
        assertFalse(fill.hasFill());
        assertFalse(fill.isComplete());
        assertEquals(5, fill.unfilledQuantity());
        assertEquals(0, fill.averageUnitCostRoundedUp());
    }

    @Test
    void rejectsImpossibleFillSnapshots() {
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(5, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(5, 6, 100));
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(5, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(5, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuyFillAccounting(5, 1, -1));
    }

    @Test
    void roundsFractionalUnitCostUpWithoutOverflow() {
        BuyFillAccounting fill = new BuyFillAccounting(Long.MAX_VALUE, Long.MAX_VALUE - 1,
                Long.MAX_VALUE);
        assertEquals(2, fill.averageUnitCostRoundedUp());
    }
}
