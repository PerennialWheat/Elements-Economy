package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.compat.V;
import com.tac5studios.elementseconomy.util.Players;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementsvault.Cause;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.Result;
import com.tac5studios.elementsvault.event.ShopPurchaseEvent;
import com.tac5studios.elementsvault.event.ShopSaleEvent;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import com.tac5studios.elementsvault.shop.ShopPosition;
import com.tac5studios.elementsvault.shop.ShopSale;
import com.tac5studios.elementsvault.shop.ShopSaleHandler;
import com.tac5studios.elementsvault.shop.ShopSaleReceipt;
import com.tac5studios.elementsvault.shop.ShopSaleSettlement;
import com.tac5studios.elementsvault.shop.ShopSource;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.NeoForge;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Buying from and selling to player shops. Every step is checked before anything moves,
 * and anything that fails half-way is put back (money refunded, items returned).
 * Each row's buy and sell sides trade independently, so one row can offer both.
 * With trades.partial_fill on, a trade is scaled down to what stock, space, funds and the
 * shop's spending limit can cover.
 */
@SuppressWarnings("resource") // the server belongs to Minecraft and is never closed here
public final class ShopTrade {

    private ShopTrade() {}

    public static Optional<Currency> currency(ShopRow r) {
        Economy e = Economy.get();
        ResourceLocation id = ResourceLocation.tryParse(r.currency == null ? "" : r.currency);
        return e == null || id == null ? Optional.empty() : e.currency(id);
    }

    public static ServerLevel level(ServerPlayer p, Shop s) {
        return Players.server(p).getLevel(s.dimension);
    }

    public static Slots inventory(ServerPlayer p) {
        return V.C.playerSlots(p);
    }

    /** Economy's shop type as the Vault API shop type. */
    public static com.tac5studios.elementsvault.shop.ShopType saleType(ShopType type) {
        return switch (type) {
            case BUY -> com.tac5studios.elementsvault.shop.ShopType.BUY;
            case SELL -> com.tac5studios.elementsvault.shop.ShopType.SELL;
            case BOTH -> com.tac5studios.elementsvault.shop.ShopType.BOTH;
        };
    }

    /** The terms a customer saw on the confirm screen. The trade only goes through if they still hold. */
    public record Quote(ShopType side, String currency, BigInteger price, int per) {
        public static Quote of(ShopRow r, ShopType side) {
            BigInteger price = side == ShopType.BUY ? r.buyPrice : r.sellPrice;
            return new Quote(side, r.currency == null ? "" : r.currency,
                    price == null ? BigInteger.ZERO : price, r.per);
        }

        boolean matches(ShopRow r) {
            BigInteger now = side == ShopType.BUY ? r.buyPrice : r.sellPrice;
            return currency.equals(r.currency == null ? "" : r.currency)
                    && now != null && price.equals(now) && per == r.per;
        }
    }

    private static List<ShopPosition> positions(Shop s) {
        List<ShopPosition> out = new ArrayList<>();
        for (var pos : s.positions) out.add(new ShopPosition(s.dimension, pos));
        return out;
    }

    private static void sendSettlementFailure(ServerPlayer p, ShopSaleSettlement settlement) {
        Component message = settlement.message();
        if (message != null && !message.getString().isEmpty()) p.sendSystemMessage(message);
    }

    private static boolean firePre(ServerPlayer p, ShopSale sale) {
        if (!Features.on(Features.API, Features.API_EVENTS)) return true;
        ShopSaleEvent.Pre pre = NeoForge.EVENT_BUS.post(new ShopSaleEvent.Pre(sale));
        if (!pre.isCanceled()) return true;
        Component message = pre.message();
        if (message != null && !message.getString().isEmpty()) p.sendSystemMessage(message);
        return false;
    }

    private static void firePost(ShopSaleHandler handler, ShopSale sale, ShopSaleReceipt receipt) {
        if (handler != null) {
            try {
                handler.afterSale(sale, receipt);
            } catch (RuntimeException ex) {
                ElementsEconomy.LOGGER.warn("[Economy] Shop sale handler {} afterSale failed: {}", handler.id(), ex.toString());
            }
        }
        if (Features.on(Features.API, Features.API_EVENTS)) {
            ShopEvents.notifyObservers(new ShopSaleEvent.Post(sale, receipt));
        }
    }

