package com.tac5studios.elementseconomy.auction;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.storage.Collections;
import com.tac5studios.elementseconomy.storage.DataStore;
import com.tac5studios.elementseconomy.storage.JsonBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AuctionJournalTest {
    @TempDir Path dir;
    private AuctionJournal journal;
    private DataStore store;
    private final JsonObject row = new JsonObject();

    @BeforeEach
    void start() {
        journal = new AuctionJournal(dir);
        store = new DataStore(new JsonBackend(dir));
        row.addProperty("boxBefore", "original");
    }

    @AfterEach
    void stop() {
        store.close();
    }

    @Test
    void savesOnePlayerForMultipleStacksAndKeepsLedgerSeparate() throws Exception {
        var saved = new AtomicBoolean();
        journal.inventory(store, Runnable::run, row, () -> {
            assertTrue(Files.exists(journal.pending()));
            store.put(Collections.COLLECT, "owner", "remaining");
            return 2;
        }, () -> assertTrue(saved.compareAndSet(false, true))).join();
        assertTrue(saved.get());
        assertTrue(Files.readString(dir.resolve("collect.json")).contains("remaining"));
        assertFalse(Files.exists(journal.pending()));
        assertFalse(Files.exists(dir.resolve("receipts.jsonl")));
        String receipt = Files.readString(dir.resolve("inventory.jsonl"));
        assertTrue(receipt.contains("\"movedStacks\":2"));
        assertFalse(receipt.contains("boxBefore"));
    }

    @Test
    void failedPlayerSaveLeavesEvidenceAndBlocksReplay() throws Exception {
        assertThrows(CompletionException.class, () -> journal.inventory(store, Runnable::run, row,
                () -> 1, () -> { throw new IllegalStateException("save failed"); }).join());
        assertTrue(Files.readString(journal.pending()).contains("original"));
        assertFalse(Files.exists(dir.resolve("inventory.jsonl")));
        var retried = new AtomicBoolean();
        assertThrows(CompletionException.class, () -> journal.inventory(store, Runnable::run, row,
                () -> { retried.set(true); return 1; }, () -> {}).join());
        assertFalse(retried.get());
    }

    @Test
    void failedReceiptRetainsOriginalPendingSnapshot() throws Exception {
        Files.createDirectory(dir.resolve("inventory.jsonl"));
        assertThrows(CompletionException.class, () -> journal.inventory(store, Runnable::run, row,
                () -> 1, () -> {}).join());
        assertTrue(Files.readString(journal.pending()).contains("original"));
    }

    @Test
    void staleOrFullInventoryDoesNotTriggerSave() {
        assertEquals(0, journal.inventory(store, Runnable::run, row, () -> 0, () -> fail("unexpected save")).join());
        assertFalse(Files.exists(journal.pending()));
    }
}
