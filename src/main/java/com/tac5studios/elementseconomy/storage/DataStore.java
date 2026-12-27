package com.tac5studios.elementseconomy.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.tac5studios.elementseconomy.ElementsEconomy;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The shared data store. Everything is kept in memory and saved to the backend
 * in batches: changes are marked, then written on a timer and at shutdown.
 * Saving runs on its own thread so the server never waits on disk or database.
 */
public class DataStore {

    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final StorageBackend backend;
    private volatile Set<String> listed = Set.of();

    /** A missing file is ambiguous. A successful SQL query may legitimately return zero rows. */
    public boolean snapshotComplete(String collection) {
        Col c = col(collection);
        return !c.failed && c.loaded && (backend instanceof SqlBackend || listed.contains(collection));
    }
    private final Map<String, Col> cols = new ConcurrentHashMap<>();
    private final ExecutorService saver = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Economy-Saver");
        t.setDaemon(true);
        return t;
    });

    /** One collection in memory, plus what changed since the last save. */
    private static final class Col {
        final Map<String, JsonElement> data = new LinkedHashMap<>();
        final Set<String> changed = new HashSet<>();
        final Set<String> removed = new HashSet<>();
        /** Loading failed: never save this collection this run, so the stored data isn't overwritten. */
        volatile boolean failed;
        volatile boolean loaded;
    }

    public DataStore(StorageBackend backend) {
        this.backend = backend;
    }

    public StorageBackend backend() {
        return backend;
    }

    // ---------- reading ----------

    public <T> T get(String collection, String key, Class<T> type) {
        JsonElement e = raw(collection, key);
        return e == null ? null : GSON.fromJson(e, type);
    }

    public <T> T get(String collection, String key, Type type) {
        JsonElement e = raw(collection, key);
        return e == null ? null : GSON.fromJson(e, type);
    }

    public JsonElement raw(String collection, String key) {
        Col c = col(collection);
        synchronized (c) {
            JsonElement e = c.data.get(key);
            return e == null ? null : e.deepCopy();
        }
    }

    public boolean has(String collection, String key) {
        Col c = col(collection);
        synchronized (c) {
            return c.data.containsKey(key);
        }
    }

    public List<String> keys(String collection) {
        Col c = col(collection);
        synchronized (c) {
            return new ArrayList<>(c.data.keySet());
        }
    }

    // ---------- writing ----------

    public void put(String collection, String key, Object value) {
        JsonElement e = value instanceof JsonElement je ? je.deepCopy() : GSON.toJsonTree(value);
        Col c = col(collection);
        synchronized (c) {
            c.data.put(key, e);
            c.changed.add(key);
            c.removed.remove(key);
        }
    }

    /** Prepend without copying the full history twice. Existing entries stay private to this store. */
    public void prependHistory(String key, JsonElement entry, int limit) {
        if (limit <= 0) return;
        Col c = col(Collections.HISTORY);
        synchronized (c) {
            JsonElement stored = c.data.get(key);
            JsonArray previous = stored == null || stored.isJsonNull() ? null : stored.getAsJsonArray();
            int keep = previous == null ? 0 : Math.min(limit - 1, previous.size());
            JsonArray next = new JsonArray(keep + 1);
            next.add(entry.deepCopy());
            for (int i = 0; i < keep; i++) next.add(previous.get(i));
            c.data.put(key, next);
            c.changed.add(key);
            c.removed.remove(key);
        }
    }

    public void remove(String collection, String key) {
        Col c = col(collection);
        synchronized (c) {
            if (c.data.remove(key) != null) {
                c.removed.add(key);
                c.changed.remove(key);
            }
        }
    }

    /** A copy of every collection as it is in memory right now (includes unsaved changes). */
    public Map<String, Map<String, JsonElement>> snapshot() {
        Map<String, Map<String, JsonElement>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Col> e : cols.entrySet()) {
            Col c = e.getValue();
            Map<String, JsonElement> copy = new LinkedHashMap<>();
            synchronized (c) {
                c.data.forEach((k, v) -> copy.put(k, v.deepCopy()));
            }
            out.put(e.getKey(), copy);
        }
        return out;
    }

    // ---------- saving ----------

    /** Save every collection with changes. wait = true blocks until done (used at shutdown). */
    public boolean auctionDataAvailable() {
        return !auctionSaveFailed && !col(Collections.LISTINGS).failed && !col(Collections.COLLECT).failed;
    }

    private volatile boolean auctionSaveFailed;

    /** FIFO fence after both auction collections. Never acknowledge a failed snapshot. */
    public java.util.concurrent.CompletableFuture<Void> auctionCheckpoint(Runnable record) {
        flush(false, true);
        return java.util.concurrent.CompletableFuture.runAsync(() -> {
            if (auctionSaveFailed) throw new IllegalStateException("Auction data unavailable");
            record.run();
        }, saver);
    }

    public void flush(boolean wait) {
        flush(wait, false);
    }

    private void flush(boolean wait, boolean auctionOnly) {
        List<Future<?>> jobs = new ArrayList<>();
        for (Map.Entry<String, Col> entry : cols.entrySet()) {
            String name = entry.getKey();
            boolean auction = Collections.LISTINGS.equals(name) || Collections.COLLECT.equals(name);
            if (auctionOnly && !auction) continue;
            Col c = entry.getValue();
            if (auction && c.failed) auctionSaveFailed = true;
            Map<String, JsonElement> all;
            Set<String> changed;
            Set<String> removed;
            synchronized (c) {
                if (c.failed || (c.changed.isEmpty() && c.removed.isEmpty())) continue;
                all = new LinkedHashMap<>();
                c.data.forEach((k, v) -> all.put(k, v.deepCopy()));
                changed = new HashSet<>(c.changed);
                removed = new HashSet<>(c.removed);
                c.changed.clear();
                c.removed.clear();
            }
            jobs.add(saver.submit(() -> {
                try {
                    backend.save(name, all, changed, removed);
                } catch (Exception ex) {
                    if (auction) auctionSaveFailed = true;
                    ElementsEconomy.LOGGER.error("[Economy] Could not save '{}'. Will try again next save.", name, ex);
                    synchronized (c) { // put the changes back so they are retried
                        for (String k : changed) if (c.data.containsKey(k)) c.changed.add(k);
                        for (String k : removed) if (!c.data.containsKey(k)) c.removed.add(k);
                    }
                }
            }));
        }
        if (wait) {
            for (Future<?> f : jobs) {
                try {
                    f.get(30, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    ElementsEconomy.LOGGER.error("[Economy] A save did not finish in time.", ex);
                }
            }
        }
    }

    /** Save everything and close. Call once at shutdown. */
    public void close() {
        flush(true);
        saver.shutdown();
        try {
            if (!saver.awaitTermination(30, TimeUnit.SECONDS))
                ElementsEconomy.LOGGER.warn("[Economy] Saving took more than 30 seconds; closing anyway.");
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        backend.close();
    }

    // ---------- loading ----------

    /**
     * Reads every collection from the backend again, so edits made to the stored data while the server runs are
     * picked up. In-game changes that are not saved yet win over the stored copy. Returns how many entries changed.
     */
    public int reload() {
        boolean savesComplete = true;
        try {
            saver.submit(() -> { }).get(30, TimeUnit.SECONDS); // let saves already queued finish first
        } catch (Exception ex) {
            savesComplete = false;
            ElementsEconomy.LOGGER.warn("[Economy] A save was still running when the data was read again.", ex);
        }
        Set<String> names = new HashSet<>(cols.keySet());
        listed = Set.of();
        try {
            listed = Set.copyOf(backend.collections());
            names.addAll(listed);
        } catch (Exception ex) {
            ElementsEconomy.LOGGER.error("[Economy] Could not list the stored data. Only the loaded collections are read again.", ex);
        }
        int diff = 0;
        for (String name : names) {
            Map<String, JsonElement> next;
            try {
                col(name).loaded = false;
                // An absent shop file or an unfinished save cannot establish an empty registry.
                if (Collections.requiresCompleteLoad(name) && (!savesComplete
                        || (!(backend instanceof SqlBackend) && !listed.contains(name)))) continue;
                next = new LinkedHashMap<>(backend.load(name));
            } catch (Exception ex) {
                ElementsEconomy.LOGGER.error("[Economy] Could not read '{}' again. The data in memory is kept.", name, ex);
                continue;
            }
            Col c = col(name);
            synchronized (c) {
                for (String k : c.changed) {
                    JsonElement v = c.data.get(k);
                    if (v != null) next.put(k, v);
                }
                for (String k : c.removed) next.remove(k);
                for (Map.Entry<String, JsonElement> e : next.entrySet()) {
                    if (!e.getValue().equals(c.data.get(e.getKey()))) diff++;
                }
                for (String k : c.data.keySet()) {
                    if (!next.containsKey(k)) diff++;
                }
                c.data.clear();
                c.data.putAll(next);
                c.failed = false;
                c.loaded = true;
            }
        }
        return diff;
    }

    /** Load every collection the backend already has. */
    public int loadAll() throws Exception {
        Set<String> names = backend.collections();
        listed = Set.copyOf(names);
        for (String n : names) col(n);
        return names.size();
    }

    private Col col(String collection) {
        return cols.computeIfAbsent(collection, name -> {
            Col c = new Col();
            try {
                c.data.putAll(backend.load(name));
                c.loaded = true;
            } catch (Exception ex) {
                c.failed = true;
                ElementsEconomy.LOGGER.error("[Economy] Could not load '{}'. It will not be saved until the next restart, so the stored data is kept. Fix the file and restart.", name, ex);
            }
            return c;
        });
    }
}
