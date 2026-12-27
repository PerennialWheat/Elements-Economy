package com.tac5studios.elementseconomy.shop;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Server-thread queue. Construct offer snapshots only as listeners are notified. */
final class ChunkNotifications {
    private static final int MAX_PER_TICK = 32;
    private static final long BUDGET_NANOS = 1_000_000L;
    private final LinkedHashSet<String> pending = new LinkedHashSet<>();
    private final LongSupplier clock;

    ChunkNotifications(LongSupplier clock) {
        this.clock = clock;
    }

    void enqueue(Collection<String> ids) { pending.addAll(ids); }
    void cancel(String id) { pending.remove(id); }
    void clear() { pending.clear(); }
    boolean isEmpty() { return pending.isEmpty(); }

    void drain(Consumer<String> notify) {
        if (pending.isEmpty()) return;
        long start = clock.getAsLong();
        int limit = Math.min(MAX_PER_TICK, pending.size());
        for (int i = 0; i < limit && !pending.isEmpty(); i++) {
            notify.accept(pending.removeFirst());
            if (clock.getAsLong() - start >= BUDGET_NANOS) break;
        }
    }
}
