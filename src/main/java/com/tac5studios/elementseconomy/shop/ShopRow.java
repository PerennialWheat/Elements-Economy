package com.tac5studios.elementseconomy.shop;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementsvault.shop.ShopOffer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * One listing in a player shop: an item and up to two prices.
 * {@code buyPrice} is what a customer pays; {@code sellPrice} is what the shop pays.
 * Either side may be null, so a listing can be buy-only, sell-only or both.
 */
public final class ShopRow {

    public final String key;
    /** One of the item (count 1). Null when it can't be read (its mod was removed). */
    public ItemStack item;
    /** The saved item, kept as-is so nothing is lost if the item can't be read. */
    public JsonElement itemJson;
    public String currency = "";      // currency id, empty = not priced yet
    /** Customer pays this per bundle; null = the shop doesn't sell this. */
    @Nullable
    public BigInteger buyPrice;
    /** Shop pays this per bundle; null = the shop doesn't buy this. */
    @Nullable
    public BigInteger sellPrice;
    public int per = 1;
    public int dailyLimit;       // per player per day, 0 = none
    public boolean enabled;
    /** SELL/BOTH: how many more the shop accepts; {@link #UNLIMITED} for no cap. */
    public int wanted = UNLIMITED;

    public static final int UNLIMITED = ShopOffer.UNLIMITED;

    public ShopRow(String key) {
        this.key = key;
    }

    public boolean unlimitedWanted() {
        return wanted == UNLIMITED || wanted < 0;
    }

    /** How many more the shop will buy, or {@link #UNLIMITED} when there is no cap. */
    public int wantedLeft() {
        return unlimitedWanted() ? UNLIMITED : Math.max(0, wanted);
    }

    public boolean hasBuyPrice() {
        return buyPrice != null;
    }

    public boolean hasSellPrice() {
        return sellPrice != null;
    }

    public boolean buyPriced() {
        return currency != null && !currency.isEmpty() && usable(buyPrice);
    }

    public boolean sellPriced() {
        return currency != null && !currency.isEmpty() && usable(sellPrice);
    }

    private static boolean usable(BigInteger price) {
        if (price == null) return false;
        return price.signum() > 0 || (price.signum() == 0 && Features.on(Features.ALLOW_FREE_PRICES));
    }

    public boolean priced() {
        return buyPriced() || sellPriced();
    }

    /** Customers can buy from this row. */
    public boolean buyListed() {
        return enabled && buyPriced() && item != null && !item.isEmpty();
    }

    /** Customers can sell to this row. */
    public boolean sellListed() {
        return enabled && sellPriced() && item != null && !item.isEmpty();
    }

    /** Visible to buyers/sellers on at least one side. */
    public boolean listed() {
        return buyListed() || sellListed();
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.add("item", itemJson);
        o.addProperty("currency", currency == null ? "" : currency);
        if (buyPrice != null) o.addProperty("buy_price", buyPrice.toString());
        if (sellPrice != null) o.addProperty("sell_price", sellPrice.toString());
        o.addProperty("per", per);
        o.addProperty("daily_limit", dailyLimit);
        o.addProperty("enabled", enabled);
        o.addProperty("wanted", wanted);
        return o;
    }

    static ShopRow fromJson(String key, JsonObject o, ShopType shopType) {
        ShopRow r = new ShopRow(key);
        r.itemJson = o.get("item");
        r.currency = o.has("currency") ? o.get("currency").getAsString() : "";
        if (o.has("buy_price") || o.has("sell_price")) {
            r.buyPrice = bigOrNull(o, "buy_price");
            r.sellPrice = bigOrNull(o, "sell_price");
        } else if (o.has("price")) {
            BigInteger old = bigOrNull(o, "price");
            if (old != null && old.signum() > 0) {
                if (shopType == ShopType.SELL) r.sellPrice = old;
                else r.buyPrice = old;
            }
        }
        r.per = o.has("per") ? Math.max(1, o.get("per").getAsInt()) : 1;
        r.dailyLimit = o.has("daily_limit") ? o.get("daily_limit").getAsInt() : 0;
        r.enabled = o.has("enabled") && o.get("enabled").getAsBoolean();
        r.wanted = o.has("wanted") ? o.get("wanted").getAsInt() : UNLIMITED;
        return r;
    }

    @Nullable
    private static BigInteger bigOrNull(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) return null;
        try {
            return new BigInteger(o.get(key).getAsString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
