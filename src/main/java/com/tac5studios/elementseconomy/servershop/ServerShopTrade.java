package com.tac5studios.elementseconomy.servershop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.integration.NexusHook;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.shop.DeferredTrade;
import com.tac5studios.elementseconomy.shop.ShopEvents;
import com.tac5studios.elementseconomy.shop.ShopSaleMath;
import com.tac5studios.elementseconomy.shop.ShopStock;
import com.tac5studios.elementseconomy.shop.ShopTrade;
import com.tac5studios.elementseconomy.shop.ShopType;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.items.IItemHandler;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Trading with server shops. Each row's buy and sell sides trade independently.
 * Stock limits and rank prices apply when switched on. A registered sale handler can route the
 * money through another economy; otherwise buy shops withdraw and sell shops deposit.
 */
public final class ServerShopTrade {

    private ServerShopTrade() {}

    public static Optional<Currency> currency(ServerRow r) {
        Economy e = Economy.get();
        ResourceLocation id = ResourceLocation.tryParse(r.currency == null ? "" : r.currency);
        return e == null || id == null ? Optional.empty() : e.currency(id);
    }

    /** Price per bundle for this player on one side: their rank's price when rank prices are on, else the normal price. */
    public static BigInteger price(ServerRow r, UUID player, ShopType side) {
        BigInteger base = side == ShopType.SELL ? r.sellPrice : r.buyPrice;
        if (base == null) return BigInteger.ZERO;
        if (Features.on(Features.SERVER_SHOPS, Features.SS_RANK_PRICES)) {
            Map<String, BigInteger> ranks = side == ShopType.SELL ? r.sellRankPrices : r.buyRankPrices;
            if (!ranks.isEmpty()) {
                Optional<String> rank = NexusHook.rank(player);
                if (rank.isPresent()) {
                    for (Map.Entry<String, BigInteger> e : ranks.entrySet()) {
                        if (e.getKey().equalsIgnoreCase(rank.get())) return e.getValue();
                    }
                }
            }
        }
        return base;
    }

    public static boolean rankPriced(ServerRow r, UUID player, ShopType side) {
        BigInteger base = side == ShopType.SELL ? r.sellPrice : r.buyPrice;
        return base != null && !price(r, player, side).equals(base);
    }

    /** Items left to sell to customers on the buy side, or Integer.MAX_VALUE when unlimited. */
    public static int stockLeft(ServerRow r) {
        return Features.on(Features.SERVER_SHOPS, Features.SS_STOCK_LIMITS) && r.limited()
                ? Math.max(0, r.stock) : Integer.MAX_VALUE;
    }

    /** Items the server will still buy on the sell side, or Integer.MAX_VALUE when unlimited. */
    public static int buybackLeft(ServerRow r) {
        if (!Features.on(Features.SERVER_SHOPS, Features.SS_STOCK_LIMITS)) return Integer.MAX_VALUE;
        return r.wantedLeft();
    }

