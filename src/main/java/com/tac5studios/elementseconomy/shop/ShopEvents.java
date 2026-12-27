package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.core.ShopRegistryImpl;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementsvault.event.ShopCreatedEvent;
import com.tac5studios.elementsvault.event.ShopRemovedEvent;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Fires the shop lifecycle events on the NeoForge game bus. */
public final class ShopEvents {

    private ShopEvents() {}

    /** Observers of a completed change must not prevent receipt handling or delivery acknowledgement.
     * Cancellable preflight events still use the bus directly. */
    public static void notifyObservers(Event event) {
        notifyObservers(NeoForge.EVENT_BUS, event);
    }

    static void notifyObservers(IEventBus bus, Event event) {
        try {
            bus.post(event);
        } catch (RuntimeException failure) {
            ElementsEconomy.LOGGER.warn("[Economy] Shop observer failed for {}", event.getClass().getName(), failure);
        }
    }

    private static boolean on() {
        return Features.on(Features.API, Features.API_EVENTS);
    }

    public static void created(Shop s, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopCreatedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void created(ServerShop s, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopCreatedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void removed(Shop s, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopRemovedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void removed(ServerShop s, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopRemovedEvent(ShopRegistryImpl.info(s), actor));
    }

    public static void updated(Shop s, ShopUpdatedEvent.Change change, @Nullable String offerKey, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopUpdatedEvent(ShopRegistryImpl.info(s), change, offerKey, actor));
    }

    public static void updated(ServerShop s, ShopUpdatedEvent.Change change, @Nullable String offerKey, @Nullable UUID actor) {
        if (on()) notifyObservers(new ShopUpdatedEvent(ShopRegistryImpl.info(s), change, offerKey, actor));
    }
}
