package com.tac5studios.elementseconomy.servershop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.shop.ShopStock;
import com.tac5studios.elementseconomy.shop.ShopTrade;
import com.tac5studios.elementseconomy.shop.ShopType;
import com.tac5studios.elementseconomy.ui.Button;
import com.tac5studios.elementseconomy.ui.ConfirmMenu;
import com.tac5studios.elementseconomy.ui.Icons;
import com.tac5studios.elementseconomy.ui.TradeTable;
import com.tac5studios.elementseconomy.ui.PriceIcons;
import com.tac5studios.elementseconomy.ui.TextInput;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import net.minecraft.network.chat.Component;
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
 * Customer screen of a server shop. Each row with both prices appears once per side,
 * using the same locked layout as player shops.
 */
public final class ServerTradeMenu extends TradeTable<ServerTradeMenu.Entry> {

    /** One side of a row. */
    public record Entry(ServerRow row, ShopType side) {}

    private static final int[] AMOUNTS = {1, 8, 16, 64};

    private final ServerShop shop;
    private final Map<String, Integer> chosen = new HashMap<>();
    private String search = "";
    private int sort;

    public ServerTradeMenu(ServerShop shop) {
        super(Component.literal(shop.name), Layout.ROWS);
        this.shop = shop;
    }

    private static String chosenKey(Entry e) {
        return e.row().key + ":" + e.side().name();
    }

    private BigInteger priceOf(Entry e) {
        return ServerShopTrade.price(e.row(), viewer.getUUID(), e.side());
    }

    @Override
    protected Component emptyText() {
        return Msg.menu("shop_menu.empty");
    }

