package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FiveMinuteSnapshotTest {
    @Test
    void usesMoreConservativeLatestAndAveragePrices() {
        long now = 1_800_000_000L;
        PriceSnapshot latest = new PriceSnapshot(4151, 100, 130, now - 5, now - 4, now);
        FiveMinuteSnapshot fiveMinute = new FiveMinuteSnapshot(105, 125, 500, 300, now - 300);

        PriceSnapshot adjusted = fiveMinute.applyConservativeBounds(latest);

        assertNotNull(adjusted);
        assertEquals(105, adjusted.lowPrice());
        assertEquals(125, adjusted.highPrice());
        assertEquals(300, fiveMinute.balancedVolume());
    }

    @Test
    void keepsLatestPricesWhenTheyAreAlreadyMoreConservative() {
        long now = 1_800_000_000L;
        PriceSnapshot latest = new PriceSnapshot(4151, 110, 120, now - 5, now - 4, now);
        FiveMinuteSnapshot fiveMinute = new FiveMinuteSnapshot(105, 125, 500, 300, now - 300);

        PriceSnapshot adjusted = fiveMinute.applyConservativeBounds(latest);

        assertEquals(110, adjusted.lowPrice());
        assertEquals(120, adjusted.highPrice());
    }

    @Test
    void rejectsMissingAveragePrices() {
        long now = 1_800_000_000L;
        PriceSnapshot latest = new PriceSnapshot(4151, 100, 130, now - 5, now - 4, now);
        FiveMinuteSnapshot fiveMinute = new FiveMinuteSnapshot(0, 125, 500, 300, now - 300);

        assertNull(fiveMinute.applyConservativeBounds(latest));
    }
}
