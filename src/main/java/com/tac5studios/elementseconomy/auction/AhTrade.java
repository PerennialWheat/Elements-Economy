package com.tac5studios.elementseconomy.auction;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.config.AuctionConfig;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.integration.NexusHook;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.perms.Perm;
import com.tac5studios.elementseconomy.shop.ShopStock;
import com.tac5studios.elementseconomy.shop.ShopTrade;
import com.tac5studios.elementseconomy.storage.ItemData;
import com.tac5studios.elementseconomy.storage.TransactionLog;
import com.tac5studios.elementsvault.Cause;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.Result;
import com.tac5studios.elementsvault.event.AuctionListedEvent;
import com.tac5studios.elementsvault.event.AuctionSoldEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.NeoForge;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Player actions in the auction house. Every step is checked before money or items move. */
public final class AhTrade {

    private AhTrade() {}

    // ---------- rules ----------

    public static boolean blacklisted(ItemStack stack) {
        if (!Features.on(Features.AUCTION, Features.AH_BLACKLIST)) return false;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (String entry : AuctionConfig.BLACKLIST.get()) {
            String e = entry.trim();
            if (e.startsWith("#")) {
                ResourceLocation tag = ResourceLocation.tryParse(e.substring(1));
                if (tag != null && stack.is(TagKey.create(Registries.ITEM, tag))) return true;
            } else if (e.equals(id.toString())) {
                return true;
            }
        }
        return false;
    }

