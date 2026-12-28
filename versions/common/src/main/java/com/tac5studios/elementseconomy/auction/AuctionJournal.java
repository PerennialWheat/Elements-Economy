package com.tac5studios.elementseconomy.auction;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.storage.DataStore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;

/** One pending operation across both journals. Only the storage worker writes these files. */
record AuctionJournal(Path directory) {
    Path pending() {
        return directory.resolve("pending.json");
    }

    void begin(JsonObject row) {
        try {
            Files.createDirectories(directory);
            Files.writeString(pending(), row.toString(), StandardOpenOption.CREATE_NEW, StandardOpenOption.SYNC);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    void commit(JsonObject row, String receipts) {
        try {
            Files.writeString(directory.resolve(receipts), row + "\n", StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND, StandardOpenOption.SYNC);
            Files.delete(pending());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    CompletableFuture<Integer> inventory(DataStore store, Executor server, JsonObject row,
                                         IntSupplier move, Runnable savePlayer) {
        return store.auctionCheckpoint(() -> begin(row)).thenComposeAsync(ignored -> {
            int moved = move.getAsInt();
            if (moved > 0) savePlayer.run();
            // The full before-image is only needed while recovery is pending.
            row.remove("boxBefore");
            row.addProperty("movedStacks", moved);
            return store.auctionCheckpoint(() -> commit(row, "inventory.jsonl")).thenApply(done -> moved);
        }, server);
    }
}
