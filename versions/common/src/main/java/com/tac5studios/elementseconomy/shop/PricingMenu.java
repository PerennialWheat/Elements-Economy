package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.ui.Button;
import com.tac5studios.elementseconomy.ui.Icons;
import com.tac5studios.elementseconomy.ui.Menu;
import com.tac5studios.elementseconomy.ui.TextInput;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Pricing screen for one row: buy price (customer pays), sell price (shop pays), bundle size,
 * daily limit or wanted amount, and the listing on/off switch. Prices are set in the server's
 * primary currency; enter {@code -} to clear a side.
 */
public final class PricingMenu extends Menu {

    private final Shop shop;
    private final ShopRow row;
    private final OwnerMenu back;

    public PricingMenu(Shop shop, ShopRow row, OwnerMenu back) {
        super(3, row.item.getHoverName());
        this.shop = shop;
        this.row = row;
        this.back = back;
    }

    @Override
    protected boolean stillValid(Player player) {
        return back.stillValid(player) && shop.rows.get(row.key) == row;
    }

    @Override
    protected void draw() {
        for (int i = 0; i < size(); i++) set(i, Button.display(Icons.filler()));
        Economy e = Economy.get();
        set(4, Button.display(row.item.copy()));
        Optional<Currency> cur = ShopTrade.currency(row);

        // Row 1: the pricing controls centered in the row (3-5 buttons).
        List<Button> controls = new ArrayList<>();
        controls.add(priceButton(e, cur, Items.GOLD_INGOT, "shop_menu.buy_price", row.buyPrice,
                "menu.enter_buy_price", true));
        controls.add(priceButton(e, cur, Items.EMERALD, "shop_menu.sell_price", row.sellPrice,
                "menu.enter_sell_price", false));

        // Bundle size
        controls.add(Button.of(Icons.named(Items.CHEST, Msg.menu("shop_menu.per", "count", row.per),
                List.of(Msg.menu("shop_menu.per_hint"), Msg.menu("menu.click_change"))), (p, c) ->
                ask(p, Msg.menu("shop_menu.enter_per"), (who, text) -> {
                    Integer n = number(text);
                    if (n == null || n < 1 || n > 6400) {
                        Msg.send(who, "general.bad_amount", "input", text);
                        return;
                    }
                    row.per = n;
                })));

        if (Features.on(Features.PS_DAILY_LIMITS)) {
            controls.add(Button.of(Icons.named(Items.CLOCK, Msg.menu("shop_menu.daily", "count", row.dailyLimit == 0 ? "-" : row.dailyLimit),
                    List.of(Msg.menu("shop_menu.daily_hint"), Msg.menu("menu.click_change"))), (p, c) ->
                    ask(p, Msg.menu("shop_menu.enter_daily"), (who, text) -> {
                        Integer n = number(text);
                        if (n == null || n < 0) {
                            Msg.send(who, "general.bad_amount", "input", text);
                            return;
                        }
                        row.dailyLimit = n;
                    })));
        }

        if (row.hasSellPrice() || shop.effectiveType().hasSellSide()) {
            String wanted = row.unlimitedWanted() ? Msg.raw("menu.unlimited")
                    : String.valueOf(Math.max(0, row.wanted));
            controls.add(Button.of(Icons.named(Items.HOPPER, Msg.menu("menu.wanted", "count", wanted),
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
        int[] slots = centeredSlots(controls.size());
        for (int i = 0; i < controls.size(); i++) set(slots[i], controls.get(i));

        // Row 2: back (left), on/off (center) and remove (right) are symmetric.
        set(18, Button.of(Icons.named(Items.ARROW, Msg.menu("shop_menu.back")), (p, c) -> back.open(p)));
        set(22, Button.of(Icons.named(row.enabled ? Items.LIME_DYE : Items.GRAY_DYE,
                Msg.menu(row.enabled ? "shop_menu.on" : "shop_menu.off")), (p, c) -> {
            if (!row.priced()) {
                Msg.send(p, "shop.no_price", "item", row.item.getHoverName().getString(), "shop", shop.name);
                return;
            }
            row.enabled = !row.enabled;
            Shops.save(shop);
            ShopEvents.updated(shop, com.tac5studios.elementsvault.event.ShopUpdatedEvent.Change.OFFER_CHANGED, row.key, p.getUUID());
            refresh();
        }));
        set(26, Button.of(Icons.named(Items.LAVA_BUCKET, Msg.menu("shop_menu.remove_row")), (p, c) -> {
            shop.rows.remove(row.key);
            Shops.save(shop);
            ShopEvents.updated(shop, com.tac5studios.elementsvault.event.ShopUpdatedEvent.Change.OFFER_REMOVED, row.key, p.getUUID());
            back.open(p);
        }));
    }

    /** Row-1 slots centered in columns 1-7: 5 -> cols 2-6, 4 -> 1/3/5/7, 3 -> 2/4/6, 2 -> 3/5, 1 -> 4. */
    private static int[] centeredSlots(int count) {
        return switch (Math.max(1, Math.min(5, count))) {
            case 5 -> new int[]{11, 12, 13, 14, 15};
            case 4 -> new int[]{10, 12, 14, 16};
            case 3 -> new int[]{11, 13, 15};
            case 2 -> new int[]{12, 14};
            default -> new int[]{13};
        };
    }

    private Button priceButton(Economy e, Optional<Currency> cur, net.minecraft.world.item.Item item,
                               String labelKey, @Nullable BigInteger amount, String promptKey, boolean buySide) {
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
        Economy e = Economy.get();
        if (e == null || e.primaryCurrency() == null) return;
        Currency pc = e.primaryCurrency();
        Optional<Money> m = e.parse(pc, text);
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
        row.currency = pc.id().toString();
        if (buySide) row.buyPrice = amount;
        else row.sellPrice = amount;
        if (!row.enabled) row.enabled = true; // pricing a new item puts it on sale
    }

    private void ask(ServerPlayer p, Component title, java.util.function.BiConsumer<ServerPlayer, String> apply) {
        TextInput.ask(p, title, "", (who, text) -> {
            if (!stillValid(who)) return;
            apply.accept(who, text.trim());
            Shops.save(shop);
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
        if (t.equals("-") || t.equalsIgnoreCase("unlimited") || t.equals("-1")) return ShopRow.UNLIMITED;
        Integer n = number(t);
        return n == null || n < 0 ? null : n;
    }
}
