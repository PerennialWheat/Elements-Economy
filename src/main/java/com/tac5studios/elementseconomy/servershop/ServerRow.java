package com.tac5studios.elementseconomy.servershop;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.shop.ShopType;
import com.tac5studios.elementsvault.shop.ShopOffer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One listing in a server shop. Unlimited by default.
 * With stock limits on (server owner's choice): {@code stock} is the stock left for the buy side,
 * topped up by {@code refillAmount} every {@code refillMinutes} up to {@code stockMax}.
 * {@code wanted} is the separate buyback allowance for the sell side.
 * With rank prices on: a price per Nexus rank overrides the side's normal price.
 */
public final class ServerRow {

    public final String key;
    public ItemStack item;
    public JsonElement itemJson;
    public String currency = "";
    /** Customer pays this per bundle; null = the shop doesn't sell this. */
    @Nullable
    public BigInteger buyPrice;
    /** Shop pays this per bundle; null = the shop doesn't buy this. */
    @Nullable
    public BigInteger sellPrice;
    public int per = 1;
    public boolean enabled;
    public int stockMax;       // 0 = unlimited
    public int stock;
    public int refillAmount;
    public int refillMinutes;
    public long lastRefill;
    /** Buyback allowance for the sell side; {@link #UNLIMITED} for no cap. */
    public int wanted = UNLIMITED;
    public final Map<String, BigInteger> buyRankPrices = new LinkedHashMap<>();
    public final Map<String, BigInteger> sellRankPrices = new LinkedHashMap<>();

    public static final int UNLIMITED = ShopOffer.UNLIMITED;

    public ServerRow(String key) {
        this.key = key;
    }

    public boolean unlimitedWanted() {
        return wanted == UNLIMITED || wanted < 0;
    }

    /** How many more the server will buy, or {@link #UNLIMITED} when there is no cap. */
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
        return !currency.isEmpty() && usable(buyPrice);
    }

    public boolean sellPriced() {
        return !currency.isEmpty() && usable(sellPrice);
    }

    private static boolean usable(BigInteger price) {
        if (price == null) return false;
        return price.signum() > 0 || (price.signum() == 0 && Features.on(Features.ALLOW_FREE_PRICES));
    }

    public boolean priced() {
        return buyPriced() || sellPriced();
    }

    public boolean buyListed() {
        return enabled && buyPriced() && item != null && !item.isEmpty();
    }

    public boolean sellListed() {
        return enabled && sellPriced() && item != null && !item.isEmpty();
    }

    public boolean listed() {
        return buyListed() || sellListed();
    }

    public boolean limited() {
        return stockMax > 0;
    }

    JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.add("item", itemJson);
        o.addProperty("currency", currency);
        if (buyPrice != null) o.addProperty("buy_price", buyPrice.toString());
        if (sellPrice != null) o.addProperty("sell_price", sellPrice.toString());
        o.addProperty("per", per);
        o.addProperty("enabled", enabled);
        o.addProperty("stock_max", stockMax);
        o.addProperty("stock", stock);
        o.addProperty("refill_amount", refillAmount);
        o.addProperty("refill_minutes", refillMinutes);
        o.addProperty("last_refill", lastRefill);
        o.addProperty("wanted", wanted);
        JsonObject br = new JsonObject();
        buyRankPrices.forEach((k, v) -> br.addProperty(k, v.toString()));
        o.add("buy_rank_prices", br);
        JsonObject sr = new JsonObject();
        sellRankPrices.forEach((k, v) -> sr.addProperty(k, v.toString()));
        o.add("sell_rank_prices", sr);
        return o;
    }

    static ServerRow fromJson(String key, JsonObject o, ShopType shopType) {
        ServerRow r = new ServerRow(key);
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
        r.enabled = o.has("enabled") && o.get("enabled").getAsBoolean();
        r.stockMax = o.has("stock_max") ? o.get("stock_max").getAsInt() : 0;
        r.stock = o.has("stock") ? o.get("stock").getAsInt() : 0;
        r.refillAmount = o.has("refill_amount") ? o.get("refill_amount").getAsInt() : 0;
        r.refillMinutes = o.has("refill_minutes") ? o.get("refill_minutes").getAsInt() : 0;
        r.lastRefill = o.has("last_refill") ? o.get("last_refill").getAsLong() : 0;
        if (o.has("wanted")) {
            r.wanted = o.get("wanted").getAsInt();
        } else if (shopType == ShopType.SELL && o.has("stock")) {
            r.wanted = Math.max(0, r.stock);
        }
        if (o.has("buy_rank_prices") || o.has("sell_rank_prices")) {
            readRanks(o.has("buy_rank_prices") ? o.getAsJsonObject("buy_rank_prices") : null, r.buyRankPrices);
            readRanks(o.has("sell_rank_prices") ? o.getAsJsonObject("sell_rank_prices") : null, r.sellRankPrices);
        } else if (o.has("rank_prices")) {
            readRanks(o.getAsJsonObject("rank_prices"), shopType == ShopType.SELL ? r.sellRankPrices : r.buyRankPrices);
        }
        return r;
    }

    private static void readRanks(@Nullable JsonObject o, Map<String, BigInteger> into) {
        if (o == null) return;
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            try {
                into.put(e.getKey(), new BigInteger(e.getValue().getAsString()));
            } catch (NumberFormatException ignored) {
                // skip a broken price
            }
        }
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
