package com.tac5studios.elementseconomy.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

class AuctionCheckpointTest {
    @Test
    void receiptWaitsForBothCollections(@TempDir Path dir) {
        var store = new DataStore(new JsonBackend(dir));
        try {
            store.put(Collections.LISTINGS, "id", "sold");
            store.put(Collections.COLLECT, "player", "100");
            store.auctionCheckpoint(() -> {
                assertTrue(Files.exists(dir.resolve("listings.json")));
                assertTrue(Files.exists(dir.resolve("collect.json")));
            }).join();
        } finally {
            store.close();
        }
    }

    @Test
    void unreadableCollectionCannotAcknowledgeDelivery(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("collect.json"), "{");
        var store = new DataStore(new JsonBackend(dir));
        try {
            store.loadAll();
            assertFalse(store.auctionDataAvailable());
            var fence = store.auctionCheckpoint(() -> fail("must not acknowledge"));
            var failure = assertThrows(CompletionException.class, fence::join);
            assertInstanceOf(IllegalStateException.class, failure.getCause());
        } finally {
            store.close();
        }
        assertEquals("{", Files.readString(dir.resolve("collect.json")));
    }
}
