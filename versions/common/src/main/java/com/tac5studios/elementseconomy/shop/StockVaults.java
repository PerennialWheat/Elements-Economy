package com.tac5studios.elementseconomy.shop;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.config.ShopConfig;
import com.tac5studios.elementseconomy.storage.Collections;
import com.tac5studios.elementseconomy.storage.Storage;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.StringTag;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stock vaults: bulk storage (Create item vaults) that holds a shop owner's overflow and refills
 * their linked shops. Saved in collection stock_links, key "dimension|position" of the vault
 * (the controller block for multiblocks), value { owner, binding }.
 */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class StockVaults {

    private static final String VAULT_ID = "elements_economy:vault_id";

    record Link(UUID owner, @Nullable String binding) {
        boolean accepts(@Nullable net.minecraft.nbt.Tag marker) {
            // Older registrations have no token until their owner explicitly links again.
            return binding == null || (!binding.isBlank() && StringTag.valueOf(binding).equals(marker));
        }
    }

    private static final Map<String, Link> LINKS = new ConcurrentHashMap<>();
    private static final ShopCycle<String> restocks = new ShopCycle<>();

    private StockVaults() {}

    static String key(ResourceKey<Level> dim, BlockPos pos) {
        return dim.location() + "|" + pos.asLong();
    }

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent e) {
        LINKS.clear();
        if (!Storage.running()) return;
        for (String k : Storage.get().keys(Collections.STOCK_LINKS)) {
            JsonObject o = Storage.get().get(Collections.STOCK_LINKS, k, JsonObject.class);
            if (o != null && o.has("owner")) {
                LINKS.put(k, new Link(UUID.fromString(o.get("owner").getAsString()),
                        o.has("binding") ? o.get("binding").getAsString() : null));
            }
        }
        // Same as shops: anything that cached a vault's plain handler before the links loaded asks again.
        for (String k : LINKS.keySet()) {
            int bar = k.lastIndexOf('|');
            ResourceLocation dim = bar > 0 ? ResourceLocation.tryParse(k.substring(0, bar)) : null;
            if (dim == null) continue;
            ServerLevel level = e.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dim));
            try {
                if (level != null) level.invalidateCapabilities(BlockPos.of(Long.parseLong(k.substring(bar + 1))));
            } catch (NumberFormatException ignored) {
                // bad key, skip
            }
        }
    }

    public static boolean isLinked(Level level, BlockPos controller) {
        return Features.on(Features.STOCK_VAULTS) && LINKS.containsKey(key(level.dimension(), controller));
    }

    @Nullable
    public static UUID owner(Level level, BlockPos controller) {
        Link link = LINKS.get(key(level.dimension(), controller));
        return link == null ? null : link.owner();
    }

    @Nullable
    static Link registration(Shop shop) {
        return shop.vault == null ? null : LINKS.get(key(shop.dimension, shop.vault));
    }

    // Consult the actual controller only on the server thread. Never load a chunk for a link.
    static boolean matches(Level level, BlockPos pos, Link link) {
        if (!level.isLoaded(pos) || !level.getBlockState(pos).is(ShopContainers.STOCK_VAULTS)) return false;
        var be = level.getBlockEntity(pos);
        return be != null && pos.equals(ShopCapabilities.controller(be, pos))
                && link.accepts(be.getPersistentData().get(VAULT_ID));
    }

    static boolean available(Level level, BlockPos pos) {
        Link link = LINKS.get(key(level.dimension(), pos));
        return link != null && matches(level, pos, link);
    }

    /** Legacy mismatched links stay inactive even if the old vault later loads. */
    public static boolean linked(Shop shop) {
        Link link = registration(shop);
        return link != null && shop.linkedTo(link.owner());
    }

    /** Register a vault for an owner. Reject foreign owners and replaced controllers. */
    public static boolean link(Level level, BlockPos controller, UUID owner) {
        String k = key(level.dimension(), controller);
        Link was = LINKS.get(k);
        if (was != null && !was.owner().equals(owner)) return false;
        if (!level.isLoaded(controller) || !level.getBlockState(controller).is(ShopContainers.STOCK_VAULTS)) return false;
        var be = level.getBlockEntity(controller);
        if (be == null || !controller.equals(ShopCapabilities.controller(be, controller))) return false;
        // A selection must never rebind all existing shops to a replacement.
        if (was != null && was.binding() != null) return was.accepts(be.getPersistentData().get(VAULT_ID));
        String binding = UUID.randomUUID().toString();
        be.getPersistentData().putString(VAULT_ID, binding);
        be.setChanged();
        LINKS.put(k, new Link(owner, binding));
        JsonObject o = new JsonObject();
        o.addProperty("owner", owner.toString());
        o.addProperty("binding", binding);
        Storage.get().put(Collections.STOCK_LINKS, k, o);
        level.invalidateCapabilities(controller);
        return true;
    }

    /** Remove a vault and unlink every shop it fed. */
    public static void unlink(Level level, BlockPos controller) {
        String k = key(level.dimension(), controller);
        LINKS.remove(k);
        Storage.get().remove(Collections.STOCK_LINKS, k);
        for (Shop s : Shops.linkedTo(level.dimension(), controller)) {
            s.vault = null;
            Shops.save(s);
            ShopEvents.updated(s, ShopUpdatedEvent.Change.VAULT_CHANGED, null, null);
        }
        level.invalidateCapabilities(controller);
    }

    static void linkedShop(String id) { restocks.added(id); }

    static void resetRestocks() {
        restocks.clear();
    }

    // ---------- restocking ----------

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (!Features.on(Features.STOCK_VAULTS, Features.SV_AUTO_RESTOCK)) return;
        MinecraftServer server = e.getServer();
        for (String id : restocks.next(StockChanges.linkedIds(), ShopConfig.RESTOCK_SECONDS.get() * 20)) {
            Shop s = Shops.get(id);
            if (s != null && s.vault != null && !s.admin) restock(server, s);
        }
    }

    /**
     * Keep a shop and its vault in step. Both must be loaded.
     * BUY shops: refill low items from the vault. SELL shops: move what the shop bought into the vault.
     */
    public static void restock(MinecraftServer server, Shop s) {
        if (!Features.on(Features.STOCK_VAULTS) || !linked(s)) return;
        ServerLevel level = server.getLevel(s.dimension);
        if (level == null || !level.isLoaded(s.pos()) || !level.isLoaded(s.vault)) return;
        boolean changed = false;
        if (s.effectiveType() == ShopType.SELL) {
            for (ShopRow r : s.rows.values()) {
                if (r.item != null && ShopStock.moveShopToVault(level, s, r) > 0) changed = true;
            }
        } else {
            int below = ShopConfig.RESTOCK_BELOW.get();
            for (ShopRow r : s.rows.values()) {
                if (!r.buyListed()) continue;
                int inShop = ShopStock.countShop(level, s, r);
                if (inShop >= below) continue;
                if (ShopStock.moveVaultToShop(level, s, r, Integer.MAX_VALUE) > 0) changed = true;
            }
        }
        if (changed) ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, null, null);
    }

    static ResourceKey<Level> dim(String location) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(location));
    }
}