    private static ShopSaleReceipt receipt(ShopSale sale, Currency currency, ShopSaleSettlement settlement,
                                           int postTradeStock, ShopSaleHandler handler) {
        Money tax = settlement != null && settlement.tax() != null ? settlement.tax() : currency.zero();
        String reference = settlement == null ? null : settlement.reference();
        String handlerId = handler == null ? null : handler.id().toString();
        return new ShopSaleReceipt(sale, sale.total(), tax, reference, postTradeStock, Instant.now(), handlerId);
    }

    static Money maxSpend(ShopSaleHandler handler, ShopSale provisional) {
        try {
            return handler.maxSpend(provisional);
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.warn("[Economy] Shop sale handler {} maxSpend failed: {}", handler.id(), ex.toString());
            return provisional.total().currency().zero();
        }
    }

    private static ShopSaleSettlement settle(ShopSaleHandler handler, ShopSale sale) {
        try {
            ShopSaleSettlement settlement = handler.settle(sale);
            return settlement == null ? ShopSaleSettlement.fail(Component.literal("Payment failed")) : settlement;
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.warn("[Economy] Shop sale handler {} settle failed: {}", handler.id(), ex.toString());
            return ShopSaleSettlement.fail(Component.literal("Payment failed"));
        }
    }

    /** Builds a sale for a shop row: admin container shops settle as server shops with no owner. */
    private static ShopSale sale(Shop s, UUID tradeId, ShopType type, ShopRow r, int fill, int requested,
                                 Money bundlePrice, Money total, UUID customer, Cause cause) {
        return new ShopSale(tradeId, s.admin ? ShopSource.SERVER : ShopSource.PLAYER, s.id, s.name,
                s.admin ? null : s.owner, saleType(type), positions(s), r.key, r.item, r.per, fill, requested,
                bundlePrice, total, customer, type == ShopType.BUY, cause);
    }

    /** A handler can cover only some currencies. Keep existing till funds reachable too. */
    static boolean usesTill(Shop s, Economy economy) {
        if (s.admin) return false;
        if (!s.till.isEmpty() || economy == null || !economy.hasSaleHandler()) return true;
        for (ShopRow row : s.rows.values()) {
            Optional<Currency> currency = currency(row);
            if (currency.isEmpty()) continue;
            for (ShopType side : List.of(ShopType.BUY, ShopType.SELL)) {
                BigInteger price = side == ShopType.BUY ? row.buyPrice : row.sellPrice;
                if (price == null || price.signum() <= 0) continue;
                Money amount = currency.get().of(price);
                ShopSale sample = sale(s, UUID.randomUUID(), side, row, row.per, row.per,
                        amount, amount, s.owner, Cause.shop(s.id, s.owner));
                if (economy.saleHandlerFor(sample) == null) return true;
            }
        }
        return false;
    }

    /** Gives items to a player, dropping anything that doesn't fit. Used by admin shops that spawn stock. */
    private static void give(ServerPlayer p, ItemStack template, int count) {
        int left = count;
        while (left > 0) {
            int n = Math.min(left, template.getMaxStackSize());
            ItemStack st = template.copyWithCount(n);
            if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
            left -= n;
        }
    }

    private static void boughtMessage(ServerPlayer p, int fill, String itemName, String amount, boolean freePrice) {
        if (freePrice) Msg.send(p, "shop.bought_free", "count", fill, "item", itemName);
        else Msg.send(p, "shop.bought", "count", fill, "item", itemName, "amount", amount);
    }

    private static void soldMessage(ServerPlayer p, int fill, String itemName, String amount, boolean freePrice) {
        if (freePrice) Msg.send(p, "shop.sold_free", "count", fill, "item", itemName);
        else Msg.send(p, "shop.sold", "count", fill, "item", itemName, "amount", amount);
    }

    /** Player buys {@code bundles} bundles from a row's buy side. */
    public static boolean buy(ServerPlayer p, Shop s, ShopRow r, int bundles, Quote seen) {
        return buy(p, s, r, bundles, seen, null);
    }

