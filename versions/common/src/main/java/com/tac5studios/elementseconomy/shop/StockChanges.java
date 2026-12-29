package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.*;

/** Defer inventory reads until the edit is complete. Never retain a level or a menu. */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class StockChanges {
    private StockChanges() {}

    private record Chunk(ResourceKey<Level> dimension, int x, int z) {}
    private record Location(ResourceKey<Level> dimension, BlockPos pos) {
        Chunk chunk() { return new Chunk(dimension, pos.getX() >> 4, pos.getZ() >> 4); }
    }

    private static final Map<Chunk, Set<String>> chunks = new HashMap<>();
    private static final Map<Location, Set<String>> vaults = new HashMap<>();
    private static final Map<String, Location> linked = new HashMap<>();
    private static final ShopCycle availability = new ShopCycle();
    private static final Map<String, Boolean> resident = new HashMap<>();
    private static final Map<UUID, Location> clicks = new HashMap<>();
    private static final Map<UUID, Location> open = new HashMap<>();
    // Raw vault access bypasses the capability guard. Expand each changed vault once per tick.
    private static final LinkedHashMap<Location, String> sharedChanges = new LinkedHashMap<>();
    // A network may drain an input buffer after the guarded insertion.
    // Verify once after the last edit, without polling idle inventories.
    private static final LinkedHashMap<Location, Long> verify = new LinkedHashMap<>();
    private static final StockInbox<Location> changes = new StockInbox<>();
    private static final StockInbox<Chunk> loaded = new StockInbox<>();

    private static final ChunkNotifications notifications = new ChunkNotifications(System::nanoTime);

    static void clear() {
        notifications.clear();
        chunks.clear();
        vaults.clear();
        linked.clear();
        availability.clear();
        resident.clear();
        StockVaults.resetRestocks();
        clicks.clear();
        open.clear();
        sharedChanges.clear();
        verify.clear();
        changes.clear();
        loaded.clear();
    }

    static void index(Shop shop) {
        indexPositions(shop);
        link(shop);
    }

    private static void indexPositions(Shop shop) {
        for (BlockPos pos : shop.positions) {
            chunks.computeIfAbsent(new Location(shop.dimension, pos).chunk(), k -> new HashSet<>()).add(shop.id);
        }
    }

    static void link(Shop shop) {
        Location next = shop.vault == null ? null : new Location(shop.dimension, shop.vault);
        if (Objects.equals(linked.get(shop.id), next)) return;
        remove(shop);
        indexPositions(shop);
        if (next != null) {
            linked.put(shop.id, next);
            availability.added(shop.id);
            StockVaults.linkedShop(shop.id);
            vaults.computeIfAbsent(next, k -> new HashSet<>()).add(shop.id);
            chunks.computeIfAbsent(next.chunk(), k -> new HashSet<>()).add(shop.id);
        }
    }

    private static <K> void forget(Map<K, Set<String>> map, K key, String id) {
        Set<String> ids = map.get(key);
        if (ids != null && ids.remove(id) && ids.isEmpty()) map.remove(key);
    }

    static void remove(Shop shop) {
        notifications.cancel(shop.id);
        for (BlockPos pos : shop.positions) forget(chunks, new Location(shop.dimension, pos).chunk(), shop.id);
        resident.remove(shop.id);
        Location old = linked.remove(shop.id);
        if (old != null) {
            forget(chunks, old.chunk(), shop.id);
            forget(vaults, old, shop.id);
        }
    }

    static Set<String> linkedIds() {
        return linked.keySet();
    }

    static void vaultChanged(Shop source) {
        Location location = linked.get(source.id);
        if (location != null && vaults.getOrDefault(location, Set.of()).size() > 1) {
            sharedChanges.put(location, source.id);
        }
    }

    public static Runnable insertion(Level level, BlockPos pos) {
        Location location = new Location(level.dimension(), pos.immutable());
        return () -> changes.add(location);
    }

    @SubscribeEvent
    public static void onLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            var pos = event.getChunk().getPos();
            loaded.add(new Chunk(level.dimension(), pos.getMinBlockX() >> 4, pos.getMinBlockZ() >> 4));
        }
    }

    // Only a hint. Resolve the direct vanilla target without loading a chunk.
    // The post-tick read also handles a cancelled or unsuccessful command safely.
    @SubscribeEvent
    public static void command(net.neoforged.neoforge.event.CommandEvent event) {
        var context = event.getParseResults().getContext();
        var nodes = context.getNodes();
        if (nodes.size() < 4 || !"item".equals(nodes.get(0).getNode().getName())
                || !"block".equals(nodes.get(2).getNode().getName())) return;
        var target = context.getArguments().get("pos");
        if (target == null || !(target.getResult() instanceof net.minecraft.commands.arguments.coordinates.Coordinates coords)) return;
        var source = context.getSource();
        var level = source.getLevel();
        BlockPos pos = coords.getBlockPos(source);
        if (!level.isLoaded(pos)) return;
        Location location = new Location(level.dimension(), Shops.isShop(level, pos)
                ? pos : ShopCapabilities.controller(level.getBlockEntity(pos), pos));
        if (Shops.isShop(level, pos) || vaults.containsKey(location)) changes.add(location);
    }

    // A chunk can cross the accessible border without a full load/unload event.
    // Check only residency, never slots. Shared vault changes coalesce by location.
    private static void checkLinks(ServerTickEvent.Post event) {
        if (linked.isEmpty()) return;
        for (String id : availability.next(linked.keySet(), 40)) {
            Location vault = linked.get(id);
            if (vault == null) continue;
            ServerLevel level = event.getServer().getLevel(vault.dimension());
            boolean present = level != null && level.isLoaded(vault.pos());
            Boolean previous = resident.put(id, present);
            if (previous == null || previous != present) changes.add(vault);
        }
    }

    @SubscribeEvent
    public static void click(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        BlockPos pos = event.getPos();
        Location location = new Location(level.dimension(), Shops.isShop(level, pos)
                ? pos : ShopCapabilities.controller(level.getBlockEntity(pos), pos));
        if (Shops.isShop(level, pos) || vaults.containsKey(location)) clicks.put(event.getEntity().getUUID(), location);
    }

    @SubscribeEvent
    public static void opened(PlayerContainerEvent.Open event) {
        UUID id = event.getEntity().getUUID();
        Location location = clicks.remove(id);
        if (location != null) open.put(id, location);
    }

    @SubscribeEvent
    public static void closed(PlayerContainerEvent.Close event) {
        Location location = open.remove(event.getEntity().getUUID());
        if (location != null) changes.add(location);
    }

    private static void collect(Location location, Set<String> ids) {
        Shop shop = Shops.at(location.dimension(), location.pos());
        if (shop != null) ids.add(shop.id);
        ids.addAll(vaults.getOrDefault(location, Set.of()));
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        clicks.clear();
        checkLinks(event);
        boolean idle = loaded.isEmpty() && changes.isEmpty() && sharedChanges.isEmpty();
        if (idle && notifications.isEmpty() && verify.isEmpty()) return;
        long now = event.getServer().overworld().getGameTime();
        if (idle && notifications.isEmpty() && verify.firstEntry().getValue() > now) return;
        Set<String> ids = new HashSet<>();
        // Give each source at least one turn even if a large fan-out exhausts
        // the shared soft budget. A single chunk or vault expands as one unit.
        long deadline = System.nanoTime() + 500_000L;
        changes.drain(128, deadline, System::nanoTime, location -> {
            collect(location, ids);
            verify.putLast(location, now + 40);
        });
        loaded.drain(32, deadline, System::nanoTime,
                chunk -> notifications.enqueue(chunks.getOrDefault(chunk, Set.of())));
        for (int i = 0; i < 32 && !sharedChanges.isEmpty(); i++) {
            var entry = sharedChanges.pollFirstEntry();
            for (String id : vaults.getOrDefault(entry.getKey(), Set.of())) {
                if (!id.equals(entry.getValue())) ids.add(id);
            }
            if (System.nanoTime() - deadline >= 0) break;
        }
        for (int i = 0; i < 128 && !verify.isEmpty() && verify.firstEntry().getValue() <= now; i++) {
            collect(verify.pollFirstEntry().getKey(), ids);
            if (System.nanoTime() - deadline >= 0) break;
        }
        // Keep a hot ID in its original queue position. Synchronous trade events
        // are emitted by the trade itself and never wait on this queue.
        notifications.enqueue(ids);
        notifications.drain(StockChanges::notifyStock);
    }

    private static void notifyStock(String id) {
        Shop shop = Shops.get(id);
        if (shop != null) ShopEvents.updated(shop, ShopUpdatedEvent.Change.STOCK_CHANGED, null, null);
    }
}
