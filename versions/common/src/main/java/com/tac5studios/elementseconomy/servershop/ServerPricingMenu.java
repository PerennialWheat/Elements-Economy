package com.tac5studios.elementseconomy.servershop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.shop.ShopEvents;
import com.tac5studios.elementseconomy.ui.Button;
import com.tac5studios.elementseconomy.ui.Icons;
import com.tac5studios.elementseconomy.ui.Menu;
import com.tac5studios.elementseconomy.ui.TextInput;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * Staff pricing screen for one server shop row: buy price, sell price, bundle size,
 * stock limit + refill (stock limits on), buyback allowance, rank prices per side,
 * on/off and remove.
 */
public final class ServerPricingMenu extends Menu {

    private final ServerShop shop;
    private final ServerRow row;
    private final ServerEditMenu back;

    public ServerPricingMenu(ServerShop shop, ServerRow row, ServerEditMenu back) {
        super(3, row.item.getHoverName());
        this.shop = shop;
        this.row = row;
        this.back = back;
    }

    @Override
    protected void draw() {
        for (int i = 0; i < size(); i++) set(i, Button.display(Icons.filler()));
        Economy e = Economy.get();
        set(4, Button.display(row.item.copy()));
        Optional<Currency> cur = ServerShopTrade.currency(row);

        // Row 1: buy, sell, bundle, wanted (when the shop buys) and on/off, centered (4-5 buttons).
        List<Button> primary = new ArrayList<>();
        primary.add(priceButton(e, cur, Items.GOLD_INGOT, "shop_menu.buy_price", row.buyPrice,
                "menu.enter_buy_price", true));
        primary.add(priceButton(e, cur, Items.EMERALD, "shop_menu.sell_price", row.sellPrice,
                "menu.enter_sell_price", false));
        primary.add(Button.of(Icons.named(Items.CHEST, Msg.menu("shop_menu.per", "count", row.per),
                List.of(Msg.menu("shop_menu.per_hint"), Msg.menu("menu.click_change"))), (p, c) ->
                ask(p, Msg.menu("shop_menu.enter_per"), (who, text) -> {
                    Integer n = number(text);
                    if (n == null || n < 1 || n > 6400) {
                        Msg.send(who, "general.bad_amount", "input", text);
                        return;
                    }
                    row.per = n;
                })));
        if (row.hasSellPrice() || shop.effectiveType().hasSellSide()) {
            String wanted = row.unlimitedWanted() ? Msg.raw("menu.unlimited")
                    : String.valueOf(Math.max(0, row.wanted));
            primary.add(Button.of(Icons.named(Items.HOPPER, Msg.menu("menu.wanted", "count", wanted),
                    List.of(Msg.menu("shop_menu.wanted_hint"), Msg.menu("menu.click_change"))), (p, c) ->
                    ask(p, Msg.menu("shop_menu.enter_wanted"), (who, text) -> {
                        Integer n = wantedNumber(text);
                        if (n == null) {
                            Msg.send(who, "general.bad_amount", "input", text);
                            return;
                        }
                        row.wanted = n;
                    })));
        }
        primary.add(Button.of(Icons.named(row.enabled ? Items.LIME_DYE : Items.GRAY_DYE, Msg.menu(row.enabled ? "shop_menu.on" : "shop_menu.off")), (p, c) -> {
            if (!row.priced()) {
                Msg.send(p, "shop.no_price", "item", row.item.getHoverName().getString(), "shop", shop.name);
                return;
            }
            row.enabled = !row.enabled;
            ServerShops.save(shop);
            ShopEvents.updated(shop, com.tac5studios.elementsvault.event.ShopUpdatedEvent.Change.OFFER_CHANGED, row.key, p.getUUID());
            refresh();
        }));
        int[] primarySlots = centeredRowSlots(primary.size());
        for (int i = 0; i < primary.size(); i++) set(primarySlots[i], primary.get(i));

        // Row 2: optional stock/refill/rank controls centered between back (col 0) and remove (col 8).
        List<Button> extra = new ArrayList<>();
        if (Features.on(Features.SS_STOCK_LIMITS)) {
            List<Component> lore = new ArrayList<>();
            lore.add(row.limited() ? Msg.menu("servershop.menu_stock", "count", row.stock, "max", row.stockMax) : Msg.menu("menu.unlimited"));
            lore.add(Msg.menu("servershop.menu_stock_hint"));
            lore.add(Msg.menu("menu.click_change"));
            extra.add(Button.of(Icons.named(Items.BARREL, Msg.menu("servershop.menu_stock_limit"), lore), (p, c) ->
                    ask(p, Msg.menu("servershop.enter_stock"), (who, text) -> {
                        Integer n = number(text);
                        if (n == null || n < 0) {
                            Msg.send(who, "general.bad_amount", "input", text);
                            return;
                        }
                        row.stockMax = n;
                        row.stock = n;
                        row.lastRefill = System.currentTimeMillis();
                    })));
            extra.add(Button.of(Icons.named(Items.CLOCK, Msg.menu("servershop.menu_refill", "count", row.refillAmount, "minutes", row.refillMinutes),
                    List.of(Msg.menu("servershop.menu_refill_hint"), Msg.menu("menu.click_change"))), (p, c) ->
                    ask(p, Msg.menu("servershop.enter_refill"), (who, text) -> {
                        String[] parts = text.trim().split("\\s+");
                        Integer amount = parts.length == 2 ? number(parts[0]) : null;
                        Integer minutes = parts.length == 2 ? number(parts[1]) : null;
                        if (amount == null || minutes == null || amount < 0 || minutes < 0) {
                            Msg.send(who, "general.bad_amount", "input", text);
                            return;
                        }
                        row.refillAmount = amount;
                        row.refillMinutes = minutes;
                    })));
        }
        if (Features.on(Features.SS_RANK_PRICES)) {
            extra.add(rankButton(e, cur, "shop_menu.buy_rank", row.buyRankPrices, true));
            extra.add(rankButton(e, cur, "shop_menu.sell_rank", row.sellRankPrices, false));
        }
        int[] extraSlots = centeredExtraSlots(extra.size());
        for (int i = 0; i < extra.size(); i++) set(extraSlots[i], extra.get(i));

        set(18, Button.of(Icons.named(Items.ARROW, Msg.menu("shop_menu.back")), (p, c) -> back.open(p)));
        set(26, Button.of(Icons.named(Items.LAVA_BUCKET, Msg.menu("servershop.menu_remove")), (p, c) -> {
            shop.rows.remove(row.key);
            ServerShops.save(shop);
            ShopEvents.updated(shop, com.tac5studios.elementsvault.event.ShopUpdatedEvent.Change.OFFER_REMOVED, row.key, p.getUUID());
            back.open(p);
        }));
    }