    private static List<ShopPosition> positions(ServerShop s) {
        List<ShopPosition> out = new ArrayList<>();
        for (ServerShop.Link link : s.links) {
            if (!ServerShop.Link.BLOCK.equals(link.kind())) continue;
            String[] parts = link.target().split("\\|", 3);
            if (parts.length != 3) continue;
            ResourceLocation dim = ResourceLocation.tryParse(parts[1]);
            if (dim == null) continue;
            try {
                out.add(new ShopPosition(ResourceKey.create(Registries.DIMENSION, dim), BlockPos.of(Long.parseLong(parts[2]))));
            } catch (NumberFormatException ignored) {
                // skip a broken link
            }
        }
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

    private static ShopSaleSettlement settle(ShopSaleHandler handler, ShopSale sale) {
        try {
            ShopSaleSettlement settlement = handler.settle(sale);
            return settlement == null ? ShopSaleSettlement.fail(Component.literal("Payment failed")) : settlement;
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.warn("[Economy] Shop sale handler {} settle failed: {}", handler.id(), ex.toString());
            return ShopSaleSettlement.fail(Component.literal("Payment failed"));
        }
    }

    private static Money maxSpend(ShopSaleHandler handler, ShopSale provisional) {
        try {
            return handler.maxSpend(provisional);
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.warn("[Economy] Shop sale handler {} maxSpend failed: {}", handler.id(), ex.toString());
            return provisional.total().currency().zero();
        }
    }

    static void confirm(ServerPlayer p, ServerShop s, ServerRow r, int bundles, ShopType side,
                        Money each, ItemStack expected, Runnable reopen) {
        if (r.per <= 0 || bundles <= 0 || bundles > Integer.MAX_VALUE / r.per) return;
        int requested = bundles * r.per;
        var offer = new ShopSale(UUID.randomUUID(), ShopSource.SERVER, s.id, s.name, null, ShopTrade.saleType(side),
                positions(s), r.key, expected, r.per, requested, requested, each, each.multiply(bundles), p.getUUID(),
                side == ShopType.BUY, Cause.shop("server:" + s.id, p.getUUID()));
        DeferredTrade.start(p, offer, () -> ServerShops.get(s.id) == s && s.rows.get(r.key) == r && s.open
                        && r.per == offer.per() && ItemStack.isSameItemSameComponents(expected, r.item)
                        && (side == ShopType.BUY ? r.buyListed() : r.sellListed())
                        && each.amount().equals(price(r, p.getUUID(), side))
                        && currency(r).filter(c -> c.id().equals(each.currency().id())).isPresent(),
                ticket -> trade(p, s, r, bundles, side, ticket), reopen);
    }

    /** Trade with one side of a server shop row. */
    public static boolean trade(ServerPlayer p, ServerShop s, ServerRow r, int bundles, ShopType side) {
        return trade(p, s, r, bundles, side, null);
    }

    private static boolean trade(ServerPlayer p, ServerShop s, ServerRow r, int bundles, ShopType side, DeferredTrade ticket) {
        if (side == ShopType.BOTH) return false;
        if (ServerShops.get(s.id) != s || s.rows.get(r.key) != r) {
            Msg.send(p, "shop.price_changed");
            return false;
        }
        Economy e = Economy.get();
        Optional<Currency> cur = currency(r);
        if (!s.open) {
            Msg.send(p, "shop.closed", "shop", s.name);
            return false;
        }
        if (e == null || cur.isEmpty() || bundles <= 0 || r.per <= 0 || bundles > Integer.MAX_VALUE / r.per) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        String itemName = r.item.getHoverName().getString();
        int requested = bundles * r.per;
        boolean partial = Features.on(Features.PARTIAL_FILL);
        BigInteger pricePerBundle = price(r, p.getUUID(), side);
        if (pricePerBundle == null || pricePerBundle.signum() < 0) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        IItemHandler inv = ShopTrade.inventory(p);
        Cause cause = Cause.shop("server:" + s.id, p.getUUID());

        if (side == ShopType.BUY) {
            if (!r.buyListed() || r.buyPrice == null) {
                Msg.send(p, "general.currency_unavailable");
                return false;
            }
            int stockLeft = stockLeft(r);
            Money have = pricePerBundle.signum() == 0 ? cur.get().zero()
                : ticket == null ? e.spendable(p.getUUID(), cur.get()) : ticket.limit();
            int affordable = ShopSaleMath.affordableItems(have.amount(), pricePerBundle, r.per, requested);
            int room = ShopStock.room(inv, r.item, requested);
            int fill = partial ? Math.min(requested, Math.min(stockLeft, Math.min(affordable, room))) : requested;
            if (stockLeft < fill) {
                Msg.send(p, "servershop.stock_limit", "item", itemName);
                return false;
            }
            if (affordable < fill) {
                Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(ShopSaleMath.cost(pricePerBundle, r.per, requested))), "balance", e.format(have));
                return false;
            }
            if (room < fill) {
                Msg.send(p, "shop.no_room");
                return false;
            }
            if (fill <= 0) {
                if (stockLeft <= 0) Msg.send(p, "servershop.stock_limit", "item", itemName);
                else if (affordable <= 0) Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(pricePerBundle)), "balance", e.format(have));
                else if (room <= 0) Msg.send(p, "shop.no_room");
                else Msg.send(p, "general.currency_unavailable");
                return false;
            }
            BigInteger costAmount = ShopSaleMath.cost(pricePerBundle, r.per, fill);
            if (pricePerBundle.signum() > 0 && costAmount.signum() == 0) {
                Msg.send(p, "shop.not_enough", "amount", e.format(cur.get().of(pricePerBundle)), "balance", e.format(have));
                return false;
            }
            Money total = cur.get().of(costAmount);
            boolean freePrice = costAmount.signum() == 0;
            ShopSale sale = new ShopSale(UUID.randomUUID(), ShopSource.SERVER, s.id, s.name, null, ShopTrade.saleType(ShopType.BUY),
                    positions(s), r.key, r.item, r.per, fill, requested, cur.get().of(pricePerBundle), total, p.getUUID(), true, cause);
            if (!firePre(p, sale)) return false;
            ShopSaleHandler handler = freePrice ? null : e.saleHandlerFor(sale);
            java.util.function.Predicate<ShopSaleSettlement> deliver = paid -> {
                int left = fill;
                while (left > 0) {
                    int n = Math.min(left, r.item.getMaxStackSize());
                    ItemStack st = r.item.copyWithCount(n);
                    if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
                    left -= n;
                }
                p.containerMenu.broadcastChanges();
                if (stockLeft != Integer.MAX_VALUE) {
                    r.stock -= fill;
                    ServerShops.save(s);
                }
                int postStock = stockLeft == Integer.MAX_VALUE ? 0 : r.stock;
                if (freePrice) Msg.send(p, "shop.bought_free", "count", fill, "item", itemName);
                else Msg.send(p, "shop.bought", "count", fill, "item", itemName, "amount", e.format(total));
                if (Features.on(Features.API, Features.API_EVENTS)) {
                    ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), null, "server:" + s.id, r.item, fill, total, true));
                }
                firePost(handler, sale, receipt(sale, cur.get(), paid, postStock, handler));
                ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
                return true;
            };
            if (ticket != null) {
                return ticket.submit(handler, sale,
                        () -> stockLeft(r) >= fill && ShopStock.room(inv, r.item, fill) >= fill,
                        paid -> !p.hasDisconnected() && !p.isRemoved() && ServerShops.get(s.id) == s
                                && s.rows.get(r.key) == r && ItemStack.isSameItemSameComponents(sale.item(), r.item)
                                && stockLeft(r) >= fill
                                && ShopStock.room(inv, r.item, fill) >= fill && deliver.test(paid));
            }
            ShopSaleSettlement settlement = null;
            if (handler != null) {
                settlement = settle(handler, sale);
                if (!settlement.success()) {
                    sendSettlementFailure(p, settlement);
                    return false;
                }
            } else if (!freePrice) {
                Result paid = e.pay(p.getUUID(), total, cause);
                if (!paid.success()) {
                    Msg.send(p, "shop.not_enough", "amount", e.format(total), "balance", e.format(have));
                    return false;
                }
            }
            return deliver.test(settlement);
        }

        // SELL server shop: the server buys from the player.
        if (!r.sellListed() || r.sellPrice == null) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        int buybackLeft = buybackLeft(r);
        boolean freePrice = pricePerBundle.signum() == 0;
        BigInteger requestedCost = ShopSaleMath.cost(pricePerBundle, r.per, requested);
        ShopSale provisional = new ShopSale(UUID.randomUUID(), ShopSource.SERVER, s.id, s.name, null, ShopTrade.saleType(ShopType.SELL),
                positions(s), r.key, r.item, r.per, requested, requested, cur.get().of(pricePerBundle),
                cur.get().of(requestedCost), p.getUUID(), false, cause);
        ShopSaleHandler handler = freePrice ? null : e.saleHandlerFor(provisional);
        int spendableItems = requested;
        if (handler != null) {
            Money max = ticket == null ? maxSpend(handler, provisional) : ticket.limit();
            if (max != null) {
                spendableItems = max.currency().id().equals(cur.get().id())
                        ? ShopSaleMath.affordableItems(max.amount(), pricePerBundle, r.per, requested) : 0;
            }
        }
        int carry = ShopStock.count(inv, r.item);
        int fill = partial ? Math.min(requested, Math.min(buybackLeft, Math.min(carry, spendableItems))) : requested;
        if (buybackLeft < fill) {
            Msg.send(p, "servershop.stock_limit", "item", itemName);
            return false;
        }
        if (spendableItems < fill) {
            Msg.send(p, "shop.not_buying");
            return false;
        }
        if (carry < fill) {
            Msg.send(p, "general.bad_amount", "input", fill);
            return false;
        }
        if (fill <= 0) {
            if (buybackLeft <= 0) Msg.send(p, "servershop.stock_limit", "item", itemName);
            else if (spendableItems <= 0) Msg.send(p, "shop.not_buying");
            else if (carry <= 0) Msg.send(p, "general.bad_amount", "input", requested);
            else Msg.send(p, "general.currency_unavailable");
            return false;
        }
        BigInteger costAmount = ShopSaleMath.cost(pricePerBundle, r.per, fill);
        if (pricePerBundle.signum() > 0 && costAmount.signum() == 0) {
            Msg.send(p, "shop.not_buying");
            return false;
        }
        Money total = cur.get().of(costAmount);
        if (ticket == null && !freePrice && !e.canDeposit(p.getUUID(), total).success()) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        ShopSale sale = new ShopSale(provisional.tradeId(), ShopSource.SERVER, s.id, s.name, null, ShopTrade.saleType(ShopType.SELL),
                positions(s), r.key, r.item, r.per, fill, requested, cur.get().of(pricePerBundle), total, p.getUUID(), false, cause);
        if (!firePre(p, sale)) return false;
        java.util.function.Predicate<ShopSaleSettlement> deliver = paid -> {
            p.containerMenu.broadcastChanges();
            if (buybackLeft != Integer.MAX_VALUE) {
                r.wanted = Math.max(0, r.wanted - fill);
                ServerShops.save(s);
            }
            int postStock = r.limited() ? r.stock : 0;
            if (freePrice) Msg.send(p, "shop.sold_free", "count", fill, "item", itemName);
            else Msg.send(p, "shop.sold", "count", fill, "item", itemName, "amount", e.format(total));
            if (Features.on(Features.API, Features.API_EVENTS)) {
                ShopEvents.notifyObservers(new ShopPurchaseEvent(p.getUUID(), null, "server:" + s.id, r.item, fill, total, false));
            }
            firePost(handler, sale, receipt(sale, cur.get(), paid, postStock, handler));
            ShopEvents.updated(s, ShopUpdatedEvent.Change.STOCK_CHANGED, r.key, null);
            return true;
        };
        if (ticket != null) {
            return ticket.submit(handler, sale, () -> buybackLeft(r) >= fill && ticket.take(
                    ShopStock.extract(inv, r.item, fill), sale, stacks -> ShopTrade.refund(p, stacks)),
                    paid -> ServerShops.get(s.id) == s && s.rows.get(r.key) == r
                            && ItemStack.isSameItemSameComponents(sale.item(), r.item)
                            && buybackLeft(r) >= fill && deliver.test(paid));
        }
        List<ItemStack> taken = ShopStock.extract(inv, r.item, fill);
        int got = taken.stream().mapToInt(ItemStack::getCount).sum();
        if (got < fill) {
            for (ItemStack st : taken) if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
            Msg.send(p, "general.bad_amount", "input", fill);
            return false;
        }
        ShopSaleSettlement settlement = null;
        if (handler != null) {
            settlement = settle(handler, sale);
            if (!settlement.success()) {
                for (ItemStack st : taken) if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
                sendSettlementFailure(p, settlement);
                return false;
            }
        } else if (!freePrice) {
            Result paid = e.deposit(p.getUUID(), total, cause);
            if (!paid.success()) {
                for (ItemStack st : taken) if (!p.getInventory().add(st) && !st.isEmpty()) p.drop(st, false);
                Msg.send(p, "general.currency_unavailable");
                return false;
            }
        }
        return deliver.test(settlement);
    }
}
