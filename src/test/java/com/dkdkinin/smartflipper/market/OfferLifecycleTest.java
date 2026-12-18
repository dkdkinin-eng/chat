package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OfferLifecycleTest {
    @Test
    void partialBuyCancellationPreservesFinalFillAndRequiresCollection() {
        OfferLifecycle flip = new OfferLifecycle(4151, 0, 10);
        assertTrue(flip.startBuy(1_000));
        assertTrue(flip.observeBuy(0, 4151, 1, 100, true, 2_000));
        assertTrue(flip.requestBuyCancel(3_000));

        assertFalse(flip.confirmBuyCancelled(0, 4151, true, 2, 201, 4_000));
        assertTrue(flip.confirmBuyCancelled(0, 0, true, 2, 201, 4_000));
        assertEquals(OfferLifecycle.State.BUY_COLLECT_PENDING, flip.state());
        assertEquals(2, flip.buyFilled());
        assertEquals(201, flip.buySpentGp());

        assertFalse(flip.confirmBuyCollected(1, 5_000));
        assertTrue(flip.confirmBuyCollected(2, 5_000));
        assertEquals(OfferLifecycle.State.INVENTORY_READY, flip.state());
        assertEquals(2, flip.remainingInventory());
    }

    @Test
    void fullBuyAndPartialThenCompleteSellTrackResidualInventoryAndNetGp() {
        OfferLifecycle flip = new OfferLifecycle(4151, 0, 5);
        assertTrue(flip.startBuy(1_000));
        assertTrue(flip.observeBuy(0, 4151, 5, 510, false, 2_000));
        assertEquals(OfferLifecycle.State.BUY_COLLECT_PENDING, flip.state());
        assertTrue(flip.confirmBuyCollected(5, 3_000));

        assertTrue(flip.startSell(0, 4_000));
        assertFalse(flip.observeSell(1, 4151, 2, 200, false, 5_000));
        assertTrue(flip.observeSell(0, 4151, 2, 200, false, 5_000));
        assertEquals(OfferLifecycle.State.SELL_COLLECT_PENDING, flip.state());
        assertEquals(3, flip.remainingInventory());
        assertTrue(flip.confirmSellCollected(3, 190, 6_000));
        assertEquals(OfferLifecycle.State.INVENTORY_READY, flip.state());
        assertEquals(190, flip.sellReceivedGp());

        assertTrue(flip.startSell(0, 7_000));
        assertTrue(flip.observeSell(0, 4151, 3, 330, false, 8_000));
        assertEquals(OfferLifecycle.State.SELL_COLLECT_PENDING, flip.state());
        assertEquals(5, flip.sellFilled());
        assertEquals(190, flip.sellReceivedGp());
        assertEquals(0, flip.remainingInventory());

        assertTrue(flip.confirmSellCollected(0, 320, 9_000));
        assertEquals(OfferLifecycle.State.COMPLETE, flip.state());
        assertEquals(510, flip.sellReceivedGp());
    }

    @Test
    void sellCancellationRequiresFinalFillMatchingInventoryAndVerifiedNetGp() {
        OfferLifecycle flip = new OfferLifecycle(4151, 0, 4);
        assertTrue(flip.startBuy(1_000));
        assertTrue(flip.observeBuy(0, 4151, 4, 400, false, 2_000));
        assertTrue(flip.confirmBuyCollected(4, 3_000));
        assertTrue(flip.startSell(1, 4_000));
        assertTrue(flip.observeSell(1, 4151, 1, 120, true, 5_000));
        assertTrue(flip.requestSellCancel(6_000));

        assertFalse(flip.confirmSellCancelled(1, 0, true, 2, 240, 3, 7_000));
        assertTrue(flip.confirmSellCancelled(1, 0, true, 2, 240, 2, 7_000));
        assertEquals(OfferLifecycle.State.SELL_COLLECT_PENDING, flip.state());
        assertTrue(flip.confirmSellCollected(2, 235, 8_000));
        assertEquals(OfferLifecycle.State.INVENTORY_READY, flip.state());
        assertEquals(2, flip.remainingInventory());
        assertEquals(235, flip.sellReceivedGp());
    }

    @Test
    void cumulativeNetSellProceedsOverflowIsRejectedWithoutMutation() {
        OfferLifecycle flip = new OfferLifecycle(4151, 0, 2);
        assertTrue(flip.startBuy(1_000));
        assertTrue(flip.observeBuy(0, 4151, 2, 2_000, false, 2_000));
        assertTrue(flip.confirmBuyCollected(2, 3_000));

        assertTrue(flip.startSell(1, 4_000));
        assertTrue(flip.observeSell(1, 4151, 1, 1, false, 5_000));
        assertTrue(flip.confirmSellCollected(1, Long.MAX_VALUE, 6_000));
        assertEquals(Long.MAX_VALUE, flip.sellReceivedGp());

        assertTrue(flip.startSell(2, 7_000));
        assertTrue(flip.observeSell(2, 4151, 1, 1, false, 8_000));
        assertFalse(flip.confirmSellCollected(0, 1, 9_000));
        assertEquals(OfferLifecycle.State.SELL_COLLECT_PENDING, flip.state());
        assertEquals(Long.MAX_VALUE, flip.sellReceivedGp());
        assertEquals(0, flip.remainingInventory());
        assertEquals(8_000, flip.lastObservationMillis());
    }

    @Test
    void rejectsWrongSlotsStaleObservationsAndInvalidTransitions() {
        OfferLifecycle flip = new OfferLifecycle(4151, 0, 2);
        assertFalse(flip.requestBuyCancel(1_000));
        assertTrue(flip.startBuy(1_000));
        assertFalse(flip.observeBuy(1, 4151, 1, 100, true, 2_000));
        assertFalse(flip.observeBuy(0, 4151, 1, 100, true, 1_000));
        assertFalse(flip.observeBuy(0, 4151, 3, 300, true, 2_000));
        assertTrue(flip.observeBuy(0, 4151, 1, 100, true, 2_000));
        flip.requireRecovery();
        assertEquals(OfferLifecycle.State.RECOVERY_REQUIRED, flip.state());
        assertFalse(flip.requestBuyCancel(3_000));
    }

    @Test
    void rejectsInvalidConstructionAndDoesNotCompleteWithoutObservedEmptySlot() {
        assertThrows(IllegalArgumentException.class, () -> new OfferLifecycle(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new OfferLifecycle(4151, 8, 1));
        assertThrows(IllegalArgumentException.class, () -> new OfferLifecycle(4151, 0, 0));

        OfferLifecycle flip = new OfferLifecycle(4151, 0, 1);
        assertTrue(flip.startBuy(1_000));
        assertTrue(flip.requestBuyCancel(2_000));
        assertFalse(flip.confirmBuyCancelled(0, 4151, true, 0, 0, 3_000));
        assertEquals(OfferLifecycle.State.BUY_CANCEL_PENDING, flip.state());
    }
}
