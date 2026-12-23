package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.ShopRegistryImpl;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementsvault.event.ShopCreatedEvent;
import com.tac5studios.elementsvault.event.ShopRemovedEvent;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Fires the shop lifecycle events on the NeoForge game bus. */
public final class ShopEvents {

    private ShopEvents() {}

    private static boolean on() {
        return Features.on(Features.API, Features.API_EVENTS);
    }

    public static void created(Shop s, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopCreatedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void created(ServerShop s, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopCreatedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void removed(Shop s, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopRemovedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void removed(ServerShop s, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopRemovedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void updated(Shop s, ShopUpdatedEvent.Change change, @Nullable String offerKey, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopUpdatedEvent(ShopRegistryImpl.info(s), change, offerKey, actor));
    }

    public static void updated(ServerShop s, ShopUpdatedEvent.Change change, @Nullable String offerKey, @Nullable UUID actor) {
        if (on()) NeoForge.EVENT_BUS.post(new ShopUpdatedEvent(ShopRegistryImpl.info(s), change, offerKey, actor));
    }
}
