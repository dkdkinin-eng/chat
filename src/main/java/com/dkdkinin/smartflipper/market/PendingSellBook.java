package com.dkdkinin.smartflipper.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Thread-safe collection of independently resting sell positions. */
public final class PendingSellBook {
    private final Map<Integer, PendingSellPosition> bySlot = new TreeMap<>();

    public synchronized boolean add(PendingSellPosition position) {
        if (position == null || bySlot.containsKey(position.slot())
                || containsItem(position.itemId())) return false;
        bySlot.put(position.slot(), position);
        return true;
    }

    public synchronized boolean replace(int oldSlot, PendingSellPosition replacement) {
        PendingSellPosition current = bySlot.get(oldSlot);
        if (current == null || replacement == null
                || current.itemId() != replacement.itemId()) return false;
        PendingSellPosition collision = bySlot.get(replacement.slot());
        if (collision != null && replacement.slot() != oldSlot) return false;
        bySlot.remove(oldSlot);
        bySlot.put(replacement.slot(), replacement);
        return true;
    }

    public synchronized PendingSellPosition get(int slot) {
        return bySlot.get(slot);
    }

    public synchronized PendingSellPosition remove(int slot) {
        return bySlot.remove(slot);
    }

    public synchronized boolean containsItem(int itemId) {
        return bySlot.values().stream().anyMatch(position -> position.itemId() == itemId);
    }

    public synchronized int size() {
        return bySlot.size();
    }

    public synchronized List<PendingSellPosition> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(bySlot.values()));
    }

    public synchronized void replaceAll(List<PendingSellPosition> positions) {
        if (positions == null) throw new IllegalArgumentException("positions are required");
        Map<Integer, PendingSellPosition> validated = new TreeMap<>();
        java.util.HashSet<Integer> itemIds = new java.util.HashSet<>();
        for (PendingSellPosition position : positions) {
            if (position == null || validated.put(position.slot(), position) != null
                    || !itemIds.add(position.itemId())) {
                throw new IllegalArgumentException("duplicate or invalid pending sell position");
            }
        }
        bySlot.clear();
        bySlot.putAll(validated);
    }
}
