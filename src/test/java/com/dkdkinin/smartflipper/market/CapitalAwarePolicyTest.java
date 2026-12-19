package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CapitalAwarePolicyTest {
    @Test
    void tinyBankrollUsesShortWaitAndOneSlot() {
        CapitalAwarePolicy.Plan plan = CapitalAwarePolicy.plan(900, 10, 100);
        assertEquals(8, plan.offerWaitSeconds());
        assertEquals(1, plan.maxConcurrentOffers());
        assertEquals(100, plan.allocationPercent());
        assertEquals(90, plan.quantity());
        assertEquals(900, plan.maximumSpend());
    }

    @Test
    void oneGpCanFundOneGpStarterItem() {
        CapitalAwarePolicy.Plan plan = CapitalAwarePolicy.plan(1, 1, 100);
        assertTrue(plan.isFundable());
        assertEquals(1, plan.quantity());
        assertEquals(1, plan.maximumSpend());
        assertEquals(100, plan.allocationPercent());
    }

    @Test
    void starterBankrollUsesAllAvailableGp() {
        CapitalAwarePolicy.Plan plan = CapitalAwarePolicy.plan(4_500, 100, 100);
        assertEquals(100, plan.allocationPercent());
        assertEquals(45, plan.quantity());
        assertEquals(4_500, plan.maximumSpend());
    }

    @Test
    void cannotCommitMoreThanBudgetOrBuyLimit() {
        CapitalAwarePolicy.Plan plan = CapitalAwarePolicy.plan(5_000, 30, 500);
        assertEquals(2, plan.maxConcurrentOffers());
        assertEquals(7, plan.offerWaitSeconds());
        assertEquals(100, plan.allocationPercent());
        assertEquals(166, plan.quantity());
        assertEquals(4_980, plan.maximumSpend());
    }

    @Test
    void higherCapitalUsesFasterWaitAndConservativeAllocation() {
        CapitalAwarePolicy.Plan plan = CapitalAwarePolicy.plan(1_000_000, 1_000, 500);
        assertEquals(6, plan.offerWaitSeconds());
        assertEquals(5, plan.maxConcurrentOffers());
        assertEquals(100, plan.allocationPercent());
        assertEquals(500, plan.quantity());
        assertEquals(500_000, plan.maximumSpend());
    }

    @Test
    void unaffordableItemProducesNoOrder() {
        assertFalse(CapitalAwarePolicy.plan(500, 600, 10).isFundable());
    }

    @Test
    void invalidInputsProduceNoOrder() {
        assertFalse(CapitalAwarePolicy.plan(0, 10, 10).isFundable());
        assertFalse(CapitalAwarePolicy.plan(1_000, 0, 10).isFundable());
        assertFalse(CapitalAwarePolicy.plan(1_000, 10, 0).isFundable());
    }
}