    static void confirm(ServerPlayer p, Shop s, ShopRow r, int bundles, Quote seen, ItemStack expected, Runnable reopen) {
        var cur = currency(r);
        if (cur.isEmpty() || !seen.matches(r) || r.per <= 0 || bundles <= 0 || bundles > Integer.MAX_VALUE / r.per) return;
        int requested = bundles * r.per;
        var each = cur.get().of(seen.price());
        var offer = sale(s, UUID.randomUUID(), seen.side(), r, requested, requested, each, each.multiply(bundles),
                p.getUUID(), Cause.shop(s.id, p.getUUID()));
        boolean admin = s.admin;
        var owner = s.owner;
        var vault = s.vault;
        var registration = StockVaults.registration(s);
        DeferredTrade.start(p, offer, () -> TradeMenu.near(p, s) && s.open && s.rows.get(r.key) == r
                        && admin == s.admin && owner.equals(s.owner) && seen.matches(r)
                        && java.util.Objects.equals(vault, s.vault) && registration == StockVaults.registration(s)
                        && ItemStack.isSameItemSameComponents(expected, r.item)
                        && (seen.side() == ShopType.BUY ? r.buyListed() : r.sellListed()),
                ticket -> {
                    if (seen.side() == ShopType.BUY) buy(p, s, r, bundles, seen, ticket);
                    else sell(p, s, r, bundles, seen, ticket);
                }, reopen);
    }

