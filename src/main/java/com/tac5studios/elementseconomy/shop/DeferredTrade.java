package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.shop.ShopSale;
import com.tac5studios.elementsvault.shop.ShopSaleHandler;
import com.tac5studios.elementsvault.shop.ShopSaleSettlement;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Server-thread ownership from confirmation through delivery. Never trust a displayed balance. */
public final class DeferredTrade {
    private static final Set<UUID> CUSTOMERS = new HashSet<>();
    private static final Set<String> SHOPS = new HashSet<>();
    private final ServerPlayer player;
    private final ShopSale requested;
    private final ShopSaleHandler.Deferred provider;
    private final BooleanSupplier valid;
    private final Runnable reopen;
    private boolean submitted;
    private boolean finished;
    private boolean reserved;
    private Money limit;
    private List<ItemStack> escrow = List.of();

    public List<ItemStack> stacks() {
        return escrow;
    }

    public boolean take(List<ItemStack> taken, ShopSale sale,
                        Consumer<List<ItemStack>> restore) {
        var expected = sale.item();
        if (taken.stream().mapToInt(ItemStack::getCount).sum() != sale.quantity()
                || taken.stream().anyMatch(stack -> !ItemStack.isSameItemSameComponents(stack, expected))) {
            restore.accept(taken);
            return false;
        }
        escrow = taken;
        return true;
    }

    private DeferredTrade(ServerPlayer player, ShopSale requested, ShopSaleHandler.Deferred provider,
                          BooleanSupplier valid, Runnable reopen) {
        this.player = player;
        this.requested = requested;
        this.provider = provider;
        this.valid = valid;
        this.reopen = reopen;
    }

    public static void start(ServerPlayer player, ShopSale requested, BooleanSupplier valid,
                             Consumer<DeferredTrade> action, Runnable reopen) {
        var economy = Economy.get();
        if (CUSTOMERS.contains(player.getUUID()) || SHOPS.contains(requested.shopId())) {
            player.sendSystemMessage(Component.literal("Trade in progress. Please try again."));
            reopen.run();
            return;
        }
        if (economy == null || !valid.getAsBoolean()) {
            com.tac5studios.elementseconomy.messages.Msg.send(player, "shop.price_changed");
            return;
        }
        var handler = requested.total().isZero() ? null : economy.saleHandlerFor(requested);
        if (!(handler instanceof ShopSaleHandler.Deferred provider)) {
            action.accept(null);
            reopen.run();
            return;
        }
        var ticket = new DeferredTrade(player, requested, provider,
                () -> Economy.get() == economy && valid.getAsBoolean(), reopen);
        CUSTOMERS.add(player.getUUID());
        SHOPS.add(requested.shopId());
        try {
            provider.funds(requested).whenComplete((funds, error) -> {
                try {
                    if (error != null || !ticket.live()) {
                        ticket.failed(error);
                        return;
                    }
                    ticket.limit = funds;
                    action.accept(ticket);
                } catch (RuntimeException ex) {
                    ticket.failed(ex);
                } finally {
                    if (!ticket.submitted) ticket.finish();
                }
            });
        } catch (RuntimeException ex) {
            ticket.failed(ex);
            ticket.finish();
        }
    }

    public Money limit() {
        return limit;
    }

    private boolean live() {
        return !finished && player.isAlive() && !player.isRemoved() && !player.hasDisconnected() && valid.getAsBoolean();
    }

    public boolean submit(ShopSaleHandler handler, ShopSale sale, BooleanSupplier take, Predicate<ShopSaleSettlement> deliver) {
        if (submitted || handler != provider || !live()) return false;
        submitted = true;
        try {
            provider.settleReserved(sale, () -> {
                if (reserved || !live() || Economy.get().saleHandlerFor(sale) != provider) return false;
                reserved = take.getAsBoolean();
                return reserved;
            }).whenComplete((payment, error) -> {
                try {
                    if (error != null) {
                        failed(error);
                    } else if (!payment.success()) {
                        player.sendSystemMessage(payment.message());
                    } else if (reserved && deliver.test(payment)) {
                        provider.delivered(sale.tradeId());
                    } else {
                        failed(new IllegalStateException("Delivery requires review " + sale.tradeId()));
                    }
                } catch (RuntimeException ex) {
                    failed(ex);
                } finally {
                    finish();
                }
            });
        } catch (RuntimeException ex) {
            failed(ex);
            finish();
        }
        return true;
    }

    private void failed(Throwable error) {
        if (error != null) ElementsEconomy.LOGGER.error("Shop trade could not complete for {}", requested.shopId(), error);
        if (!player.hasDisconnected()) player.sendSystemMessage(Component.literal(
                reserved ? "Delivery pending. Contact an administrator." : "Trade unavailable or shop changed."));
    }

    private void finish() {
        if (finished) return;
        finished = true;
        CUSTOMERS.remove(requested.customer());
        SHOPS.remove(requested.shopId());
        if (!player.hasDisconnected() && player.isAlive() && !player.isRemoved()
                && player.containerMenu == player.inventoryMenu && valid.getAsBoolean()) reopen.run();
    }
}
