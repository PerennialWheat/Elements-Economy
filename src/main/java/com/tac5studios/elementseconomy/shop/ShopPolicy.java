package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.ShopRegistryImpl;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementsvault.event.ShopAccessEvent;
import com.tac5studios.elementsvault.event.ShopCreateEvent;
import com.tac5studios.elementsvault.shop.ShopInfo;
import com.tac5studios.elementsvault.shop.ShopSource;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;

import java.util.List;

/** Fires the shop create/access policy events and reports whether the action may go ahead. */
public final class ShopPolicy {

    private ShopPolicy() {}

    private static boolean on() {
        return Features.on(Features.API, Features.API_EVENTS);
    }

    private static com.tac5studios.elementsvault.shop.ShopType type(ShopType type) {
        return switch (type) {
            case BUY -> com.tac5studios.elementsvault.shop.ShopType.BUY;
            case SELL -> com.tac5studios.elementsvault.shop.ShopType.SELL;
            case BOTH -> com.tac5studios.elementsvault.shop.ShopType.BOTH;
        };
    }

    /** Pre-create policy. Denied sends the event's message (when set) to the player. */
    public static boolean canCreate(ServerPlayer player, ShopType type, ResourceKey<Level> dimension, List<BlockPos> positions) {
        if (!on()) return true;
        ShopCreateEvent event = NeoForge.EVENT_BUS.post(new ShopCreateEvent(
                player.getUUID(), ShopSource.PLAYER, type(type), dimension, positions));
        if (!event.isCanceled()) return true;
        if (!event.message().getString().isEmpty()) player.sendSystemMessage(event.message());
        return false;
    }

    public static boolean canAccess(ServerPlayer player, ShopInfo shop, ShopAccessEvent.Action action) {
        if (!on() || shop == null) return true;
        ShopAccessEvent event = NeoForge.EVENT_BUS.post(new ShopAccessEvent(player.getUUID(), shop, action));
        if (!event.isCanceled()) return true;
        if (!event.message().getString().isEmpty()) player.sendSystemMessage(event.message());
        return false;
    }

    public static boolean canAccess(ServerPlayer player, Shop shop, ShopAccessEvent.Action action) {
        return canAccess(player, ShopRegistryImpl.info(shop), action);
    }

    public static boolean canAccess(ServerPlayer player, ServerShop shop, ShopAccessEvent.Action action) {
        return canAccess(player, ShopRegistryImpl.info(shop), action);
    }
}