    /** Row-1 slots centered in columns 1-7: 5 -> cols 2-6, 4 -> 1/3/5/7, 3 -> 2/4/6, 2 -> 3/5, 1 -> 4. */
    private static int[] centeredRowSlots(int count) {
        return switch (Math.max(1, Math.min(5, count))) {
            case 5 -> new int[]{11, 12, 13, 14, 15};
            case 4 -> new int[]{10, 12, 14, 16};
            case 3 -> new int[]{11, 13, 15};
            case 2 -> new int[]{12, 14};
            default -> new int[]{13};
        };
    }

    /** Row-2 slots centered in columns 1-7 between back (18) and remove (26). */
    private static int[] centeredExtraSlots(int count) {
        return switch (Math.max(0, Math.min(5, count))) {
            case 0 -> new int[0];
            case 5 -> new int[]{20, 21, 22, 23, 24};
            case 4 -> new int[]{19, 21, 23, 25};
            case 3 -> new int[]{20, 22, 24};
            case 2 -> new int[]{21, 23};
            default -> new int[]{22};
        };
    }

    private Button priceButton(Economy e, Optional<Currency> cur, Item item, String labelKey,
                               @Nullable BigInteger amount, String promptKey, boolean buySide) {
        String priceText = Msg.raw("menu.no_price");
        if (e != null && cur.isPresent() && amount != null) {
            if (amount.signum() > 0) priceText = e.format(cur.get().of(amount));
            else if (amount.signum() == 0 && Features.on(Features.ALLOW_FREE_PRICES)) priceText = Msg.raw("menu.free");
        }
        return Button.of(Icons.named(item, Msg.menu(labelKey),
                List.of(com.tac5studios.elementseconomy.util.Text.color(priceText).withStyle(s -> s.withItalic(false)),
                        Msg.menu("shop_menu.price_hint"))), (p, c) ->
                ask(p, Msg.menu(promptKey), (who, text) -> setPrice(who, buySide, text)));
    }

