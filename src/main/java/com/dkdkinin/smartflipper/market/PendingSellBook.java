package com.dkdkinin.smartflipper.market;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Thread-safe collection of independently resting or inventory-held sell positions. */
public final class PendingSellBook {
    private final Map<Integer, PendingSellPosition> byItemId = new TreeMap<>();

    public synchronized boolean add(PendingSellPosition position) {
        if (position == null || byItemId.containsKey(position.itemId())
                || occupiesSlot(position.slot(), -1)) return false;
        byItemId.put(position.itemId(), position);
        return true;
    }

    public synchronized boolean replace(int itemId, PendingSellPosition replacement) {
        PendingSellPosition current = byItemId.get(itemId);
        if (current == null || replacement == null || current.itemId() != replacement.itemId()
                || occupiesSlot(replacement.slot(), itemId)) return false;
        byItemId.put(itemId, replacement);
        return true;
    }

    public synchronized PendingSellPosition getByItemId(int itemId) {
        return byItemId.get(itemId);
    }

    public synchronized PendingSellPosition removeByItemId(int itemId) {
        return byItemId.remove(itemId);
    }

    public synchronized boolean containsItem(int itemId) {
        return byItemId.containsKey(itemId);
    }

    public synchronized int size() {
        return byItemId.size();
    }

    public synchronized List<PendingSellPosition> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(byItemId.values()));
    }

    public synchronized void replaceAll(List<PendingSellPosition> positions) {
        if (positions == null) throw new IllegalArgumentException("positions are required");
        Map<Integer, PendingSellPosition> validated = new TreeMap<>();
        HashSet<Integer> slots = new HashSet<>();
        for (PendingSellPosition position : positions) {
            if (position == null || validated.put(position.itemId(), position) != null
                    || (position.slot() >= 0 && !slots.add(position.slot()))) {
                throw new IllegalArgumentException("duplicate or invalid pending sell position");
            }
        }
        byItemId.clear();
        byItemId.putAll(validated);
    }

    private boolean occupiesSlot(int slot, int exceptItemId) {
        if (slot < 0) return false;
        return byItemId.values().stream()
                .anyMatch(position -> position.itemId() != exceptItemId && position.slot() == slot);
    }
}
