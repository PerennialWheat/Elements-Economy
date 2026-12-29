package com.tac5studios.elementseconomy.shop;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ChunkNotificationsTest {
    @Test void coalescesReloadsAndYieldsToLiveEditsAndRemovals() {
        var queue = new ChunkNotifications(() -> 0);
        var shops = IntStream.range(0, 400).mapToObj(Integer::toString).toList();
        queue.enqueue(shops);
        queue.enqueue(shops);
        var seen = new ArrayList<String>();
        queue.drain(seen::add);
        assertEquals(32, seen.size());
        queue.cancel("32");
        queue.cancel("33");
        for (int i = 0; i < 12; i++) queue.drain(seen::add);
        assertTrue(queue.isEmpty());
        var expected = new ArrayList<>(shops);
        expected.subList(32, 34).clear();
        assertEquals(expected, seen);
    }

    @Test void continuousAutomationCannotJumpAheadOfOlderChanges() {
        var queue = new ChunkNotifications(() -> 0);
        var shops = IntStream.range(0, 1024).mapToObj(Integer::toString).toList();
        var seen = new ArrayList<String>();
        for (int tick = 0; tick < 32; tick++) {
            queue.enqueue(shops);
            queue.drain(seen::add);
        }
        assertEquals(shops, seen);
    }

    @Test void periodicWorkUsesOneStableSnapshotAndObservesRemovalsNextCycle() {
        var cycle = new ShopCycle();
        var shops = new ArrayList<>(IntStream.range(0, 1024).mapToObj(Integer::toString).toList());
        var expected = List.copyOf(shops);
        var seen = new ArrayList<String>();
        for (int tick = 0; tick < 20; tick++) {
            var due = cycle.next(shops, tick == 0 ? 20 : 1);
            assertTrue(due.size() <= 52);
            seen.addAll(due);
            if (tick == 1) shops.clear();
        }
        assertEquals(expected, seen);
        assertTrue(cycle.next(shops, 1).isEmpty());
    }

    @Test void slowListenerYieldsAndReloadDropsOldIds() {
        var clock = new AtomicLong();
        var queue = new ChunkNotifications(clock::get);
        queue.enqueue(List.of("one", "two", "three"));
        var seen = new ArrayList<String>();
        queue.drain(id -> {
            seen.add(id);
            clock.addAndGet(600_000);
        });
        assertEquals(List.of("one", "two"), seen);
        queue.clear();
        queue.drain(id -> fail(id));
    }
}
