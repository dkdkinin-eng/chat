package com.dkdkinin.smartflipper.market;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Atomic JSON persistence for pending sells; malformed state fails closed. */
public final class PendingSellStore {
    private static final Type POSITION_LIST = new TypeToken<List<PendingSellPosition>>() { }.getType();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Path file;

    public PendingSellStore(Path file) {
        if (file == null) throw new IllegalArgumentException("file is required");
        this.file = file;
    }

    public List<PendingSellPosition> load() throws IOException {
        if (!Files.exists(file)) return new ArrayList<>();
        try {
            List<PendingSellPosition> positions = gson.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), POSITION_LIST);
            if (positions == null) throw new IOException("Pending sell file contains null state.");
            Set<Integer> slots = new HashSet<>();
            Set<Integer> items = new HashSet<>();
            List<PendingSellPosition> validated = new ArrayList<>(positions.size());
            for (PendingSellPosition position : positions) {
                if (position == null || !items.add(position.itemId())
                        || (position.slot() >= 0 && !slots.add(position.slot()))) {
                    throw new IOException("Pending sell file contains duplicate or invalid positions.");
                }
                // Gson can populate fields without invoking constructors; rebuild
                // each record so all invariants are checked on disk recovery.
                validated.add(new PendingSellPosition(position.slot(), position.itemId(),
                        position.itemName(), position.remainingQuantity(),
                        position.originalBoughtQuantity(), position.totalBuyCostGp(),
                        position.actualBuyCostPerItem(), position.currentSellPrice(),
                        position.sellPlacedAtMillis(), position.cumulativeSoldQuantity(),
                        position.cumulativeNetProceedsGp()));
            }
            return validated;
        } catch (JsonParseException | IllegalArgumentException malformed) {
            throw new IOException("Pending sell state is malformed; refusing to guess ownership.", malformed);
        }
    }

    public synchronized void save(List<PendingSellPosition> positions) throws IOException {
        if (positions == null) throw new IllegalArgumentException("positions are required");
        Set<Integer> slots = new HashSet<>();
        Set<Integer> items = new HashSet<>();
        for (PendingSellPosition position : positions) {
            if (position == null || !items.add(position.itemId())
                    || (position.slot() >= 0 && !slots.add(position.slot()))) {
                throw new IOException("Refusing to persist duplicate or invalid pending sell positions.");
            }
        }
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = file.resolveSibling(file.getFileName().toString() + ".tmp");
        Files.writeString(temporary, gson.toJson(positions, POSITION_LIST), StandardCharsets.UTF_8);
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
