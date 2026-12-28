package com.tac5studios.elementseconomy.core;

import com.tac5studios.elementseconomy.servershop.ServerRow;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementseconomy.servershop.ServerShopTrade;
import com.tac5studios.elementseconomy.servershop.ServerShops;
import com.tac5studios.elementseconomy.shop.Shop;
import com.tac5studios.elementseconomy.shop.ShopContainers;
import com.tac5studios.elementseconomy.shop.ShopRow;
import com.tac5studios.elementseconomy.shop.ShopStock;
import com.tac5studios.elementseconomy.shop.ShopTrade;
import com.tac5studios.elementseconomy.shop.Shops;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.shop.OfferStock;
import com.tac5studios.elementsvault.shop.ShopInfo;
import com.tac5studios.elementsvault.shop.ShopOffer;
import com.tac5studios.elementsvault.shop.ShopPosition;
import com.tac5studios.elementsvault.shop.ShopRegistry;
import com.tac5studios.elementsvault.shop.ShopSource;
import com.tac5studios.elementsvault.shop.ShopType;
import com.tac5studios.elementsvault.shop.StockSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The shop registry other mods get from Elements: Vault. {@link ApiFacade} wraps it so the
 * api.read switch applies. Player shop stock is only read while the shop's chunk is loaded;
 * server shop stock comes from the saved rows.
 */
public final class ShopRegistryImpl implements ShopRegistry {

    @Override
    public boolean snapshotComplete(ShopSource source) {
        // Admin containers live in player storage but appear in the server registry.
        return Shops.snapshotComplete() && (source == ShopSource.PLAYER || ServerShops.snapshotComplete());
    }

    @Override
    public List<ShopInfo> playerShops() {
        List<ShopInfo> out = new ArrayList<>();
        for (Shop s : Shops.all()) if (!s.admin) out.add(info(s));
        return out;
    }

    @Override
    public List<ShopInfo> serverShops() {
        List<ShopInfo> out = new ArrayList<>();
        for (ServerShop s : ServerShops.all()) out.add(info(s));
        for (Shop s : Shops.all()) if (s.admin) out.add(info(s));
        return out;
    }

    @Override
    public Optional<ShopInfo> playerShop(String id) {
        Shop s = Shops.get(id);
        return s == null || s.admin ? Optional.empty() : Optional.of(info(s));
    }

    @Override
    public Optional<ShopInfo> serverShop(String id) {
        ServerShop s = ServerShops.get(id);
        if (s != null) return Optional.of(info(s));
        Shop c = Shops.get(id);
        return c == null || !c.admin ? Optional.empty() : Optional.of(info(c));
    }

    @Override
    public Optional<ShopInfo> at(ResourceKey<Level> dimension, BlockPos pos) {
        Shop s = Shops.at(dimension, pos);
        if (s != null) return Optional.of(info(s));
        ServerShop server = ServerShops.byLink(ServerShops.blockKey(dimension, pos));
        return server == null ? Optional.empty() : Optional.of(info(server));
    }

    @Override
    public boolean containerReplaced(ShopInfo shop) {
        Shop s = Shops.get(shop.id());
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (s == null || s.admin != shop.server() || server == null) return false;
        ServerLevel level = server.getLevel(s.dimension);
        if (level == null) return false;
        for (BlockPos pos : s.positions) if (!level.isLoaded(pos)) return false;
        return !ShopContainers.matches(level, s);
    }

    @Override
    public Optional<StockSnapshot> stock(ShopInfo shop) {
        if (containerReplaced(shop)) return Optional.empty();
        if (shop.source() == ShopSource.SERVER) {
            ServerShop s = ServerShops.get(shop.id());
            if (s != null) return Optional.of(stock(s));
            Shop c = Shops.get(shop.id());
            return c != null && c.admin ? Optional.of(stockAdmin(c)) : Optional.empty();
        }
        Shop s = Shops.get(shop.id());
        if (s == null || s.admin) return Optional.empty();
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return Optional.empty();
        ServerLevel level = server.getLevel(s.dimension);
        if (level == null || !level.isLoaded(s.pos())) return Optional.empty();
        return Optional.of(stock(level, s));
    }

    // ---------- player shops ----------

    public static ShopInfo info(Shop s) {
        List<ShopOffer> offers = new ArrayList<>();
        for (ShopRow r : s.rows.values()) offers.add(offer(r));
        List<ShopPosition> positions = new ArrayList<>();
        for (BlockPos p : s.positions) positions.add(new ShopPosition(s.dimension, p));
        Instant created = s.created > 0 ? Instant.ofEpochMilli(s.created) : null;
        if (s.admin) {
            // A container-backed admin shop is a server shop with a physical container position:
            // no owner and no vault, and payments follow the server shop account flow.
            return new ShopInfo(s.id, ShopSource.SERVER, null, null, s.name, type(s.effectiveType()), s.open,
                    positions, null, offers, created, s.visible, s.hologram);
        }
        ShopPosition vault = com.tac5studios.elementseconomy.shop.StockVaults.linked(s)
                ? new ShopPosition(s.dimension, s.vault) : null;
        return new ShopInfo(s.id, ShopSource.PLAYER, s.owner, s.ownerName, s.name, type(s.effectiveType()), s.open,
                positions, vault, offers, created, s.visible, s.hologram);
    }

