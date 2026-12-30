package com.tac5studios.elementseconomy.shop;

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

    // One cursor per chunk or vault. Rotate live members instead of retaining an iterator
    // across ticks, where a shop can be removed or relinked. Repeated hints extend the
    // remaining pass without moving the next member back to the beginning.
    static final class Group {
        private final LinkedHashSet<String> members = new LinkedHashSet<>();
        private int remaining;
        private String excluded;

        void add(String id) { members.add(id); }
        void remove(String id) {
            members.remove(id);
            remaining = Math.min(remaining, members.size());
        }
        int size() { return members.size(); }
    }

    private final LinkedHashSet<Group> groups = new LinkedHashSet<>();

    void request(Group group, String excluded) {
        if (group == null || group.size() == 0) return;
        if (groups.add(group)) group.excluded = excluded;
        else if (!java.util.Objects.equals(group.excluded, excluded)) group.excluded = null;
        group.remaining = group.size();
    }

    void collect(long deadline) {
        int budget = 128;
        while (budget > 0 && !groups.isEmpty()) {
            Group group = groups.removeFirst();
            int count = Math.min(Math.min(budget, MAX_PER_TICK), group.remaining);
            for (int i = 0; i < count; i++) {
                String id = group.members.getFirst();
                group.members.addLast(id);
                if (!id.equals(group.excluded)) pending.add(id);
            }
            group.remaining -= count;
            if (group.remaining > 0) groups.add(group);
            budget -= Math.max(1, count);
            if (clock.getAsLong() - deadline >= 0) break;
        }
    }

    void enqueue(String id) { pending.add(id); }
    void cancel(String id) { pending.remove(id); }
    void clear() { pending.clear(); groups.clear(); }
    boolean isEmpty() { return pending.isEmpty() && groups.isEmpty(); }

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
