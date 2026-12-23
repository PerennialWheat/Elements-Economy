package com.tac5studios.elementseconomy.core;

import com.tac5studios.elementseconomy.servershop.ServerRow;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementseconomy.servershop.ServerShopTrade;
import com.tac5studios.elementseconomy.servershop.ServerShops;
import com.tac5studios.elementseconomy.shop.Shop;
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
    public List<ShopInfo> playerShops() {
        List<ShopInfo> out = new ArrayList<>();
        for (Shop s : Shops.all()) out.add(info(s));
        return out;
    }

    @Override
    public List<ShopInfo> serverShops() {
        List<ShopInfo> out = new ArrayList<>();
        for (ServerShop s : ServerShops.all()) out.add(info(s));
        return out;
    }

    @Override
    public Optional<ShopInfo> playerShop(String id) {
        Shop s = Shops.get(id);
        return s == null ? Optional.empty() : Optional.of(info(s));
    }

    @Override
    public Optional<ShopInfo> serverShop(String id) {
        ServerShop s = ServerShops.get(id);
        return s == null ? Optional.empty() : Optional.of(info(s));
    }

    @Override
    public Optional<ShopInfo> at(ResourceKey<Level> dimension, BlockPos pos) {
        Shop s = Shops.at(dimension, pos);
        if (s != null) return Optional.of(info(s));
        ServerShop server = ServerShops.byLink(ServerShops.blockKey(dimension, pos));
        return server == null ? Optional.empty() : Optional.of(info(server));
    }

    @Override
    public Optional<StockSnapshot> stock(ShopInfo shop) {
        if (shop.source() == ShopSource.SERVER) {
            ServerShop s = ServerShops.get(shop.id());
            return s == null ? Optional.empty() : Optional.of(stock(s));
        }
        Shop s = Shops.get(shop.id());
        if (s == null) return Optional.empty();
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
        ShopPosition vault = s.vault == null ? null : new ShopPosition(s.dimension, s.vault);
        Instant created = s.created > 0 ? Instant.ofEpochMilli(s.created) : null;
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

    private static StockSnapshot stock(ServerLevel level, Shop s) {
        List<OfferStock> offers = new ArrayList<>();
        for (ShopRow r : s.rows.values()) {
            int inShop = 0;
            int inVault = 0;
            int available = 0;
            int room = 0;
            if (r.item != null) {
                inShop = ShopStock.countShop(level, s, r);
                inVault = ShopStock.countVault(level, s, r);
                if (r.buyListed()) available = ShopStock.available(level, s, r);
                if (r.sellListed()) room = ShopStock.roomForSold(level, s, r, Integer.MAX_VALUE / 2);
            }
            int capacity = r.item == null ? 0 : ShopStock.roomForSold(level, s, r, Integer.MAX_VALUE / 2);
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
