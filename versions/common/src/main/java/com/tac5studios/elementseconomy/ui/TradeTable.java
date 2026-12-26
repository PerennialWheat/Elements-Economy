package com.tac5studios.elementseconomy.ui;

import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.util.Players;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.shop.ShopSale;
import com.tac5studios.elementsvault.shop.ShopSaleHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.server.TickTask;

import java.util.HashMap;
import java.util.Map;

/** One optional read per currency per draw. A late reply cannot update a newer page or menu. */
public abstract class TradeTable<T> extends PagedMenu<T> {
    private record Offer(ShopSaleHandler handler, String key) {}
    private Map<Object, Money> previews = new HashMap<>();
    private int outstanding;
    private boolean applying;

    protected TradeTable(Component title, Layout layout) {
        super(title, layout);
    }

    @Override
    protected void draw() {
        if (!applying) {
            previews = new HashMap<>();
            outstanding = 0;
        }
        super.draw();
    }

    protected Money preview(Economy economy, Currency currency, boolean spendable) {
        var pageBalances = previews;
        if (pageBalances.containsKey(currency)) return pageBalances.get(currency);
        var player = viewer.getUUID();
        var stage = economy.previewBalance(player, currency);
        if (stage.isEmpty()) {
            return spendable ? economy.spendable(player, currency) : economy.balance(player, currency);
        }
        return request(economy, currency, null, stage.get().thenApply(currency::of));
    }

    protected Money previewLimit(ShopSaleHandler handler, ShopSale sale, java.util.function.Supplier<Money> fallback) {
        var key = new Offer(handler, sale.offerKey());
        if (previews.containsKey(key)) return previews.get(key);
        var stage = handler.previewMaxSpend(sale);
        if (stage.isEmpty()) return fallback.get();
        return request(Economy.get(), key, sale.total().currency().zero(), stage.get());
    }

    private Money request(Economy economy, Object key, Money pending, java.util.concurrent.CompletionStage<Money> stage) {
        var pageBalances = previews;
        pageBalances.put(key, pending);
        outstanding++;
        var server = Players.server(viewer);
        int tick = server.getTickCount();
        stage.whenComplete((value, failure) -> server.schedule(new TickTask(tick, () -> {
            if (pageBalances != previews || Economy.get() != economy) return;
            if (failure == null) pageBalances.put(key, value);
            if (--outstanding != 0) return;
            applying = true;
            try {
                refresh();
            } finally {
                applying = false;
            }
        })));
        return pending;
    }

    protected static String label(Economy economy, Money balance) {
        return balance == null ? "..." : economy.format(balance);
    }
}
