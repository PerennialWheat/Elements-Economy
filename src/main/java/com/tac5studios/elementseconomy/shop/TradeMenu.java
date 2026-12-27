package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.config.ShopConfig;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.ui.Button;
import com.tac5studios.elementseconomy.ui.ConfirmMenu;
import com.tac5studios.elementseconomy.ui.Icons;
import com.tac5studios.elementseconomy.ui.TradeTable;
import com.tac5studios.elementseconomy.ui.PriceIcons;
import com.tac5studios.elementseconomy.ui.TextInput;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The customer screen of a player shop. Each row with both prices appears once per side,
 * keeping the locked layout: 1 stock/wanted, 2 item, 3 filler, 4-5 price, 6 filler,
 * 7 amount, 8 Buy/Sell, 9 filler.
 */
public final class TradeMenu extends TradeTable<TradeMenu.Entry> {

    /** One side of a row. */
    public record Entry(ShopRow row, ShopType side) {}

    private static final int[] AMOUNTS = {1, 8, 16, 64};

    private final Shop shop;
    private final Map<String, Integer> chosen = new HashMap<>();
    private String search = "";
    private int sort; // 0 name, 1 price low-high, 2 price high-low

    public TradeMenu(Shop shop) {
        super(Component.literal(shop.name), Layout.ROWS);
        this.shop = shop;
    }

    private static BigInteger priceOf(Entry e) {
        BigInteger p = e.side() == ShopType.BUY ? e.row().buyPrice : e.row().sellPrice;
        return p == null ? BigInteger.ZERO : p;
    }

    private static String chosenKey(Entry e) {
        return e.row().key + ":" + e.side().name();
    }

    @Override
    protected boolean stillValid(Player player) {
        return near(player, shop);
    }

    static boolean near(Player player, Shop shop) {
        int d = ShopConfig.USE_DISTANCE.get();
        //noinspection resource - the player's world is not ours to close
        return player.level().dimension().equals(shop.dimension)
                && player.blockPosition().distSqr(shop.pos()) <= (double) d * d
                && Shops.get(shop.id) == shop && ShopContainers.matches(player.level(), shop);
    }

    @Override
    protected Component emptyText() {
        return Msg.menu("shop_menu.empty");
    }