    /** Listings this player may have at once, or -1 for no limit. */
    public static int limit(ServerPlayer p) {
        if (Perm.has(p, Perm.AH_NO_LIMIT)) return -1;
        int fromPerms = Perm.limit(p, Perm.AH_LIMIT);
        if (fromPerms >= 0) return fromPerms;
        if (Features.on(Features.AUCTION, Features.AH_RANK_LIMITS)) {
            Optional<String> rank = NexusHook.rankOf(p.getUUID());
            if (rank.isPresent()) {
                for (String line : AuctionConfig.RANK_LIMITS.get()) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && line.substring(0, eq).trim().equalsIgnoreCase(rank.get())) {
                        try {
                            return Integer.parseInt(line.substring(eq + 1).trim());
                        } catch (NumberFormatException ignored) {
                            // bad line
                        }
                    }
                }
            }
        }
        return AuctionConfig.DEFAULT_LIMIT.get();
    }

    private static String fmt(Economy e, Currency c, BigInteger amount) {
        return e.format(c.of(amount));
    }

    // ---------- list ----------

    /**
     * Lists the stack the player holds. The item only leaves their hand once every check passed.
     * @param price buy now: per item; auction: starting bid
     */
    public static boolean list(ServerPlayer p, ItemStack expected, boolean auction, BigInteger price, int hours) {
        if (AuctionPayments.blocked(p)) return false;
        Economy e = Economy.get();
        if (e == null || e.primaryCurrency() == null) {
            Msg.send(p, "general.currency_unavailable");
            return false;
        }
        ItemStack hand = p.getMainHandItem();
        if (hand.isEmpty() || !ItemStack.isSameItemSameComponents(hand, expected) || hand.getCount() != expected.getCount()) {
            Msg.send(p, "ah.hold_item");
            return false;
        }
        if (blacklisted(hand)) {
            Msg.send(p, "ah.blacklisted");
            return false;
        }
        int limit = limit(p);
        int active = Auctions.activeCount(p.getUUID());
        if (limit >= 0 && active >= limit) {
            Msg.send(p, "ah.limit", "count", active, "limit", limit);
            return false;
        }
        if (price.signum() <= 0) {
            Msg.send(p, "general.bad_amount", "input", price);
            return false;
        }
        Currency cur = e.primaryCurrency();
        int qty = hand.getCount();

        Listing l = new Listing(Auctions.newId(), p.getUUID(), p.getGameProfile().getName(), auction);
        l.item = hand.copyWithCount(1);
        l.quantity = qty;
        l.left = qty;
        l.currency = cur.id().toString();
        l.price = price;
        l.created = System.currentTimeMillis();
        l.ends = l.created + hours * 3_600_000L;
        l.itemJson = ItemData.write(l.item, Auctions.registries());
        ItemStack decoded = ItemData.read(l.itemJson, Auctions.registries());
        if (decoded == null || !ItemStack.matches(decoded, l.item)) {
            Msg.send(p, "ah.item_unreadable");
            return false;
        }
        JsonObject row = new JsonObject();
        row.addProperty("listing", l.id);
        row.add("deposit", l.toJson());
        AuctionPayments.inventory(p, "list", row, () -> {
            // The player may have swapped slots or changed the stack while intent was written.
            if (!ItemStack.matches(p.getMainHandItem(), l.item.copyWithCount(qty))) {
                Msg.send(p, "ah.hold_item");
                return 0;
            }
            p.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            Auctions.add(l);
            return 1;
        }, moved -> {
            if (moved == 0) return;
            if (AuctionPayments.online(p)) Msg.send(p, "ah.listed", "count", qty, "item", l.item.getHoverName().getString(), "amount", fmt(e, cur, price));
            TransactionLog.add("AH_LIST", l.sellerName + " listed " + qty + "x " + l.item.getHoverName().getString()
                    + (auction ? " (auction from " : " (") + fmt(e, cur, price) + (auction ? ")" : " each)") + " listing " + l.id);
            if (Features.on(Features.API, Features.API_EVENTS)) {
                NeoForge.EVENT_BUS.post(new AuctionListedEvent(p.getUUID(), l.id, l.item.copyWithCount(qty), cur.of(price), auction));
            }
        });
        return true;
    }

    // ---------- buy now ----------

    /** Buys the whole listing (amounts are fixed in the auction house). */
    public static boolean buy(ServerPlayer p, Listing l) {
        return buy(p, l, () -> {});
    }

    static boolean buy(ServerPlayer p, Listing l, Runnable refresh) {
        if (AuctionPayments.blocked(p)) return false;
        if (!Perm.has(p, Perm.AH_BUY)) {
            Msg.send(p, "general.no_permission");
            return false;
        }
        int count = l.left;
        Economy e = Economy.get();
        Optional<Currency> cur = Auctions.currency(l);
        if (e == null || cur.isEmpty() || !l.openAt(System.currentTimeMillis()) || l.auction || l.item == null) {
            Msg.send(p, "ah.gone");
            return false;
        }
        if (l.seller.equals(p.getUUID())) {
            Msg.send(p, "ah.own");
            return false;
        }
        if (count <= 0 || count > l.left) {
            Msg.send(p, "ah.gone");
            return false;
        }
        BigInteger total = l.price.multiply(BigInteger.valueOf(count));
        if (ShopStock.room(ShopTrade.inventory(p), l.item, count) < count) {
            Msg.send(p, "shop.no_room");
            return false;
        }
        if (e.supportsEscrow(cur.get())) {
            AuctionPayments.submit(p, l, cur.get().of(total), "buy", () -> bought(p, l, count, total, e, cur, true))
                    .thenRun(refresh);
            return true;
        }
        Money have = e.spendable(p.getUUID(), cur.get());
        if (have.amount().compareTo(total) < 0) {
            Msg.send(p, "shop.not_enough", "amount", fmt(e, cur.get(), total), "balance", e.format(have));
            return false;
        }
        Result paid = e.pay(p.getUUID(), cur.get().of(total), Cause.auction(l.id, p.getUUID()));
        if (!paid.success()) {
            Msg.send(p, "shop.not_enough", "amount", fmt(e, cur.get(), total), "balance", e.format(have));
            return false;
        }
        bought(p, l, count, total, e, cur, false);
        return true;
    }

    private static void bought(ServerPlayer p, Listing l, int count, BigInteger total, Economy e, Optional<Currency> cur, boolean escrow) {
        int left = count;
        if (!AuctionPayments.online(p) || ShopStock.room(ShopTrade.inventory(p), l.item, count) < count) {
            CollectionBox.addItems(p.getUUID(), l.item, count, Auctions.registries());
            left = 0;
        }
        boolean direct = left > 0;
        while (left > 0) {
            int n = Math.min(left, l.item.getMaxStackSize());
            ItemStack st = l.item.copyWithCount(n);
            boolean added = p.getInventory().add(st);
            if (!st.isEmpty()) {
                if (escrow) CollectionBox.addItems(p.getUUID(), st, st.getCount(), Auctions.registries());
                else if (!added) p.drop(st, false);
            }
            left -= n;
        }
        if (escrow && direct) Auctions.saveInventory(p);
        p.containerMenu.broadcastChanges();

        l.left -= count;
        CollectionBox.addMoney(l.seller, l.currency, Auctions.afterTax(l, total));
        if (l.left <= 0) {
            l.status = Listing.Status.SOLD;
            l.closed = System.currentTimeMillis();
        }
        Auctions.save(l);

        String itemName = l.item.getHoverName().getString();
        String amount = fmt(e, cur.get(), total);
        Msg.send(p, "ah.bought", "count", count, "item", itemName, "amount", amount);
        if (Features.on(Features.AH_SALE_ALERTS)) {
            Auctions.tell(l.seller, "ah.sold", "player", p.getGameProfile().getName(), "count", count, "item", itemName, "amount", amount);
        }
        if (Features.on(Features.API, Features.API_EVENTS)) {
            NeoForge.EVENT_BUS.post(new AuctionSoldEvent(l.seller, p.getUUID(), l.id, l.item.copyWithCount(count), cur.get().of(total)));
        }
    }

    // ---------- bid ----------

    public static boolean bid(ServerPlayer p, Listing l, BigInteger amount) {
        return bid(p, l, amount, () -> {});
    }

    static boolean bid(ServerPlayer p, Listing l, BigInteger amount, Runnable refresh) {
        if (AuctionPayments.blocked(p)) return false;
        if (!Perm.has(p, Perm.AH_BID)) {
            Msg.send(p, "general.no_permission");
            return false;
        }
        Economy e = Economy.get();
        Optional<Currency> cur = Auctions.currency(l);
        if (e == null || cur.isEmpty() || !l.openAt(System.currentTimeMillis()) || !l.auction || l.item == null) {
            Msg.send(p, "ah.gone");
            return false;
        }
        if (l.seller.equals(p.getUUID())) {
            Msg.send(p, "ah.own");
            return false;
        }
        BigInteger min = Auctions.minBid(l);
        if (amount.compareTo(min) < 0) {
            Msg.send(p, "ah.bid_low", "amount", fmt(e, cur.get(), min));
            return false;
        }
        if (e.supportsEscrow(cur.get())) {
            AuctionPayments.submit(p, l, cur.get().of(amount), "bid", () -> bidPaid(p, l, amount, e, cur))
                    .thenRun(refresh);
            return true;
        }
        Result paid = e.pay(p.getUUID(), cur.get().of(amount), Cause.auction(l.id, p.getUUID()).withReason("bid"));
        if (!paid.success()) {
            Msg.send(p, "pay.not_enough", "balance", e.format(e.spendable(p.getUUID(), cur.get())));
            return false;
        }
        bidPaid(p, l, amount, e, cur);
        return true;
    }

    private static void bidPaid(ServerPlayer p, Listing l, BigInteger amount, Economy e, Optional<Currency> cur) {
        Auctions.refundTopBid(l, !p.getUUID().equals(l.topBidder));
        l.topBid = amount;
        l.topBidder = p.getUUID();
        l.bids++;
        Auctions.save(l);
        Msg.send(p, "ah.bid", "amount", fmt(e, cur.get(), amount), "item", l.item.getHoverName().getString());
        if (Features.on(Features.AH_SALE_ALERTS)) {
            Auctions.tell(l.seller, "ah.bid_alert", "player", p.getGameProfile().getName(),
                    "item", l.item.getHoverName().getString(), "amount", fmt(e, cur.get(), amount));
        }
    }

    // ---------- cancel / remove ----------

    /** Seller cancels: items go back to their collection box. Auctions with bids can't be cancelled. */
    public static boolean cancel(ServerPlayer p, Listing l) {
        if (AuctionPayments.blocked(p)) return false;
        if (!l.openAt(System.currentTimeMillis()) || !l.seller.equals(p.getUUID())) {
            Msg.send(p, "ah.gone");
            return false;
        }
        if (l.item == null) {
            Msg.send(p, "ah.item_unreadable");
            return false;
        }
        if (l.auction && l.bids > 0) {
            Msg.send(p, "ah.cancel_has_bids");
            return false;
        }
        close(l);
        Msg.send(p, "ah.cancelled");
        return true;
    }

    /** Staff removes any listing: the top bid is refunded and the items go back to the seller. */
    public static boolean adminRemove(ServerPlayer staff, Listing l) {
        if (AuctionPayments.blocked(staff)) return false;
        if (!l.active()) {
            Msg.send(staff, "ah.gone");
            return false;
        }
        if (l.item == null) {
            Msg.send(staff, "ah.item_unreadable");
            return false;
        }
        AuctionPayments.close(l, staff, () -> removed(staff, l));
        return true;
    }

    private static void removed(ServerPlayer staff, Listing l) {
        Auctions.refundTopBid(l, false);
        l.topBidder = null;
        l.topBid = BigInteger.ZERO;
        close(l);
        Msg.send(staff, "ah.removed", "player", l.sellerName);
        TransactionLog.add("AH_REMOVE", staff.getGameProfile().getName() + " removed listing " + l.id + " by " + l.sellerName);
    }

    private static void close(Listing l) {
        if (l.left > 0 && l.item != null) CollectionBox.addItems(l.seller, l.item, l.left, Auctions.registries());
        l.left = 0;
        l.status = Listing.Status.CANCELLED;
        l.closed = System.currentTimeMillis();
        Auctions.save(l);
    }

    // ---------- collect ----------

    /** Pays out money and hands over items that fit. Returns how many things were collected. */
    static void collect(ServerPlayer p, Money money, String currency, int others, Runnable refresh) {
        AuctionPayments.submit(p, null, money, "collect", () -> {
            CollectionBox.takeMoney(p.getUUID(), currency, money.amount());
            if (AuctionPayments.online(p)) {
                Msg.send(p, "ah.collected", "count", others + 1);
                refresh.run();
            }
        });
    }

    public static int collectAll(ServerPlayer p) {
        return collectAll(p, () -> {});
    }

    static int collectAll(ServerPlayer p, Runnable refresh) {
        if (AuctionPayments.blocked(p)) return -1;
        var items = CollectionBox.items(p.getUUID(), Auctions.registries());
        if (items.stream().noneMatch(st -> !st.isEmpty())) return collectMoney(p, 0, refresh);
        withdraw(p, -1, items, refresh);
        return -1;
    }

    // A negative index means take all stacks that fit, in reverse box order.
    static void withdraw(ServerPlayer p, int index, List<ItemStack> items, Runnable refresh) {
        JsonObject row = new JsonObject();
        row.addProperty("index", index);
        row.add("boxBefore", CollectionBox.snapshotItems(p.getUUID()));
        AuctionPayments.inventory(p, "withdraw", row, () -> {
            var taken = new com.google.gson.JsonArray();
            var inventory = ShopTrade.inventory(p);
            int moved = 0;
            for (int i = items.size() - 1; i >= 0; i--) {
                if (index >= 0 && i != index) continue;
                ItemStack st = items.get(i);
                if (st.isEmpty() || ShopStock.room(inventory, st, st.getCount()) < st.getCount()) continue;
                if (!ShopStock.insert(inventory, st, false).isEmpty())
                    throw new IllegalStateException("Incomplete auction withdrawal");
                taken.add(i);
                moved++;
            }
            if (moved > 0) CollectionBox.removeTaken(p.getUUID(), row.getAsJsonArray("boxBefore"), taken);
            row.add("indices", taken);
            return moved;
        }, moved -> {
            if (!AuctionPayments.online(p) || !p.isAlive()) return;
            if (index < 0) {
                int n = collectMoney(p, moved, refresh);
                if (n >= 0) Msg.send(p, n > 0 ? "ah.collected" : "ah.nothing", "count", n);
            } else if (moved == 0) Msg.send(p, "shop.no_room");
            refresh.run();
        });
    }

    private static int collectMoney(ServerPlayer p, int n, Runnable refresh) {
        Money escrow = null;
        String currency = null;
        Economy e = Economy.get();
        if (e != null) {
            for (Map.Entry<String, BigInteger> m : CollectionBox.money(p.getUUID()).entrySet()) {
                ResourceLocation id = ResourceLocation.tryParse(m.getKey());
                Optional<Currency> cur = id == null ? Optional.empty() : e.currency(id);
                if (cur.isEmpty()) continue;
                BigInteger pay = Economy.payable(cur.get(), m.getValue());
                if (pay.signum() <= 0) continue;
                if (e.supportsEscrow(cur.get())) {
                    if (escrow == null) {
                        escrow = cur.get().of(pay);
                        currency = m.getKey();
                    }
                    continue;
                }
                Result r = e.deposit(p.getUUID(), cur.get().of(pay), Cause.command("/ah collect", p.getUUID()));
                if (r.success()) {
                    CollectionBox.takeMoney(p.getUUID(), m.getKey(), pay);
                    n++;
                }
            }
        }
        if (escrow != null) {
            collect(p, escrow, currency, n, refresh);
            return -1;
        }
        return n;
    }
}