    @Override
    protected List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (ServerRow r : shop.rows.values()) {
            if (!search.isEmpty() && !r.item.getHoverName().getString().toLowerCase(Locale.ROOT).contains(search)) continue;
            if (r.buyListed()) out.add(new Entry(r, ShopType.BUY));
            if (r.sellListed()) out.add(new Entry(r, ShopType.SELL));
        }
        Comparator<Entry> byName = Comparator.comparing(e -> e.row().item.getHoverName().getString());
        Comparator<Entry> byPrice = Comparator.comparing(this::priceOf).thenComparing(byName)
                .thenComparing(e -> e.side().ordinal());
        switch (sort) {
            case 1 -> out.sort(byPrice);
            case 2 -> out.sort(byPrice.reversed());
            default -> out.sort(byName.thenComparing(e -> e.side().ordinal()));
        }
        return out;
    }

    private int bundles(Entry e) {
        ServerRow r = e.row();
        int max = e.side() == ShopType.BUY ? ServerShopTrade.stockLeft(r)
                : Math.min(ServerShopTrade.buybackLeft(r), ShopStock.count(ShopTrade.inventory(viewer), r.item));
        max = max / r.per;
        if (max <= 0) return 0;
        return Math.min(AMOUNTS[Math.min(chosen.getOrDefault(chosenKey(e), 0), AMOUNTS.length - 1)], max);
    }

    @Override
    protected void drawEntry(Entry e, int row) {
        ServerRow r = e.row();
        ShopType side = e.side();
        Economy eco = Economy.get();
        Optional<Currency> cur = ServerShopTrade.currency(r);
        if (eco == null || cur.isEmpty()) return;
        boolean tips = Features.on(Features.UI_TOOLTIPS);
        int bundles = bundles(e);
        ItemStack expectedItem = r.item.copy();
        int per = r.per;
        int items = bundles * per;
        Money each = cur.get().of(ServerShopTrade.price(r, viewer.getUUID(), side));
        Money total = bundles > 0 ? each.multiply(bundles) : cur.get().zero();
        Money balance = preview(eco, cur.get(), true);
        int left = side == ShopType.BUY ? ServerShopTrade.stockLeft(r) : ServerShopTrade.buybackLeft(r);

        // 1: stock / wanted
        ItemStack stock;
        if (left == Integer.MAX_VALUE) {
            stock = Icons.named(side == ShopType.BUY ? Items.PAPER : Items.HOPPER, Msg.menu("menu.unlimited"));
        } else if (left <= 0) {
            stock = Icons.named(Items.BARRIER, Msg.menu(side == ShopType.BUY ? "display.sold_out" : "shop_menu.not_buying"));
        } else {
            stock = Icons.named(side == ShopType.BUY ? Items.PAPER : Items.HOPPER,
                    Msg.menu(side == ShopType.BUY ? "menu.stock" : "menu.wanted", "count",
                            left >= 64 && side == ShopType.BUY ? "64+" : String.valueOf(left)));
            stock.setCount(Math.min(64, left));
        }
        set(row, 0, Button.display(stock));

        // 2: item
        ItemStack item = r.item.copyWithCount(Math.max(1, Math.min(r.per, r.item.getMaxStackSize())));
        if (tips) {
            List<Component> t2 = new ArrayList<>();
            t2.add(Msg.menu("servershop.menu_owner", "shop", shop.name));
            if (r.per > 1) t2.add(Msg.menu("shop_menu.per", "count", r.per));
            if (side == ShopType.SELL) t2.add(Msg.menu("menu.you_carry", "count", ShopStock.count(ShopTrade.inventory(viewer), r.item)));
            Icons.addLore(item, t2);
        }
        set(row, 1, Button.display(item));
        set(row, 2, Button.display(Icons.filler()));

        // 4-5: price
        boolean free = each.amount().signum() == 0 && Features.on(Features.ALLOW_FREE_PRICES);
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
                if (stack > 1 && stack >= r.per) tp.add(Msg.menu("menu.price_stack", "amount", free ? priceText : eco.format(each.multiply(stack / r.per))));
                if (ServerShopTrade.rankPriced(r, viewer.getUUID(), side)) tp.add(Msg.menu("menu.rank_price"));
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
            Icons.addLore(amount, List.of(Msg.menu(side == ShopType.BUY ? "shop_menu.cost" : payoutLabel, "amount", free ? priceText : eco.format(total)),
                    Msg.menu("menu.click_change")));
        }
        set(row, 6, Button.of(amount, (p, c) -> {
            String key = chosenKey(e);
            int i = chosen.getOrDefault(key, 0);
            chosen.put(key, c.isRight() ? (i + AMOUNTS.length - 1) % AMOUNTS.length : (i + 1) % AMOUNTS.length);
            refresh();
        }));

        // 8: Buy / Sell
        boolean possible = bundles > 0;
        List<Component> t8 = new ArrayList<>();
        ItemStack act;
        String itemName = r.item.getHoverName().getString();
        if (side == ShopType.BUY) {
            act = Icons.named(possible ? Items.LIME_CONCRETE : Items.GRAY_CONCRETE, Msg.menu("menu.buy"));
            t8.add(Msg.menu("shop_menu.buy_line", "count", items, "item", itemName));
            t8.add(Msg.menu("shop_menu.total", "amount", free ? priceText : eco.format(total)));
            t8.add(Msg.menu("menu.balance_now", "balance", label(eco, balance)));
            if (balance != null) t8.add(balance.compareTo(total) >= 0
                    ? Msg.menu("menu.balance_after", "balance", eco.format(balance.subtract(total)))
                    : Msg.menu("menu.not_enough"));
        } else {
            act = Icons.named(possible ? Items.GOLD_BLOCK : Items.GRAY_CONCRETE, Msg.menu("menu.sell"));
            t8.add(Msg.menu("shop_menu.sell_line", "count", items, "item", itemName));
            t8.add(Msg.menu(payoutLabel, "amount", free ? priceText : eco.format(total)));
            t8.add(Msg.menu("menu.balance_now", "balance", label(eco, balance)));
            if (!external && balance != null) t8.add(Msg.menu("menu.balance_after", "balance", eco.format(balance.add(total))));
        }
        t8.add(Msg.menu("menu.click_confirm"));
        if (tips) Icons.addLore(act, t8);
        set(row, 7, Button.of(act, (p, c) -> {
            if (!possible) return;
            ConfirmMenu.ask(p, r.item.copyWithCount(Math.max(1, Math.min(64, items))), t8.subList(0, t8.size() - 1), who -> {
                if (per != r.per || !each.amount().equals(ServerShopTrade.price(r, who.getUUID(), side))
                        || ServerShopTrade.currency(r).filter(cu -> cu.id().equals(each.currency().id())).isEmpty()) {
                    Msg.send(who, "shop.price_changed");
                    return;
                }
                ServerShopTrade.confirm(who, shop, r, bundles, side, each, expectedItem, () -> open(who));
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