    private void setPrice(ServerPlayer who, boolean buySide, String raw) {
        String text = raw.trim();
        if (text.equals("-")) {
            if (buySide) row.buyPrice = null;
            else row.sellPrice = null;
            return;
        }
        Optional<Money> m = parse(text);
        if (m.isEmpty()) {
            Msg.send(who, "general.bad_amount", "input", text);
            return;
        }
        BigInteger amount = m.get().amount();
        if (amount.signum() < 0 || (amount.signum() == 0 && !Features.on(Features.ALLOW_FREE_PRICES))) {
            Msg.send(who, "general.bad_amount", "input", text);
            return;
        }
        BigInteger nextBuy = buySide ? amount : row.buyPrice;
        BigInteger nextSell = buySide ? row.sellPrice : amount;
        if (Features.on(Features.BLOCK_SELL_ABOVE_BUY) && nextBuy != null && nextSell != null
                && nextSell.compareTo(nextBuy) > 0) {
            Msg.send(who, "shop.sell_above_buy");
            return;
        }
        row.currency = m.get().currency().id().toString();
        if (buySide) row.buyPrice = amount;
        else row.sellPrice = amount;
        row.enabled = true;
    }

    private Button rankButton(Economy e, Optional<Currency> cur, String labelKey,
                              Map<String, BigInteger> ranks, boolean buySide) {
        List<Component> lore = new ArrayList<>();
        if (e != null && cur.isPresent()) {
            for (Map.Entry<String, BigInteger> rp : ranks.entrySet()) {
                lore.add(Component.literal(rp.getKey() + ": " + e.format(cur.get().of(rp.getValue()))));
            }
        }
        lore.add(Msg.menu("servershop.menu_rank_hint"));
        lore.add(Msg.menu("menu.click_change"));
        return Button.of(Icons.named(Items.EMERALD, Msg.menu(labelKey), lore), (p, c) ->
                ask(p, Msg.menu("servershop.enter_rank"), (who, text) -> {
                    String t = text.trim();
                    int sp = t.lastIndexOf(' ');
                    if (sp <= 0) {
                        Msg.send(who, "general.bad_amount", "input", text);
                        return;
                    }
                    String rank = t.substring(0, sp).trim().toLowerCase();
                    String amount = t.substring(sp + 1).trim();
                    if (amount.equals("-")) {
                        ranks.remove(rank);
                        return;
                    }
                    Optional<Money> m = parse(amount);
                    if (m.isEmpty() || !m.get().currency().id().toString().equals(row.currency)) {
                        Msg.send(who, "general.bad_amount", "input", text);
                        return;
                    }
                    BigInteger value = m.get().amount();
                    if (value.signum() < 0 || (value.signum() == 0 && !Features.on(Features.ALLOW_FREE_PRICES))) {
                        Msg.send(who, "general.bad_amount", "input", text);
                        return;
                    }
                    BigInteger baseBuy = buySide ? value : row.buyPrice;
                    BigInteger baseSell = buySide ? row.sellPrice : value;
                    if (Features.on(Features.BLOCK_SELL_ABOVE_BUY) && baseBuy != null && baseSell != null
                            && baseSell.compareTo(baseBuy) > 0) {
                        Msg.send(who, "shop.sell_above_buy");
                        return;
                    }
                    ranks.put(rank, value);
                }));
    }

    /** Prices are in the primary currency. */
    private static Optional<Money> parse(String text) {
        Economy e = Economy.get();
        if (e == null || e.primaryCurrency() == null) return Optional.empty();
        return e.parse(e.primaryCurrency(), text.trim());
    }

    private void ask(ServerPlayer p, Component title, BiConsumer<ServerPlayer, String> apply) {
        TextInput.ask(p, title, "", (who, text) -> {
            apply.accept(who, text);
            ServerShops.save(shop);
            ShopEvents.updated(shop, com.tac5studios.elementsvault.event.ShopUpdatedEvent.Change.OFFER_CHANGED, row.key, who.getUUID());
            open(who);
        }, this::open);
    }

    private static Integer number(String text) {
        try {
            return Integer.parseInt(text.trim().replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer wantedNumber(String text) {
        String t = text.trim();
        if (t.equals("-") || t.equalsIgnoreCase("unlimited") || t.equals("-1")) return ServerRow.UNLIMITED;
        Integer n = number(t);
        return n == null || n < 0 ? null : n;
    }
}
