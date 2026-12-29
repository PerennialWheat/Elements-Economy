package com.tac5studios.elementseconomy.shop;

import java.util.LinkedHashSet;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Coalesce cross-thread hints without holding the lock during world or index access. */
final class StockInbox<T> {
    private final LinkedHashSet<T> pending = new LinkedHashSet<>();

    synchronized void add(T item) { pending.add(item); }
    synchronized boolean isEmpty() { return pending.isEmpty(); }
    synchronized void clear() { pending.clear(); }
    private synchronized T poll() { return pending.isEmpty() ? null : pending.removeFirst(); }

    void drain(int limit, long deadline, LongSupplier clock, Consumer<T> accept) {
        for (int i = 0; i < limit; i++) {
            T item = poll();
            if (item == null) return;
            accept.accept(item);
            if (clock.getAsLong() - deadline >= 0) return;
        }
    }
}