    private static ShopOffer offer(ShopRow r) {
        Optional<com.tac5studios.elementsvault.Currency> currency = ShopTrade.currency(r);
        Money buy = currency.map(c -> r.buyPrice == null ? null : c.of(r.buyPrice)).orElse(null);
        Money sell = currency.map(c -> r.sellPrice == null ? null : c.of(r.sellPrice)).orElse(null);
        return new ShopOffer(r.key, r.item == null ? ItemStack.EMPTY : r.item, buy, sell, r.per, r.dailyLimit,
                r.enabled, r.wanted);
    }

    /** Admin container shop stock: unlimited stock and space, independent of the container. */
    private static StockSnapshot stockAdmin(Shop s) {
        List<OfferStock> offers = new ArrayList<>();
        for (ShopRow r : s.rows.values()) {
            int stockLeft = Integer.MAX_VALUE;
            int available = r.buyListed() ? stockLeft : 0;
            // A row without a sell side still has unlimited capacity on an admin shop, so /find
            // reports it as unbounded rather than as a full shop.
            int room = r.sellListed() ? r.wantedLeft() : stockLeft;
            offers.add(new OfferStock(r.key, stockLeft, 0, available, room, room));
        }
        return new StockSnapshot(s.id, Instant.now(), offers);
    }

    private static StockSnapshot stock(ServerLevel level, Shop s) {
        // Reuse only within this synchronous snapshot. Trades and later reads must
        // resolve capabilities again after a chunk, binding or container change.
        var container = ShopStock.shop(level, s);
        var vault = ShopStock.vault(level, s);
        List<OfferStock> offers = new ArrayList<>(s.rows.size());
        for (ShopRow r : s.rows.values()) {
            int inShop = 0;
            int inVault = 0;
            int available = 0;
            int room = 0;
            int capacity = 0;
            if (r.item != null) {
                inShop = ShopStock.count(container, r.item);
                inVault = ShopStock.count(vault, r.item);
                if (r.buyListed()) available = ShopStock.available(inShop, inVault);
                capacity = ShopStock.snapshotCapacity(container, vault, r, Integer.MAX_VALUE / 2);
                if (r.sellListed()) room = capacity;
            }
            offers.add(new OfferStock(r.key, inShop, inVault, available, room, capacity));
        }
        return new StockSnapshot(s.id, Instant.now(), offers);
    }

    // ---------- server shops ----------

    public static ShopInfo info(ServerShop s) {
        List<ShopOffer> offers = new ArrayList<>();
        for (ServerRow r : s.rows.values()) offers.add(offer(r));
        List<ShopPosition> positions = new ArrayList<>();
        for (ServerShop.Link link : s.links) {
            if (!ServerShop.Link.BLOCK.equals(link.kind())) continue;
            ShopPosition p = block(link.target());
            if (p != null) positions.add(p);
        }
        return new ShopInfo(s.id, ShopSource.SERVER, null, null, s.name, type(s.effectiveType()), s.open,
                positions, null, offers, null, s.visible, s.hologram);
    }

    private static ShopOffer offer(ServerRow r) {
        Optional<com.tac5studios.elementsvault.Currency> currency = ServerShopTrade.currency(r);
        Money buy = currency.map(c -> r.buyPrice == null ? null : c.of(r.buyPrice)).orElse(null);
        Money sell = currency.map(c -> r.sellPrice == null ? null : c.of(r.sellPrice)).orElse(null);
        return new ShopOffer(r.key, r.item == null ? ItemStack.EMPTY : r.item, buy, sell, r.per, 0, r.enabled, r.wanted);
    }

    private static StockSnapshot stock(ServerShop s) {
        List<OfferStock> offers = new ArrayList<>();
        for (ServerRow r : s.rows.values()) {
            int stockLeft = ServerShopTrade.stockLeft(r);
            int available = r.buyListed() ? stockLeft : 0;
            int room = r.sellListed() ? ServerShopTrade.buybackLeft(r) : 0;
            offers.add(new OfferStock(r.key, stockLeft, 0, available, room, room));
        }
        return new StockSnapshot(s.id, Instant.now(), offers);
    }

    // ---------- helpers ----------

    private static ShopType type(com.tac5studios.elementseconomy.shop.ShopType type) {
        return switch (type) {
            case BUY -> ShopType.BUY;
            case SELL -> ShopType.SELL;
            case BOTH -> ShopType.BOTH;
        };
    }

    /** A server shop's block link target: block|dimension|packed position. */
    @Nullable
    private static ShopPosition block(String target) {
        String[] parts = target.split("\\|", 3);
        if (parts.length != 3 || !ServerShop.Link.BLOCK.equals(parts[0])) return null;
        ResourceLocation dimension = ResourceLocation.tryParse(parts[1]);
        if (dimension == null) return null;
        try {
            return new ShopPosition(ResourceKey.create(Registries.DIMENSION, dimension), BlockPos.of(Long.parseLong(parts[2])));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
