package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.OwnedOfferLedger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GrandExchangeOwnedOfferControllerTest {
    @Test
    void buyCollectionAddsOnlyTheFilledQuantity() {
        assertEquals(7, GrandExchangeOwnedOfferController.expectedInventoryDelta(
                OwnedOfferLedger.Side.BUY, 7));
    }

    @Test
    void sellCollectionRemovesOnlyTheFilledQuantity() {
        assertEquals(-7, GrandExchangeOwnedOfferController.expectedInventoryDelta(
                OwnedOfferLedger.Side.SELL, 7));
    }

    @Test
    void rejectsInvalidCollectionAccountingInput() {
        assertThrows(IllegalArgumentException.class,
                () -> GrandExchangeOwnedOfferController.expectedInventoryDelta(null, 1));
        assertThrows(IllegalArgumentException.class,
                () -> GrandExchangeOwnedOfferController.expectedInventoryDelta(
                        OwnedOfferLedger.Side.BUY, -1));
    }
}
