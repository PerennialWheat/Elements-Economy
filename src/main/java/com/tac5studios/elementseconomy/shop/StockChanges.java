package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.shop.ChunkNotifications.Group;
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

    private static final Map<Chunk, Group> chunks = new HashMap<>();
    private static final Map<Location, Group> vaults = new HashMap<>();
    private static final Map<String, Location> linked = new HashMap<>();
    private static final ShopCycle<Location> availability = new ShopCycle<>();
    private static final Map<Location, Boolean> resident = new HashMap<>();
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
            chunks.computeIfAbsent(new Location(shop.dimension, pos).chunk(), k -> new Group()).add(shop.id);
        }
    }

    static void link(Shop shop) {
        Location next = shop.vault == null ? null : new Location(shop.dimension, shop.vault);
        if (Objects.equals(linked.get(shop.id), next)) return;
        remove(shop);
        indexPositions(shop);
        if (next != null) {
            linked.put(shop.id, next);
            if (!vaults.containsKey(next)) availability.added(next);
            StockVaults.linkedShop(shop.id);
            vaults.computeIfAbsent(next, k -> new Group()).add(shop.id);
            chunks.computeIfAbsent(next.chunk(), k -> new Group()).add(shop.id);
        }
    }

    private static <K> void forget(Map<K, Group> map, K key, String id) {
        Group ids = map.get(key);
        if (ids == null) return;
        ids.remove(id);
        if (ids.size() == 0) map.remove(key);
    }

    static void remove(Shop shop) {
        notifications.cancel(shop.id);
        for (BlockPos pos : shop.positions) forget(chunks, new Location(shop.dimension, pos).chunk(), shop.id);
        Location old = linked.remove(shop.id);
        if (old != null) {
            forget(chunks, old.chunk(), shop.id);
            forget(vaults, old, shop.id);
            if (!vaults.containsKey(old)) resident.remove(old);
        }
    }

    static Set<String> linkedIds() {
        return linked.keySet();
    }

    static void vaultChanged(Shop source) {
        Location location = linked.get(source.id);
        if (location != null && vaults.get(location).size() > 1) {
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
        if (vaults.isEmpty()) return;
        for (Location vault : availability.next(vaults.keySet(), 40)) {
            if (!vaults.containsKey(vault)) continue;
            ServerLevel level = event.getServer().getLevel(vault.dimension());
            boolean present = level != null && level.isLoaded(vault.pos());
            Boolean previous = resident.put(vault, present);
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

    private static void collect(Location location) {
        Shop shop = Shops.at(location.dimension(), location.pos());
        if (shop != null) notifications.enqueue(shop.id);
        notifications.request(vaults.get(location), null);
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        clicks.clear();
        checkLinks(event);
        boolean idle = loaded.isEmpty() && changes.isEmpty() && sharedChanges.isEmpty();
        if (idle && notifications.isEmpty() && verify.isEmpty()) return;
        long now = event.getServer().overworld().getGameTime();
        if (idle && notifications.isEmpty() && verify.firstEntry().getValue() > now) return;
        // Give each source at least one turn even if a large fan-out exhausts
        // the shared soft budget. Large groups resume on later ticks.
        long deadline = System.nanoTime() + 500_000L;
        changes.drain(128, deadline, System::nanoTime, location -> {
            collect(location);
            verify.putLast(location, now + 40);
        });
        loaded.drain(32, deadline, System::nanoTime,
                chunk -> notifications.request(chunks.get(chunk), null));
        for (int i = 0; i < 32 && !sharedChanges.isEmpty(); i++) {
            var entry = sharedChanges.pollFirstEntry();
            notifications.request(vaults.get(entry.getKey()), entry.getValue());
            if (System.nanoTime() - deadline >= 0) break;
        }
        for (int i = 0; i < 128 && !verify.isEmpty() && verify.firstEntry().getValue() <= now; i++) {
            collect(verify.pollFirstEntry().getKey());
            if (System.nanoTime() - deadline >= 0) break;
        }
        // Keep a hot ID in its original queue position. Synchronous trade events
        // are emitted by the trade itself and never wait on this queue.
        notifications.collect(deadline);
        notifications.drain(StockChanges::notifyStock);
    }

    private static void notifyStock(String id) {
        Shop shop = Shops.get(id);
        if (shop != null) ShopEvents.updated(shop, ShopUpdatedEvent.Change.STOCK_CHANGED, null, null);
    }
}
