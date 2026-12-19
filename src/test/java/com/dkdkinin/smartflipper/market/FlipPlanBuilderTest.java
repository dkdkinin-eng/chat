package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class FlipPlanBuilderTest {
    private Opportunity opportunity(long buy, long sell, long tax, long net, long buyLimit) {
        return new Opportunity(4151, "Abyssal whip", buy, sell, tax, net,
                18.0, buyLimit, 500, 5);
    }

    @Test
    void buildsFundablePlanWithinCapitalAllocationAndBuyLimit() {
        Optional<FlipPlanBuilder.Plan> result =
                FlipPlanBuilder.build(opportunity(90, 110, 2, 18, 10), 900, 10);

        assertTrue(result.isPresent());
        assertEquals(10, result.get().quantity());
        assertEquals(900, result.get().maximumSpend());
        assertEquals(18, result.get().estimatedNetProfitPerItem());
        assertEquals(180, result.get().estimatedTotalNetProfit());
        assertEquals(25, result.get().initialWaitSeconds());
    }

    @Test
    void buildsAStarterOrderFromA25GpInventoryBalance() {
        Opportunity starterItem = new Opportunity(314, "Feather", 1, 3, 0,
                2, 200.0, 100, 500, 5);

        FlipPlanBuilder.Plan plan = FlipPlanBuilder.build(starterItem, 25, 1).orElseThrow();

        assertEquals(25, plan.quantity());
        assertEquals(25, plan.maximumSpend());
        assertEquals(50, plan.estimatedTotalNetProfit());
    }

    @Test
    void rejectsOpportunityBelowMinimumProfit() {
        assertFalse(FlipPlanBuilder.build(
                opportunity(100, 120, 2, 18, 10), 10_000, 19).isPresent());
    }

    @Test
    void rejectsInconsistentOrInvalidOpportunityValues() {
        assertFalse(FlipPlanBuilder.build(
                opportunity(100, 120, 2, 17, 10), 10_000, 18).isPresent());
        assertFalse(FlipPlanBuilder.build(
                opportunity(0, 120, 2, 118, 10), 10_000, 1).isPresent());
        assertFalse(FlipPlanBuilder.build(null, 10_000, 1).isPresent());
    }

    @Test
    void neverAllocatesMoreThanAvailableGpOrBuyLimit() {
        FlipPlanBuilder.Plan plan = FlipPlanBuilder.build(
                opportunity(250, 400, 8, 142, 3), 2_000, 100).orElseThrow();

        assertEquals(3, plan.quantity());
        assertEquals(750, plan.maximumSpend());
        assertTrue(plan.maximumSpend() <= 2_000);
    }
}
