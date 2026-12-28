package com.tac5studios.elementseconomy.auction;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryQueueTest {
    private final ExpiryQueue queue = new ExpiryQueue();
    private final Map<String, Listing> listings = new LinkedHashMap<>();

    private Listing add(int id) {
        var l = new Listing(Integer.toString(id), UUID.randomUUID(), "seller", id % 2 == 0);
        l.ends = 100;
        listings.put(l.id, l);
        return l;
    }

    @Test
    void deadlineIsExclusiveForBothKindsEvenBeforeSweep() {
        for (Listing l : new Listing[]{add(1), add(2)}) {
            assertTrue(l.openAt(99));
            assertFalse(l.openAt(100));
            assertFalse(l.openAt(101));
            assertTrue(l.active());
            l.status = Listing.Status.SOLD;
            assertFalse(l.openAt(99));
        }
    }

    @Test
    void oneJournalAtATimeResumesNextFreeTickAndSkipsStaleEntries() {
        for (int i = 0; i < 100; i++) add(i);
        for (int i = 1; i < 20; i++) assertFalse(queue.advanceTick());
        assertTrue(queue.advanceTick());
        boolean[] locked = {false};
        queue.drain(listings, 100, () -> locked[0], l -> {
            assertEquals("0", l.id);
            locked[0] = true;
        });
        assertTrue(queue.advanceTick());
        queue.drain(listings, 100, () -> true, l -> fail());
        listings.get("1").status = Listing.Status.CANCELLED;
        add(2);
        listings.get("3").ends++;
        for (int i = 4; i < 100; i++) {
            assertTrue(queue.advanceTick());
            locked[0] = false;
            String expected = Integer.toString(i);
            queue.drain(listings, 100, () -> locked[0], l -> {
                assertEquals(expected, l.id);
                locked[0] = true;
            });
            assertTrue(locked[0]);
        }
    }

    @Test
    void boundedUnsoldWorkAndDeferredCleanupSurviveBacklog() {
        for (int i = 0; i < 80; i++) add(i);
        for (int i = 0; i < 1201; i++) queue.advanceTick();
        queue.drain(listings, 100, () -> false, l -> l.status = Listing.Status.EXPIRED);
        assertEquals(48, listings.values().stream().filter(Listing::active).count());
        assertTrue(queue.takeCleanup());
        assertFalse(queue.takeCleanup());
        assertTrue(queue.advanceTick());
        queue.reset();
        assertFalse(queue.advanceTick());
    }
}
