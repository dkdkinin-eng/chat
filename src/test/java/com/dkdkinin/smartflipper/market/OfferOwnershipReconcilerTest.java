package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OfferOwnershipReconcilerTest {
    private List<OfferOwnershipReconciler.SlotObservation> emptySlots() {
        List<OfferOwnershipReconciler.SlotObservation> slots = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            slots.add(new OfferOwnershipReconciler.SlotObservation(i, false, 0, null, 0, 0));
        }
        return slots;
    }

    @Test
    void unknownOccupiedSlotIsForeignAndNeverAdopted() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferOwnershipReconciler.SlotObservation> slots = emptySlots();
        slots.set(3, new OfferOwnershipReconciler.SlotObservation(
                3, true, 4151, OwnedOfferLedger.Side.BUY, 10, 100));

        OfferOwnershipReconciler.Result result =
                new OfferOwnershipReconciler().reconcile(ledger, slots);

        assertTrue(result.validSnapshot());
        assertEquals(OfferOwnershipReconciler.Status.FOREIGN_OCCUPIED, result.slots().get(3).status());
        assertEquals(0, ledger.size());
    }

    @Test
    void matchingOwnedOfferRequiresExactItemSideQuantityAndPrice() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertTrue(ledger.register(new OwnedOfferLedger.OwnedOffer(
                2, 4151, OwnedOfferLedger.Side.BUY, 10, 100, 1_000)));
        List<OfferOwnershipReconciler.SlotObservation> slots = emptySlots();
        slots.set(2, new OfferOwnershipReconciler.SlotObservation(
                2, true, 4151, OwnedOfferLedger.Side.BUY, 10, 100));

        OfferOwnershipReconciler reconciler = new OfferOwnershipReconciler();
        assertEquals(OfferOwnershipReconciler.Status.OWNED_MATCH,
                reconciler.reconcile(ledger, slots).slots().get(2).status());

        slots.set(2, new OfferOwnershipReconciler.SlotObservation(
                2, true, 4151, OwnedOfferLedger.Side.BUY, 10, 101));
        assertEquals(OfferOwnershipReconciler.Status.OWNED_MISMATCH,
                reconciler.reconcile(ledger, slots).slots().get(2).status());

        slots.set(2, new OfferOwnershipReconciler.SlotObservation(
                2, true, 4151, OwnedOfferLedger.Side.BUY, 9, 100));
        assertEquals(OfferOwnershipReconciler.Status.OWNED_MISMATCH,
                reconciler.reconcile(ledger, slots).slots().get(2).status());

        slots.set(2, new OfferOwnershipReconciler.SlotObservation(
                2, true, 995, OwnedOfferLedger.Side.SELL, 10, 100));
        assertEquals(OfferOwnershipReconciler.Status.OWNED_MISMATCH,
                reconciler.reconcile(ledger, slots).slots().get(2).status());
        assertEquals(1, ledger.size());
    }

    @Test
    void ownershipIsReleasedOnlyAfterACompleteSnapshotConfirmsEmptySlot() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertTrue(ledger.register(new OwnedOfferLedger.OwnedOffer(
                5, 4151, OwnedOfferLedger.Side.SELL, 4, 120, 1_000)));

        OfferOwnershipReconciler.Result result =
                new OfferOwnershipReconciler().reconcile(ledger, emptySlots());

        assertTrue(result.validSnapshot());
        assertEquals(OfferOwnershipReconciler.Status.RELEASED_EMPTY, result.slots().get(5).status());
        assertEquals(0, ledger.size());
    }

    @Test
    void incompleteOrDuplicateSnapshotCannotReleaseOwnership() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertTrue(ledger.register(new OwnedOfferLedger.OwnedOffer(
                0, 4151, OwnedOfferLedger.Side.BUY, 1, 100, 1_000)));
        List<OfferOwnershipReconciler.SlotObservation> incomplete = emptySlots();
        incomplete.remove(0);

        OfferOwnershipReconciler reconciler = new OfferOwnershipReconciler();
        assertFalse(reconciler.reconcile(ledger, incomplete).validSnapshot());
        assertEquals(1, ledger.size());

        List<OfferOwnershipReconciler.SlotObservation> duplicate = emptySlots();
        duplicate.set(7, new OfferOwnershipReconciler.SlotObservation(0, false, 0, null, 0, 0));
        assertFalse(reconciler.reconcile(ledger, duplicate).validSnapshot());
        assertEquals(1, ledger.size());
    }
}
