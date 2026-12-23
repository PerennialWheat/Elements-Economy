package com.tac5studios.elementseconomy.core;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.config.ShopConfig;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementseconomy.servershop.ServerShops;
import com.tac5studios.elementseconomy.shop.Shop;
import com.tac5studios.elementseconomy.shop.ShopDisplays;
import com.tac5studios.elementseconomy.shop.Shops;
import com.tac5studios.elementseconomy.storage.Collections;
import com.tac5studios.elementseconomy.storage.Storage;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import com.tac5studios.elementsvault.shop.ShopSettings;
import com.tac5studios.elementsvault.shop.ShopSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.UUID;

/** Stores shop display switches and per-player preview preferences. */
public final class ShopSettingsImpl implements ShopSettings {

    @Override
    public boolean setVisible(ShopSource source, String shopId, boolean visible) {
        if (source == ShopSource.SERVER) {
            ServerShop s = ServerShops.get(shopId);
            if (s == null) return false;
            if (s.visible != visible) {
                s.visible = visible;
                ServerShops.save(s);
                fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.VISIBLE_CHANGED);
            }
            return true;
        }
        Shop s = Shops.get(shopId);
        if (s == null) return false;
        if (s.visible != visible) {
            s.visible = visible;
            Shops.save(s);
            fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.VISIBLE_CHANGED);
        }
        return true;
    }

    @Override
    public boolean setHologram(ShopSource source, String shopId, boolean hologram) {
        if (source == ShopSource.SERVER) {
            ServerShop s = ServerShops.get(shopId);
            if (s == null) return false;
            if (s.hologram != hologram) {
                s.hologram = hologram;
                ServerShops.save(s);
                fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.HOLOGRAM_CHANGED);
            }
            return true;
        }
        Shop s = Shops.get(shopId);
        if (s == null) return false;
        if (s.hologram != hologram) {
            s.hologram = hologram;
            Shops.save(s);
            ShopDisplays.touch(s.id);
            fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.HOLOGRAM_CHANGED);
        }
        return true;
    }

    @Override
    public boolean previewEnabled(UUID player, boolean defaultVisible) {
        if (player == null || !Storage.running()) return defaultVisible;
        try {
            JsonObject o = Storage.get().get(Collections.SHOP_PREVIEW_PREFS, player.toString(), JsonObject.class);
            return o == null || !o.has("visible") ? defaultVisible : o.get("visible").getAsBoolean();
        } catch (RuntimeException ex) {
            return defaultVisible;
        }
    }

    @Override
    public boolean setOwner(ShopSource source, String shopId, UUID owner, String ownerName) {
        if (source == ShopSource.SERVER || owner == null) return false;
        Shop s = Shops.get(shopId);
        if (s == null) return false;
        String previousName = s.ownerName == null || s.ownerName.isBlank() ? s.owner.toString() : s.ownerName;
        String newOwnerName = ownerName == null || ownerName.isBlank() ? owner.toString() : ownerName;
        // Keep a custom shop name, but move an untouched default name to the new owner.
        if (s.name == null || s.name.isBlank() || s.name.equals(previousName + "'s shop")) {
            String defaultName = newOwnerName + "'s shop";
            int max = ShopConfig.NAME_MAX.get();
            s.name = defaultName.length() > max ? defaultName.substring(0, max) : defaultName;
        }
        s.owner = owner;
        s.ownerName = newOwnerName;
        Shops.save(s);
        ShopDisplays.touch(s.id);
        fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.OWNER_CHANGED);
        return true;
    }

    @Override
    public void setPreviewEnabled(UUID player, boolean visible) {
        if (player == null || !Storage.running()) return;
        JsonObject o = new JsonObject();
        o.addProperty("visible", visible);
        Storage.get().put(Collections.SHOP_PREVIEW_PREFS, player.toString(), o);
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(player);
        if (online != null) ShopDisplays.applyPreference(online, visible);
    }

    static boolean defaultPreviewVisible() {
        return ShopConfig.PREVIEW_DEFAULT_VISIBLE.get();
    }

    /** True when this player has turned floating shop displays off. */
    public static boolean previewHidden(UUID player) {
        return !new ShopSettingsImpl().previewEnabled(player, defaultPreviewVisible());
    }

    private static void fire(com.tac5studios.elementsvault.shop.ShopInfo info, ShopUpdatedEvent.Change change) {
        if (Features.on(Features.API, Features.API_EVENTS)) {
            NeoForge.EVENT_BUS.post(new ShopUpdatedEvent(info, change, null, null));
        }
    }
}
