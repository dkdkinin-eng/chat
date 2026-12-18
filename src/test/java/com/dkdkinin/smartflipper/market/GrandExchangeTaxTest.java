package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrandExchangeTaxTest {
    @Test
    void roundsTwoPercentDownToWholeGp() {
        assertEquals(0L, GrandExchangeTax.calculate("Any item", 49));
        assertEquals(1L, GrandExchangeTax.calculate("Any item", 50));
        assertEquals(2_200L, GrandExchangeTax.calculate("Any item", 110_000));
    }

    @Test
    void appliesFiveMillionGpCap() {
        assertEquals(5_000_000L, GrandExchangeTax.calculate("Any item", 1_000_000_000L));
    }

    @Test
    void doesNotTaxDocumentedExemptItems() {
        assertTrue(GrandExchangeTax.isExempt("Bronze arrow"));
        assertTrue(GrandExchangeTax.isExempt("Games necklace(8)"));
        assertEquals(0L, GrandExchangeTax.calculate("Bronze arrow", 1_000_000));
    }
    @Test
    void matchesTaxExemptVariantsPrecisely() {
        assertTrue(GrandExchangeTax.isExempt("Energy potion(4)"));
        assertTrue(GrandExchangeTax.isExempt("Ardougne teleport (tablet)"));
        assertTrue(GrandExchangeTax.isExempt("Watering can(0)"));
        assertEquals(20_000L, GrandExchangeTax.calculate("Watering can(8)", 1_000_000L));
    }

}
