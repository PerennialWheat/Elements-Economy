package com.tac5studios.elementseconomy.shop;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Spread a snapshot of IDs over an interval. Resolve live shops only when due. */
final class ShopCycle {
    private final List<String> ids = new ArrayList<>();
    private int tick;
    private int period;

    void clear() {
        ids.clear();
        tick = 0;
    }

    boolean starting() { return tick == 0; }

    List<String> next(Collection<String> source, int interval) {
        if (starting()) {
            ids.clear();
            ids.addAll(source);
            period = Math.max(1, interval);
        }
        int from = (int) ((long) ids.size() * tick / period);
        int to = (int) ((long) ids.size() * ++tick / period);
        if (tick == period) tick = 0;
        return ids.subList(from, to);
    }
}
