package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CapitalAllocationPolicyTest {
    @Test
    void microBankrollUsesLongWaitAndSingleOffer() {
        CapitalAllocationPolicy policy = CapitalAllocationPolicy.forBankroll(999);
        assertEquals(25, policy.offerWaitSeconds());
        assertEquals(1, policy.maxConcurrentOffers());
        assertEquals(85, policy.maxCapitalPerItemPercent());
        assertEquals(849, policy.maxGpPerItem());
    }

    @Test
    void scalesOfferCountAndWaitAsCapitalGrows() {
        CapitalAllocationPolicy small = CapitalAllocationPolicy.forBankroll(1_000);
        assertEquals(15, small.offerWaitSeconds());
        assertEquals(2, small.maxConcurrentOffers());
        assertEquals(700, small.maxGpPerItem());

        CapitalAllocationPolicy medium = CapitalAllocationPolicy.forBankroll(10_000);
        assertEquals(10, medium.offerWaitSeconds());
        assertEquals(3, medium.maxConcurrentOffers());
        assertEquals(5_000, medium.maxGpPerItem());

        CapitalAllocationPolicy large = CapitalAllocationPolicy.forBankroll(100_000);
        assertEquals(7, large.offerWaitSeconds());
        assertEquals(5, large.maxConcurrentOffers());
        assertEquals(35_000, large.maxGpPerItem());
    }

    @Test
    void zeroOrNegativeBankrollNeverCreatesSpendableBudget() {
        assertEquals(0, CapitalAllocationPolicy.forBankroll(0).maxGpPerItem());
        assertEquals(0, CapitalAllocationPolicy.forBankroll(-50).maxGpPerItem());
    }

    @Test
    void itemBudgetNeverExceedsAvailableBankroll() {
        for (long gp : new long[]{0, 1, 999, 1_000, 9_999, 10_000, 99_999, 100_000}) {
            CapitalAllocationPolicy policy = CapitalAllocationPolicy.forBankroll(gp);
            assertTrue(policy.maxGpPerItem() <= gp);
            assertTrue(policy.maxGpPerItem() >= 0);
        }
    }
}