    private static boolean buy(ServerPlayer p, Shop s, ShopRow r, int bundles, Quote seen, DeferredTrade ticket) {
        if (Shops.get(s.id) != s || s.rows.get(r.key) != r || seen.side != ShopType.BUY || !seen.matches(r)) {
            Msg.send(p, "shop.price_changed");
            return false;
        }
        ServerLevel level = level(p, s);
        if (!s.open || level == null || !ShopContainers.matches(level, s)) {
            Msg.send(p, "shop.closed", "shop", s.name);
            return false;
        }
        Economy e = Economy.get();
        Optional<Currency> cur = currency(r);
        if (e == null || cur.isEmpty() || !r.buyListed() || r.buyPrice == null
                || r.buyPrice.signum() < 0 || bundles <= 0 || r.per <= 0 || bundles > Integer.MAX_VALUE / r.per) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        BigInteger price = r.buyPrice;
        String itemName = r.item.getHoverName().getString();
        int requested = bundles * r.per;
        boolean partial = Features.on(Features.PARTIAL_FILL);
        int available = ShopStock.available(level, s, r);
        int dailyRoom = Integer.MAX_VALUE;
        if (r.dailyLimit > 0 && Features.on(Features.PS_DAILY_LIMITS)) {
            dailyRoom = Math.max(0, r.dailyLimit - ShopDaily.used(s, r, p.getUUID()));
        }
        Money have = price.signum() == 0 ? cur.get().zero()
            : ticket == null ? e.spendable(p.getUUID(), cur.get()) : ticket.limit();
        int affordable = ShopSaleMath.affordableItems(have.amount(), price, r.per, requested);
        int room = ShopStock.room(inventory(p), r.item, requested);
        int fill = partial ? Math.min(requested, Math.min(available, Math.min(dailyRoom, Math.min(affordable, room)))) : requested;

        if (available < fill) {
            Msg.send(p, "shop.out_of_stock", "item", itemName);
            return false;
        }
        if (dailyRoom < fill) {
            Msg.send(p, "shop.daily_limit", "item", itemName);
            return false;
        }
        if (affordable < fill) {
            Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(ShopSaleMath.cost(price, r.per, requested))), "balance", e.format(have));
            return false;
        }
        if (room < fill) {
            Msg.send(p, "shop.no_room");
            return false;
        }
        if (fill <= 0) {
            if (available <= 0) Msg.send(p, "shop.out_of_stock", "item", itemName);
            else if (dailyRoom <= 0) Msg.send(p, "shop.daily_limit", "item", itemName);
            else if (affordable <= 0) Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(price)), "balance", e.format(have));
            else if (room <= 0) Msg.send(p, "shop.no_room");
            else Msg.send(p, "general.currency_unavailable");
            return false;
        }

        BigInteger costAmount = ShopSaleMath.cost(price, r.per, fill);
        if (price.signum() > 0 && costAmount.signum() == 0) {
            Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(price)), "balance", e.format(have));
            return false;
        }
        Money cost = cur.get().of(costAmount);
        boolean freePrice = costAmount.signum() == 0;
        Cause cause = Cause.shop(s.id, p.getUUID());
        ShopSale sale = sale(s, UUID.randomUUID(), ShopType.BUY, r, fill, requested,
                cur.get().of(price), cost, p.getUUID(), cause);
        if (!firePre(p, sale)) return false;
        ShopSaleHandler handler = freePrice ? null : e.saleHandlerFor(sale);

        if (ticket != null) {
            boolean wasAdmin = s.admin;
            var previousOwner = s.owner;
            return ticket.submit(handler, sale, () -> {
                if (ShopStock.room(inventory(p), r.item, fill) < fill) return false;
                if (r.dailyLimit > 0 && Features.on(Features.PS_DAILY_LIMITS)
                        && r.dailyLimit - ShopDaily.used(s, r, p.getUUID()) < fill) return false;
                return s.admin || ticket.take(ShopStock.takeForSale(level, s, r, fill), sale,
                        stacks -> ShopStock.restoreStock(level, s, stacks));
            }, paid -> !p.hasDisconnected() && !p.isRemoved() && Shops.get(s.id) == s && s.rows.get(r.key) == r
                    && wasAdmin == s.admin && previousOwner.equals(s.owner)
                    && ItemStack.isSameItemSameComponents(sale.item(), r.item)
                    && ShopStock.room(inventory(p), r.item, fill) >= fill
                    && deliverBuy(p, level, s, r, sale, handler, paid, ticket.stacks(), e, itemName));
        }
        if (handler != null) {
            List<ItemStack> got = s.admin ? List.of() : ShopStock.takeForSale(level, s, r, fill);
            if (!s.admin && got.stream().mapToInt(ItemStack::getCount).sum() < fill) {
                ShopStock.restoreStock(level, s, got);
                Msg.send(p, "shop.out_of_stock", "item", itemName);
                return false;
            }
            ShopSaleSettlement settlement = settle(handler, sale);
            if (!settlement.success()) {
                if (!s.admin) ShopStock.restoreStock(level, s, got);
                sendSettlementFailure(p, settlement);
                return false;
            }
            return deliverBuy(p, level, s, r, sale, handler, settlement, got, e, itemName);
        }

        if (s.admin) {
            // Admin container shop without a sale handler: the built-in flow pays the server
            // (money leaves the economy) and spawns the items.
            if (!freePrice) {
                Result paid = e.pay(p.getUUID(), cost, cause);
                if (!paid.success()) {
                    Msg.send(p, "shop.not_enough", "amount", e.format(cost), "balance", e.format(have));
                    return false;
                }
            }
            give(p, r.item, fill);
            p.containerMenu.broadcastChanges();
            if (r.dailyLimit > 0) ShopDaily.add(s, r, p.getUUID(), fill);
            boughtMessage(p, fill, itemName, e.format(cost), freePrice);
            alert(p, s, "shop.alert_sold", fill, itemName, e.format(cost), freePrice);
            if (Features.on(Features.API, Features.API_EVENTS)) {
                ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), null, s.id, r.item, fill, cost, true));
            }
            firePost(null, sale, receipt(sale, cur.get(), null, 0, null));
            afterBuy(p, level, s, r, itemName);
            ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
            return true;
        }

        List<ItemStack> got = ShopStock.takeForSale(level, s, r, fill);
        int count = got.stream().mapToInt(ItemStack::getCount).sum();
        if (count < fill) {
            ShopStock.restoreStock(level, s, got);
            Msg.send(p, "shop.out_of_stock", "item", itemName);
            return false;
        }

        if (!freePrice) {
            Result paid = e.pay(p.getUUID(), cost, cause);
            if (!paid.success()) {
                ShopStock.restoreStock(level, s, got);
                Msg.send(p, "shop.not_enough", "amount", e.format(cost), "balance", e.format(have));
                return false;
            }
        }
        int postStock = ShopStock.countShop(level, s, r);
        for (ItemStack st : got) {
            if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
        }
        p.containerMenu.broadcastChanges();

        if (!freePrice) s.addTill(cur.get().id().toString(), cost.amount());
        Shops.save(s);
        if (r.dailyLimit > 0) ShopDaily.add(s, r, p.getUUID(), fill);

        boughtMessage(p, fill, itemName, e.format(cost), freePrice);
        alert(p, s, "shop.alert_sold", fill, itemName, e.format(cost), freePrice);
        if (Features.on(Features.API, Features.API_EVENTS)) {
            ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), s.owner, s.id, r.item, fill, cost, true));
        }
        firePost(null, sale, receipt(sale, cur.get(), null, postStock, null));
        afterBuy(p, level, s, r, itemName);
        ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
        return true;
    }

    private static boolean deliverBuy(ServerPlayer p, ServerLevel level, Shop s, ShopRow r, ShopSale sale,
                                      ShopSaleHandler handler, ShopSaleSettlement settlement, List<ItemStack> got,
                                      Economy e, String itemName) {
        int fill = sale.quantity();
        Money cost = sale.total();
        if (s.admin) give(p, r.item, fill);
        else for (ItemStack st : got) {
            if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
        }
        p.containerMenu.broadcastChanges();
        int postStock = s.admin ? 0 : ShopStock.countShop(level, s, r);
        if (r.dailyLimit > 0) ShopDaily.add(s, r, p.getUUID(), fill);
        boughtMessage(p, fill, itemName, e.format(cost), false);
        alert(p, s, "shop.alert_sold", fill, itemName, e.format(cost), false);
        if (Features.on(Features.API, Features.API_EVENTS)) {
            ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), s.admin ? null : s.owner, s.id, r.item, fill, cost, true));
        }
        firePost(handler, sale, receipt(sale, cost.currency(), settlement, postStock, handler));
        afterBuy(p, level, s, r, itemName);
        ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
        return true;
    }

    private static void afterBuy(ServerPlayer p, ServerLevel level, Shop s, ShopRow r, String itemName) {
        if (s.vault != null && Features.on(Features.STOCK_VAULTS, Features.SV_RESTOCK_AFTER_SALE)) {
            StockVaults.restock(Players.server(p), s);
        }
        if (ShopStock.available(level, s, r) == 0) {
            ServerPlayer owner = Players.server(p).getPlayerList().getPlayer(s.owner);
            if (owner != null && Features.on(Features.PS_SALE_ALERTS)) Msg.send(owner, "shop.alert_empty", "shop", s.name, "item", itemName);
        }
    }

    /**
     * SELL: most items the shop can pay for right now (wanted, funds and room). Uses the registered
     * sale handler's spending limit when there is one, otherwise the shop's till (or unlimited for
     * an admin shop). Free buybacks are limited only by wanted and room.
     */
    public static int sellableItems(Shop s, ShopRow r, ServerPlayer p) {
        return sellableItems(level(p, s), s, r, p.getUUID());
    }

    /** SELL: items the shop can pay for, for display checks that have no customer player at hand. */
    public static int sellableItems(ServerLevel level, Shop s, ShopRow r, UUID customer) {
        return sellableItems(level, s, r, customer, ShopTrade::maxSpend);
    }

    static int sellableItems(ServerLevel level, Shop s, ShopRow r, UUID customer,
                             java.util.function.BiFunction<ShopSaleHandler, ShopSale, Money> limit) {
        Economy e = Economy.get();
        Optional<Currency> cur = currency(r);
        if (e == null || level == null || cur.isEmpty() || r.item == null || r.item.isEmpty() || r.sellPrice == null) {
            return 0;
        }
        int wanted = r.wanted == Integer.MAX_VALUE || r.wanted < 0 ? Integer.MAX_VALUE : r.wanted;
        int cap = Math.max(0, wanted);
        if (cap <= 0) return 0;
        if (!s.admin) {
            cap = ShopStock.roomForSold(level, s, r, cap);
            if (cap <= 0) return 0;
        }
        if (r.sellPrice.signum() <= 0) return cap;
        Cause cause = Cause.shop(s.id, customer);
        BigInteger cost = ShopSaleMath.cost(r.sellPrice, r.per, cap);
        ShopSale provisional = sale(s, UUID.randomUUID(), ShopType.SELL, r, cap, cap,
                cur.get().of(r.sellPrice), cur.get().of(cost), customer, cause);
        ShopSaleHandler handler = e.saleHandlerFor(provisional);
        int affordable;
        if (handler != null) {
            Money max = limit.apply(handler, provisional);
            affordable = max == null ? cap
                    : (max.currency().id().equals(cur.get().id())
                        ? ShopSaleMath.affordableItems(max.amount(), r.sellPrice, r.per, cap) : 0);
        } else if (s.admin) {
            affordable = cap; // admin shops are a server faucet when no sale handler is installed
        } else {
            affordable = ShopSaleMath.affordableItems(s.till(cur.get().id().toString()), r.sellPrice, r.per, cap);
        }
        return Math.min(cap, Math.max(0, affordable));
    }

    /** Player sells {@code bundles} bundles to a row's sell side. */
    public static boolean sell(ServerPlayer p, Shop s, ShopRow r, int bundles, Quote seen) {
        return sell(p, s, r, bundles, seen, null);
    }

    private static boolean sell(ServerPlayer p, Shop s, ShopRow r, int bundles, Quote seen, DeferredTrade ticket) {
        if (Shops.get(s.id) != s || s.rows.get(r.key) != r || seen.side != ShopType.SELL || !seen.matches(r)) {
            Msg.send(p, "shop.price_changed");
            return false;
        }
        ServerLevel level = level(p, s);
        if (!s.open || level == null || !ShopContainers.matches(level, s)) {
            Msg.send(p, "shop.closed", "shop", s.name);
            return false;
        }
        Economy e = Economy.get();
        Optional<Currency> cur = currency(r);
        if (e == null || cur.isEmpty() || !r.sellListed() || r.sellPrice == null
                || r.sellPrice.signum() < 0 || bundles <= 0 || r.per <= 0 || bundles > Integer.MAX_VALUE / r.per) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        BigInteger price = r.sellPrice;
        boolean freePrice = price.signum() == 0;
        String itemName = r.item.getHoverName().getString();
        int requested = bundles * r.per;
        boolean partial = Features.on(Features.PARTIAL_FILL);
        Slots inv = inventory(p);
        Cause cause = Cause.shop(s.id, p.getUUID());
        BigInteger requestedCost = ShopSaleMath.cost(price, r.per, requested);
        ShopSale provisional = sale(s, UUID.randomUUID(), ShopType.SELL, r, requested, requested,
                cur.get().of(price), cur.get().of(requestedCost), p.getUUID(), cause);
        ShopSaleHandler handler = freePrice ? null : e.saleHandlerFor(provisional);
        int spendableItems;
        if (handler != null) {
            Money max = ticket == null ? maxSpend(handler, provisional) : ticket.limit();
            spendableItems = max == null ? requested
                    : (max.currency().id().equals(cur.get().id())
                        ? ShopSaleMath.affordableItems(max.amount(), price, r.per, requested) : 0);
        } else if (s.admin) {
            spendableItems = requested; // admin shops are a server faucet when no sale handler is installed
        } else {
            spendableItems = ShopSaleMath.affordableItems(s.till(cur.get().id().toString()), price, r.per, requested);
        }
        int wanted = r.wantedLeft();
        int carry = ShopStock.count(inv, r.item);
        int room = ShopStock.roomForSold(level, s, r, requested);
        int fill = partial ? Math.min(requested, Math.min(wanted, Math.min(carry, Math.min(room, spendableItems)))) : requested;

        if (wanted < fill || spendableItems < fill || room < fill) {
            Msg.send(p, "shop.not_buying");
            return false;
        }
        if (carry < fill) {
            Msg.send(p, "general.bad_amount", "input", fill);
            return false;
        }
        if (fill <= 0) {
            if (wanted <= 0 || spendableItems <= 0 || room <= 0) Msg.send(p, "shop.not_buying");
            else Msg.send(p, "general.bad_amount", "input", requested);
            return false;
        }
        BigInteger costAmount = ShopSaleMath.cost(price, r.per, fill);
        if (price.signum() > 0 && costAmount.signum() == 0) {
            Msg.send(p, "shop.not_buying");
            return false;
        }
        Money offer = cur.get().of(costAmount);
        if (ticket == null && !freePrice && !e.canDeposit(p.getUUID(), offer).success()) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        ShopSale sale = sale(s, provisional.tradeId(), ShopType.SELL, r, fill, requested,
                cur.get().of(price), offer, p.getUUID(), cause);
        if (!firePre(p, sale)) return false;

        java.util.function.Predicate<ShopSaleSettlement> deliver = paid -> {
            p.containerMenu.broadcastChanges();
            consumeWanted(r, fill);
            Shops.save(s);
            if (!s.admin && s.vault != null && Features.on(Features.STOCK_VAULTS, Features.SV_RESTOCK_AFTER_SALE)) {
                ShopStock.moveShopToVault(level, s, r);
            }
            int postStock = s.admin ? 0 : ShopStock.countShop(level, s, r);
            soldMessage(p, fill, itemName, e.format(offer), freePrice);
            alert(p, s, "shop.alert_bought", fill, itemName, e.format(offer), freePrice);
            if (Features.on(Features.API, Features.API_EVENTS)) {
                ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), s.admin ? null : s.owner, s.id, r.item, fill, offer, false));
            }
            firePost(handler, sale, receipt(sale, cur.get(), paid, postStock, handler));
            ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
            return true;
        };
        if (ticket != null) {
            boolean wasAdmin = s.admin;
            var previousOwner = s.owner;
            var previousVault = s.vault;
            var registration = StockVaults.registration(s);
            return ticket.submit(handler, sale, () -> r.wantedLeft() >= fill
                    && ShopStock.roomForSold(level, s, r, fill) >= fill
                    && ticket.take(ShopStock.extract(inv, r.item, fill), sale, stacks -> refund(p, stacks)),
                    paid -> {
                        if (Shops.get(s.id) != s || s.rows.get(r.key) != r || r.wantedLeft() < fill
                                || s.admin != wasAdmin || !previousOwner.equals(s.owner)
                                || !ShopContainers.matches(level, s)
                                || !java.util.Objects.equals(previousVault, s.vault)
                                || registration != StockVaults.registration(s)
                                || !ItemStack.isSameItemSameComponents(sale.item(), r.item)) return false;
                        if (!s.admin) {
                            var deposit = new ShopStock.Deposit();
                            if (!deposit.store(level, s, ticket.stacks())) {
                                deposit.rollback(ticket.stacks());
                                return false;
                            }
                        }
                        return deliver.test(paid);
                    });
        }
        List<ItemStack> taken = ShopStock.extract(inv, r.item, fill);
        ShopStock.Deposit deposit = new ShopStock.Deposit();
        if (taken.stream().mapToInt(ItemStack::getCount).sum() != fill
                || (!s.admin && !deposit.store(level, s, taken))) {
            refund(p, deposit.rollback(taken));
            Msg.send(p, "shop.not_buying");
            return false;
        }

        ShopSaleSettlement settlement = null;
        if (handler != null) {
            settlement = settle(handler, sale);
            if (!settlement.success()) {
                refund(p, deposit.rollback(taken));
                sendSettlementFailure(p, settlement);
                return false;
            }
        } else if (!freePrice) {
            if (!e.deposit(p.getUUID(), offer, cause).success()) {
                refund(p, deposit.rollback(taken));
                Msg.send(p, "general.currency_unavailable");
                return false;
            }
            if (!s.admin) s.addTill(cur.get().id().toString(), offer.amount().negate());
        }
        return deliver.test(settlement);
    }

    public static void refund(ServerPlayer player, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty() && !player.getInventory().add(stack) && !stack.isEmpty()) player.drop(stack, false);
        }
        player.containerMenu.broadcastChanges();
    }

    private static void consumeWanted(ShopRow r, int fill) {
        if (!r.unlimitedWanted()) r.wanted = Math.max(0, r.wanted - fill);
    }

    private static void alert(ServerPlayer customer, Shop s, String key, int items, String item, String amount,
                              boolean freePrice) {
        if (s.admin || !Features.on(Features.PS_SALE_ALERTS) || customer.getUUID().equals(s.owner)) return;
        ServerPlayer owner = Players.server(customer).getPlayerList().getPlayer(s.owner);
        if (owner != null) {
            Msg.send(owner, freePrice ? key + "_free" : key, "player", customer.getScoreboardName(),
                    "count", items, "item", item, "shop", s.name, "amount", amount);
        }
    }
}
