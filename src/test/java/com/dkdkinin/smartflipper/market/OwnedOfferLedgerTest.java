package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OwnedOfferLedgerTest {
    private OwnedOfferLedger.OwnedOffer offer(int slot, int itemId, OwnedOfferLedger.Side side) {
        return new OwnedOfferLedger.OwnedOffer(slot, itemId, side, 10, 125, 1_000L);
    }

    @Test
    void registersOnlyOneOwnedOfferPerSlot() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertTrue(ledger.register(offer(2, 4151, OwnedOfferLedger.Side.BUY)));
        assertFalse(ledger.register(offer(2, 995, OwnedOfferLedger.Side.BUY)));
        assertEquals(1, ledger.size());
    }

    @Test
    void refusesToManageForeignOrChangedOffers() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertTrue(ledger.register(offer(1, 4151, OwnedOfferLedger.Side.BUY)));
        assertTrue(ledger.isOwnedAndMatches(1, 4151, OwnedOfferLedger.Side.BUY));
        assertFalse(ledger.isOwnedAndMatches(1, 995, OwnedOfferLedger.Side.BUY));
        assertFalse(ledger.isOwnedAndMatches(1, 4151, OwnedOfferLedger.Side.SELL));
        assertFalse(ledger.isOwnedAndMatches(0, 4151, OwnedOfferLedger.Side.BUY));
    }

    @Test
    void timeoutDoesNotReleaseSlotOwnership() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        ledger.register(offer(0, 995, OwnedOfferLedger.Side.BUY));
        assertFalse(ledger.releaseAfterConfirmedEmpty(0, false));
        assertTrue(ledger.get(0).isPresent());
        assertTrue(ledger.releaseAfterConfirmedEmpty(0, true));
        assertFalse(ledger.get(0).isPresent());
    }

    @Test
    void invalidSlotsAndOfferDataAreRejected() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        assertFalse(ledger.register(null));
        assertFalse(ledger.get(-1).isPresent());
        assertFalse(ledger.get(8).isPresent());
        assertThrows(IllegalArgumentException.class,
                () -> new OwnedOfferLedger.OwnedOffer(8, 995, OwnedOfferLedger.Side.BUY, 1, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new OwnedOfferLedger.OwnedOffer(0, 0, OwnedOfferLedger.Side.BUY, 1, 1, 1));
    }

    @Test
    void snapshotIsImmutableAndContainsOnlyOwnedOffers() {
        OwnedOfferLedger ledger = new OwnedOfferLedger();
        ledger.register(offer(0, 995, OwnedOfferLedger.Side.BUY));
        List<OwnedOfferLedger.OwnedOffer> snapshot = ledger.snapshot();
        assertEquals(1, snapshot.size());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }
}
