package com.tac5studios.elementseconomy.auction;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Server-thread only. The listing store remains authoritative across restarts. */
final class ExpiryQueue {
    private final ArrayDeque<Listing> pending = new ArrayDeque<>();
    private int ticks;

    void reset() {
        pending.clear();
        ticks = 0;
    }

    boolean advanceTick() {
        if (ticks < 1200) ticks++;
        return !pending.isEmpty() || ticks % 20 == 0;
    }

    boolean takeCleanup() {
        if (ticks < 1200) return false;
        ticks = 0;
        return true;
    }

    void drain(Map<String, Listing> listings, long now, BooleanSupplier blocked, Consumer<Listing> close) {
        if (pending.isEmpty()) {
            for (Listing listing : listings.values()) {
                if (listing.active() && now >= listing.ends) pending.addLast(listing);
            }
        }
        // A journalled close takes the shared payment lock. Resume on the first free tick,
        // without scanning all listings again. Bound synchronous (e.g. unsold) closes too.
        for (int i = 0; i < 32 && !pending.isEmpty() && !blocked.getAsBoolean(); i++) {
            Listing listing = pending.removeFirst();
            if (listings.get(listing.id) == listing && listing.active() && now >= listing.ends) {
                close.accept(listing);
            }
        }
    }
}
