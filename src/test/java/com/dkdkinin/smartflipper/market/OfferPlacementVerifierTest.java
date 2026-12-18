package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OfferPlacementVerifierTest {
    private List<OfferPlacementVerifier.SlotObservation> slots() {
        List<OfferPlacementVerifier.SlotObservation> result = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            result.add(empty(i));
        }
        return result;
    }

    private OfferPlacementVerifier.SlotObservation empty(int slot) {
        return new OfferPlacementVerifier.SlotObservation(slot, false, 0, null, 0, 0);
    }

    private OfferPlacementVerifier.SlotObservation offer(int slot, int itemId,
            OwnedOfferLedger.Side side, int quantity, int price) {
        return new OfferPlacementVerifier.SlotObservation(
                slot, true, itemId, side, quantity, price);
    }

    @Test
    void registersOnlyOneVerifiedNewOffer() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferPlacementVerifier.SlotObservation> before = slots();
        List<OfferPlacementVerifier.SlotObservation> after = slots();
        after.set(4, offer(4, 4151, OwnedOfferLedger.Side.BUY, 10, 100));

        OfferPlacementVerifier.Result result = new OfferPlacementVerifier().verifyAndRegister(
                ledger, before, after, 4151, OwnedOfferLedger.Side.BUY, 10, 100, 4, 2_000);

        assertTrue(result.success());
        assertEquals(4, result.slot());
        assertEquals(1, ledger.size());
        assertTrue(ledger.isOwnedAndMatches(4, 4151, OwnedOfferLedger.Side.BUY));
    }

    @Test
    void rejectsMultipleNewOffersAndDoesNotClaimEither() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferPlacementVerifier.SlotObservation> before = slots();
        List<OfferPlacementVerifier.SlotObservation> after = slots();
        after.set(1, offer(1, 4151, OwnedOfferLedger.Side.BUY, 10, 100));
        after.set(2, offer(2, 995, OwnedOfferLedger.Side.SELL, 5, 200));

        OfferPlacementVerifier.Result result = new OfferPlacementVerifier().verifyAndRegister(
                ledger, before, after, 4151, OwnedOfferLedger.Side.BUY, 10, 100, -1, 2_000);

        assertFalse(result.success());
        assertEquals(OfferPlacementVerifier.Failure.MULTIPLE_NEW_OFFERS, result.failure());
        assertEquals(0, ledger.size());
    }

    @Test
    void rejectsUnexpectedExistingSlotChanges() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferPlacementVerifier.SlotObservation> before = slots();
        List<OfferPlacementVerifier.SlotObservation> after = slots();
        before.set(0, offer(0, 995, OwnedOfferLedger.Side.BUY, 10, 100));
        after.set(0, empty(0));
        after.set(1, offer(1, 4151, OwnedOfferLedger.Side.BUY, 1, 150));

        OfferPlacementVerifier.Result result = new OfferPlacementVerifier().verifyAndRegister(
                ledger, before, after, 4151, OwnedOfferLedger.Side.BUY, 1, 150, -1, 2_000);

        assertEquals(OfferPlacementVerifier.Failure.EXISTING_SLOT_CHANGED, result.failure());
        assertEquals(0, ledger.size());
    }

    @Test
    void rejectsWrongSlotAndWrongOfferDetails() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferPlacementVerifier.SlotObservation> before = slots();
        List<OfferPlacementVerifier.SlotObservation> after = slots();
        after.set(3, offer(3, 4151, OwnedOfferLedger.Side.BUY, 9, 100));

        OfferPlacementVerifier verifier = new OfferPlacementVerifier();
        assertEquals(OfferPlacementVerifier.Failure.WRONG_SLOT,
                verifier.verifyAndRegister(ledger, before, after, 4151,
                        OwnedOfferLedger.Side.BUY, 9, 100, 2, 2_000).failure());
        assertEquals(OfferPlacementVerifier.Failure.DETAILS_MISMATCH,
                verifier.verifyAndRegister(ledger, before, after, 4151,
                        OwnedOfferLedger.Side.BUY, 10, 100, -1, 2_000).failure());
        assertEquals(0, ledger.size());
    }

    @Test
    void rejectsIncompleteSnapshotsWithoutClaimingOwnership() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        List<OfferPlacementVerifier.SlotObservation> before = slots();
        List<OfferPlacementVerifier.SlotObservation> after = slots();
        after.remove(7);

        OfferPlacementVerifier.Result result = new OfferPlacementVerifier().verifyAndRegister(
                ledger, before, after, 4151, OwnedOfferLedger.Side.BUY, 10, 100, -1, 2_000);

        assertEquals(OfferPlacementVerifier.Failure.INVALID_SNAPSHOT, result.failure());
        assertEquals(0, ledger.size());
    }
}