    @Override
    protected List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (ShopRow r : shop.rows.values()) {
            if (!search.isEmpty() && !r.item.getHoverName().getString().toLowerCase(Locale.ROOT).contains(search)) continue;
            if (r.buyListed()) out.add(new Entry(r, ShopType.BUY));
            if (r.sellListed()) out.add(new Entry(r, ShopType.SELL));
        }
        Comparator<Entry> byName = Comparator.comparing(e -> e.row().item.getHoverName().getString());
        Comparator<Entry> byPrice = Comparator.comparing(TradeMenu::priceOf).thenComparing(byName)
                .thenComparing(e -> e.side().ordinal());
        switch (sort) {
            case 1 -> out.sort(byPrice);
            case 2 -> out.sort(byPrice.reversed());
            default -> out.sort(byName.thenComparing(e -> e.side().ordinal()));
        }
        return out;
    }

    // ---------- one row ----------

    /** Most items this player can trade on this side right now. */
    private int maxItems(Entry e) {
        ServerLevel level = ShopTrade.level(viewer, shop);
        if (level == null) return 0;
        ShopRow r = e.row();
        if (e.side() == ShopType.BUY) {
            int n = ShopStock.available(level, shop, r);
            if (r.dailyLimit > 0 && Features.on(Features.PS_DAILY_LIMITS)) {
                n = Math.min(n, Math.max(0, r.dailyLimit - ShopDaily.used(shop, r, viewer.getUUID())));
            }
            return n;
        }
        int carry = ShopStock.count(ShopTrade.inventory(viewer), r.item);
        return Math.min(carry, canBuyMore(r));
    }

    /** SELL: how many more the shop takes (wanted, funds and room). Never shown as money. */
    private int canBuyMore(ShopRow r) {
        return ShopTrade.sellableItems(ShopTrade.level(viewer, shop), shop, r, viewer.getUUID(),
                (handler, sale) -> previewLimit(handler, sale, () -> ShopTrade.maxSpend(handler, sale)));
    }

    /** Chosen bundles, capped by what's possible (0 = none possible). */
    private int bundles(Entry e) {
        int max = maxItems(e) / e.row().per;
        if (max <= 0) return 0;
        int i = chosen.getOrDefault(chosenKey(e), 0);
        return Math.min(AMOUNTS[Math.max(0, Math.min(i, AMOUNTS.length - 1))], max);
    }

    @Override
    protected void drawEntry(Entry e, int row) {
        ShopRow r = e.row();
        ShopType side = e.side();
        BigInteger price = side == ShopType.BUY ? r.buyPrice : r.sellPrice;
        Economy eco = Economy.get();
        Optional<Currency> cur = ShopTrade.currency(r);
        if (eco == null || cur.isEmpty() || price == null) return;
        boolean tips = Features.on(Features.UI_TOOLTIPS);
        String owner = shop.admin ? Msg.raw("shop_menu.admin_owner") : shop.ownerName;
        ServerLevel level = ShopTrade.level(viewer, shop);
        int bundles = bundles(e);
        int items = bundles * r.per;
        Money each = cur.get().of(price);
        Money total = bundles > 0 ? each.multiply(bundles) : cur.get().zero();
        Money balance = preview(eco, cur.get(), true);

        // 1: stock / wanted
        List<Component> t1 = new ArrayList<>();
        ItemStack stock;
        if (side == ShopType.BUY) {
            int avail = level == null ? 0 : ShopStock.available(level, shop, r);
            if (shop.admin || avail == Integer.MAX_VALUE) {
                stock = Icons.named(Items.PAPER, Msg.menu("menu.unlimited"));
                stock.setCount(64);
            } else {
                stock = Icons.named(Items.PAPER, Msg.menu("menu.stock", "count", avail >= 64 ? "64+" : String.valueOf(avail)));
                stock.setCount(Math.max(1, Math.min(64, avail)));
            }
            if (tips && !shop.admin && shop.vault != null && Features.on(Features.STOCK_VAULTS)) t1.add(Msg.menu("menu.restocks"));
        } else {
            int more = canBuyMore(r);
            if (more >= Integer.MAX_VALUE) {
                stock = Icons.named(Items.HOPPER, Msg.menu("menu.unlimited"));
            } else {
                stock = more > 0
                        ? Icons.named(Items.HOPPER, Msg.menu("menu.wanted", "count", more))
                        : Icons.named(Items.BARRIER, Msg.menu("shop_menu.not_buying"));
            }
        }
        if (tips) Icons.addLore(stock, t1);
        set(row, 0, Button.display(stock));

        // 2: the item itself (its own tooltip + shop info)
        ItemStack item = r.item.copyWithCount(Math.max(1, Math.min(r.per, r.item.getMaxStackSize())));
        if (tips) {
            List<Component> t2 = new ArrayList<>();
            t2.add(Msg.menu("menu.owner", "shop", shop.name, "owner", owner));
            if (r.per > 1) t2.add(Msg.menu("shop_menu.per", "count", r.per));
            if (side == ShopType.SELL) t2.add(Msg.menu("menu.you_carry", "count", ShopStock.count(ShopTrade.inventory(viewer), r.item)));
            Icons.addLore(item, t2);
        }
        set(row, 1, Button.display(item));
        set(row, 2, Button.display(Icons.filler()));

        // 4-5: price per bundle
        boolean free = price.signum() == 0 && Features.on(Features.ALLOW_FREE_PRICES);
        String priceText = free ? Msg.raw("menu.free") : eco.format(each);
        List<ItemStack> priceIcons = free
                ? List.of(Icons.named(cur.get().icon().getItem(), Msg.menu("menu.free")))
                : PriceIcons.slots(each, 2);
        for (int i = 0; i < 2; i++) {
            ItemStack p = i < priceIcons.size() ? priceIcons.get(i) : Icons.filler();
            if (tips && i < priceIcons.size()) {
                List<Component> tp = new ArrayList<>();
                tp.add(Msg.menu("menu.price_each", "amount", priceText));
                int stack = r.item.getMaxStackSize();
                if (stack > 1 && stack >= r.per) {
                    tp.add(Msg.menu("menu.price_stack", "amount", free ? priceText : eco.format(each.multiply(stack / r.per))));
                }
                Icons.addLore(p, tp);
            }
            set(row, PriceIcons.column(i, priceIcons.size()), Button.display(p));
        }
        set(row, 5, Button.display(Icons.filler()));

        // External settlement may deduct tax. The menu only knows the gross price.
        boolean external = !free && eco.hasSaleHandler();
        String payoutLabel = external ? "shop_menu.gross" : "shop_menu.you_get";

        // 7: amount
        ItemStack amount = Icons.named(Items.CHEST, Msg.menu("menu.amount", "count", items));
        amount.setCount(Math.min(64, Math.max(bundles, 1)));
        if (tips) {
            Icons.addLore(amount, List.of(
                    Msg.menu(side == ShopType.BUY ? "shop_menu.cost" : payoutLabel, "amount", free ? priceText : eco.format(total)),
                    Msg.menu("menu.click_change")));
        }
        set(row, 6, Button.of(amount, (p, c) -> {
            String key = chosenKey(e);
            int i = chosen.getOrDefault(key, 0);
            i = c.isRight() ? (i + AMOUNTS.length - 1) % AMOUNTS.length : (i + 1) % AMOUNTS.length;
            chosen.put(key, i);
            refresh();
        }));

        // 8: Buy / Sell
        boolean possible = bundles > 0;
        ItemStack act;
        List<Component> t8 = new ArrayList<>();
        if (side == ShopType.BUY) {
            act = Icons.named(possible ? Items.LIME_CONCRETE : Items.GRAY_CONCRETE, Msg.menu("menu.buy"));
            t8.add(Msg.menu("shop_menu.buy_line", "count", items, "item", r.item.getHoverName().getString()));
            t8.add(Msg.menu("shop_menu.total", "amount", free ? priceText : eco.format(total)));
            t8.add(Msg.menu("menu.balance_now", "balance", label(eco, balance)));
            if (balance != null && balance.compareTo(total) >= 0) t8.add(Msg.menu("menu.balance_after", "balance", eco.format(balance.subtract(total))));
            else if (balance != null) t8.add(Msg.menu("menu.not_enough"));
        } else {
            act = Icons.named(possible ? Items.GOLD_BLOCK : Items.GRAY_CONCRETE, Msg.menu("menu.sell"));
            t8.add(Msg.menu("shop_menu.sell_line", "count", items, "item", r.item.getHoverName().getString()));
            t8.add(Msg.menu(payoutLabel, "amount", free ? priceText : eco.format(total)));
            t8.add(Msg.menu("menu.balance_now", "balance", label(eco, balance)));
            if (!external && balance != null) t8.add(Msg.menu("menu.balance_after", "balance", eco.format(balance.add(total))));
        }
        t8.add(Msg.menu("menu.click_confirm"));
        if (tips) Icons.addLore(act, t8);
        ItemStack expectedItem = r.item.copy();
        boolean admin = shop.admin;
        var ownerId = shop.owner;
        ShopTrade.Quote seen = ShopTrade.Quote.of(r, side); // the price shown above, checked again on Yes
        set(row, 7, Button.of(act, (p, c) -> {
            if (!possible) return;
            ItemStack preview = r.item.copyWithCount(Math.max(1, Math.min(64, items)));
            ConfirmMenu.ask(p, preview, t8.subList(0, t8.size() - 1), who -> {
                if (!near(who, shop) || admin != shop.admin || !ownerId.equals(shop.owner)) {
                    if (who.level().dimension().equals(shop.dimension) && !ShopContainers.matches(who.level(), shop)) {
                        Msg.send(who, "shop.closed", "shop", shop.name);
                    } else {
                        Msg.send(who, "shop.price_changed");
                    }
                    return;
                }
                ShopTrade.confirm(who, shop, r, bundles, seen, expectedItem, () -> open(who));
            }, this::open);
        }));
        set(row, 8, Button.display(Icons.filler()));
    }

    @Override
    protected void drawNav() {
        // Center the four extra controls around the page indicator: slots 47, 48 | 49 page | 50, 51.
        navButton(1, Button.of(Icons.named(Items.BARRIER, Msg.menu("menu.close")), (p, c) -> close()));
        if (Features.on(Features.UI_SORT)) {
            String[] names = {"A-Z", "Price ↑", "Price ↓"};
            navButton(2, Button.of(Icons.named(Items.HOPPER, Msg.menu("menu.sort", "sort", names[sort])), (p, c) -> {
                sort = (sort + 1) % 3;
                page = 0;
                refresh();
            }));
        }
        if (Features.on(Features.UI_SEARCH)) {
            if (search.isEmpty()) {
                navButton(3, Button.of(Icons.named(Items.NAME_TAG, Msg.menu("menu.search")), (p, c) ->
                        TextInput.ask(p, Msg.menu("menu.enter_search"), "", (who, text) -> {
                            search = text.toLowerCase(Locale.ROOT);
                            page = 0;
                            open(who);
                        }, this::open)));
            } else {
                navButton(3, Button.of(Icons.named(Items.RED_STAINED_GLASS_PANE, Msg.menu("shop_menu.clear_search", "text", search)), (p, c) -> {
                    search = "";
                    refresh();
                }));
            }
        }
        if (Features.on(Features.UI_BALANCE_BUTTON)) {
            Economy e = Economy.get();
            if (e != null && e.primaryCurrency() != null) {
                Currency cur = e.primaryCurrency();
                navButton(4, Button.display(Icons.named(cur.icon().getItem(),
                        Msg.menu("menu.balance", "balance", label(e, preview(e, cur, false))))));
            }
        }
    }
}
