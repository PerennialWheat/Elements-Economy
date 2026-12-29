package com.tac5studios.elementseconomy.shop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Spread a snapshot of IDs over an interval. Resolve live shops only when due. */
final class ShopCycle {
    private final List<String> ids = new ArrayList<>();
    private final java.util.Set<String> additions = new java.util.LinkedHashSet<>();
    private int cursor;
    private int tick;
    private int period;

    void clear() {
        ids.clear();
        additions.clear();
        tick = 0;
    }

    void added(String id) {
        if (!starting()) additions.add(id);
    }

    boolean starting() { return tick == 0; }

    List<String> next(Collection<String> source, int interval) {
        if (starting()) {
            ids.clear();
            ids.addAll(source);
            cursor = 0;
            period = Math.max(1, interval);
        }
        // Newly indexed IDs join the remaining work instead of waiting another period.
        // Reindexing an existing ID can cause an extra refresh, never a missed one.
        if (!additions.isEmpty()) {
            ids.addAll(additions);
            additions.clear();
        }
        int from = cursor;
        cursor += Math.ceilDiv(ids.size() - cursor, period - tick);
        if (++tick == period) tick = 0;
        return ids.subList(from, cursor);
    }
}
