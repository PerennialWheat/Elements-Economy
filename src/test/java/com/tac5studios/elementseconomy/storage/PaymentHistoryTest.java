package com.tac5studios.elementseconomy.storage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PaymentHistoryTest {
    @Test
    void prependTrimsAndKeepsInputReadsAndSaveSnapshotsIsolated() {
        Map<String, JsonElement> disk = new HashMap<>();
        var store = new DataStore(new StorageBackend() {
            public String name() { return "test"; }
            public void open() {}
            public Set<String> collections() { return Set.of(); }
            public Map<String, JsonElement> load(String collection) { return Map.of(); }
            public void save(String collection, Map<String, JsonElement> all, Set<String> changed, Set<String> removed) {
                changed.forEach(k -> disk.put(k, all.get(k)));
                removed.forEach(disk::remove);
            }
            public void close() {}
        });
        try {
            JsonObject entry = new JsonObject();
            for (int i = 1; i <= 3; i++) {
                entry.addProperty("amount", i);
                store.prependHistory("user", entry, 2);
            }
            store.flush(true);
            var saved = disk.get("user").getAsJsonArray();
            var copy = store.raw(Collections.HISTORY, "user").getAsJsonArray();
            copy.get(0).getAsJsonObject().addProperty("amount", 99);
            entry.addProperty("amount", 4);
            store.prependHistory("user", entry, 0);
            store.prependHistory("user", entry, 2);
            store.flush(true);
            assertEquals("[{\"amount\":3},{\"amount\":2}]", saved.toString());
            assertEquals("[{\"amount\":4},{\"amount\":3}]", disk.get("user").toString());
            store.remove(Collections.HISTORY, "user");
            store.prependHistory("user", entry, 1);
            store.flush(true);
            assertEquals(1, disk.get("user").getAsJsonArray().size());
        } finally {
            store.close();
        }
    }
}
