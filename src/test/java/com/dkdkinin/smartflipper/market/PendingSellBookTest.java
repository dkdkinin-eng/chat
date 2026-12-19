package com.dkdkinin.smartflipper.market;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PendingSellBookTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void bookTracksMultipleOffersAndMovesRepricedPositionBetweenSlots() {
        PendingSellBook book = new PendingSellBook();
        PendingSellPosition arrows = position(0, 882, "Bronze arrow", 100, 1_000);
        PendingSellPosition runes = position(1, 556, "Air rune", 50, 2_000);

        assertTrue(book.add(arrows));
        assertTrue(book.add(runes));
        assertEquals(2, book.size());
        assertTrue(book.containsItem(882));
        assertFalse(book.add(position(2, 882, "Bronze arrow", 10, 3_000)));

        PendingSellPosition repriced = arrows.reoffer(2, 9, 40_000, 25, 240);
        assertTrue(book.replace(882, repriced));
        assertEquals(75, book.getByItemId(882).remainingQuantity());
        assertEquals(25, book.getByItemId(882).cumulativeSoldQuantity());
        assertEquals(240, book.getByItemId(882).cumulativeNetProceedsGp());
        PendingSellPosition secondReprice = repriced.reoffer(2, 8, 80_000, 25, 190);
        assertTrue(book.replace(882, secondReprice));
        assertEquals(50, book.getByItemId(882).remainingQuantity());
        assertEquals(50, book.getByItemId(882).cumulativeSoldQuantity());
        assertEquals(430, book.getByItemId(882).cumulativeNetProceedsGp());
        assertEquals(2, book.size());
    }

    @Test
    void inventoryHeldPositionCanExistWithoutAReservedGeSlot() {
        PendingSellBook book = new PendingSellBook();
        PendingSellPosition held = position(0, 882, "Bronze arrow", 10, 1_000)
                .reoffer(-1, 0, 0, 0, 0);
        assertTrue(book.add(held));
        assertEquals(-1, book.getByItemId(882).slot());
    }

    @Test
    void completedPositionIsNotRecreatedAfterFinalFill() {
        PendingSellPosition original = position(0, 882, "Bronze arrow", 10, 1_000);
        assertNull(original.reoffer(0, 9, 40_000, 10, 90));
    }

    @Test
    void storeRoundTripsPositionsAndRejectsMalformedOrDuplicateState() throws Exception {
        Path file = temporaryDirectory.resolve("pending-sells.json");
        PendingSellStore store = new PendingSellStore(file);
        List<PendingSellPosition> positions = List.of(
                position(0, 882, "Bronze arrow", 100, 1_000),
                position(1, 556, "Air rune", 50, 2_000));

        store.save(positions);
        List<PendingSellPosition> loaded = store.load();
        assertEquals(2, loaded.size());
        assertEquals("Bronze arrow", loaded.get(0).itemName());
        assertEquals(100, loaded.get(0).remainingQuantity());
        assertEquals(12, loaded.get(1).currentSellPrice());

        Files.writeString(file, "{broken", StandardCharsets.UTF_8);
        assertThrows(IOException.class, store::load);

        Files.writeString(file,
                "[{\"slot\":0,\"itemId\":882,\"itemName\":\"A\",\"remainingQuantity\":1,"
                        + "\"originalBoughtQuantity\":1,\"totalBuyCostGp\":1,\"actualBuyCostPerItem\":1,"
                        + "\"currentSellPrice\":1,\"sellPlacedAtMillis\":1,\"cumulativeSoldQuantity\":0,"
                        + "\"cumulativeNetProceedsGp\":0},"
                        + "{\"slot\":0,\"itemId\":556,\"itemName\":\"B\",\"remainingQuantity\":1,"
                        + "\"originalBoughtQuantity\":1,\"totalBuyCostGp\":1,\"actualBuyCostPerItem\":1,"
                        + "\"currentSellPrice\":1,\"sellPlacedAtMillis\":1,\"cumulativeSoldQuantity\":0,"
                        + "\"cumulativeNetProceedsGp\":0}]",
                StandardCharsets.UTF_8);
        assertThrows(IOException.class, store::load);
    }

    @Test
    void positionRejectsUnreconciledQuantitiesAndOverflow() {
        assertThrows(IllegalArgumentException.class, () ->
                new PendingSellPosition(0, 882, "Bronze arrow", 8, 10,
                        100, 10, 12, 1_000, 1, 0));
        assertThrows(IllegalArgumentException.class, () ->
                new PendingSellPosition(0, 882, "Bronze arrow", Long.MAX_VALUE,
                        Long.MAX_VALUE, 100, 10, 12, 1_000, 1, 0));
    }

    private static PendingSellPosition position(int slot, int itemId, String name,
                                                long quantity, long placedAt) {
        return new PendingSellPosition(slot, itemId, name, quantity, quantity,
                quantity * 10, 10, 12, placedAt, 0, 0);
    }
}
