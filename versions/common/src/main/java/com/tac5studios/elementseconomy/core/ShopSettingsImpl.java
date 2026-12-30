package com.tac5studios.elementseconomy.core;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.config.ShopConfig;
import com.tac5studios.elementseconomy.servershop.ServerShop;
import com.tac5studios.elementseconomy.servershop.ServerShops;
import com.tac5studios.elementseconomy.shop.Shop;
import com.tac5studios.elementseconomy.shop.ShopDisplays;
import com.tac5studios.elementseconomy.shop.ShopEvents;
import com.tac5studios.elementseconomy.shop.Shops;
import com.tac5studios.elementseconomy.storage.Collections;
import com.tac5studios.elementseconomy.storage.Storage;
import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementsvault.event.ShopUpdatedEvent;
import com.tac5studios.elementsvault.shop.ShopSettings;
import com.tac5studios.elementsvault.shop.ShopSource;
import com.tac5studios.elementsvault.shop.ShopToggleHandler;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Stores shop display switches and per-player preview preferences. */
public final class ShopSettingsImpl implements ShopSettings {

    private static volatile PreviewPreferenceStore previewStore;
    private static volatile ShopToggleHandler toggleHandler;
    private static volatile Double previewScaleOverride;
    private static volatile Boolean previewDefaultVisibleOverride;
    private static final ConcurrentHashMap<UUID, Optional<Boolean>> PREVIEW_CACHE = new ConcurrentHashMap<>();

    public static void forgetPreview(UUID player) {
        PREVIEW_CACHE.remove(player);
    }

    @Override
    public void setPreviewPreferenceStore(@Nullable PreviewPreferenceStore store) {
        previewStore = store;
        PREVIEW_CACHE.clear();
    }

    @Override
    public void setDisplayDefaults(double previewScale, boolean previewDefaultVisible) {
        previewScaleOverride = previewScale;
        previewDefaultVisibleOverride = previewDefaultVisible;
    }

    @Override
    public void setToggleHandler(@Nullable ShopToggleHandler handler) {
        toggleHandler = handler;
    }

    @Nullable
    public static ShopToggleHandler toggleHandler() {
        return toggleHandler;
    }

    @Override
    public boolean setVisible(ShopSource source, String shopId, boolean visible) {
        if (source == ShopSource.SERVER) {
            ServerShop s = ServerShops.get(shopId);
            if (s != null) {
                if (s.visible != visible) {
                    s.visible = visible;
                    ServerShops.save(s);
                    fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.VISIBLE_CHANGED);
                }
                return true;
            }
            // Admin container shops are reported as SERVER but live with the container shops.
            Shop admin = Shops.get(shopId);
            if (admin == null || !admin.admin) return false;
            if (admin.visible != visible) {
                admin.visible = visible;
                Shops.save(admin);
                fire(ShopRegistryImpl.info(admin), ShopUpdatedEvent.Change.VISIBLE_CHANGED);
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
            if (s != null) {
                if (s.hologram != hologram) {
                    s.hologram = hologram;
                    ServerShops.save(s);
                    fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.HOLOGRAM_CHANGED);
                }
                return true;
            }
            Shop admin = Shops.get(shopId);
            if (admin == null || !admin.admin) return false;
            if (admin.hologram != hologram) {
                admin.hologram = hologram;
                Shops.save(admin);
                ShopDisplays.touch(admin.id);
                fire(ShopRegistryImpl.info(admin), ShopUpdatedEvent.Change.HOLOGRAM_CHANGED);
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
        if (player == null) return defaultVisible;
        PreviewPreferenceStore store = previewStore;
        if (store != null) {
            Optional<Boolean> cached = PREVIEW_CACHE.get(player);
            if (cached != null) return cached.orElse(defaultVisible);
            try {
                Boolean stored = store.get(player);
                PREVIEW_CACHE.put(player, Optional.ofNullable(stored));
                return stored == null ? defaultVisible : stored;
            } catch (RuntimeException ex) {
                ElementsEconomy.LOGGER.warn("[Economy] Preview preference lookup failed for {}: {}", player, ex.toString());
                return defaultVisible;
            }
        }
        if (!Storage.running()) return defaultVisible;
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
        if (s == null || s.admin) return false;
        String previousName = s.ownerName == null || s.ownerName.isBlank() ? s.owner.toString() : s.ownerName;
        String newOwnerName = ownerName == null || ownerName.isBlank() ? owner.toString() : ownerName;
        // Keep a custom shop name, but move an untouched default name to the new owner.
        if (s.name == null || s.name.isBlank() || s.name.equals(previousName + "'s shop")) {
            String defaultName = newOwnerName + "'s shop";
            int max = ShopConfig.NAME_MAX.get();
            s.name = defaultName.length() > max ? defaultName.substring(0, max) : defaultName;
        }
        s.reassign(owner, newOwnerName);
        Shops.save(s);
        ShopDisplays.touch(s.id);
        fire(ShopRegistryImpl.info(s), ShopUpdatedEvent.Change.OWNER_CHANGED);
        return true;
    }

    @Override
    public void setPreviewEnabled(UUID player, boolean visible) {
        if (player == null) return;
        PreviewPreferenceStore store = previewStore;
        if (store != null) {
            try {
                store.set(player, visible);
                PREVIEW_CACHE.put(player, Optional.of(visible));
            } catch (RuntimeException ex) {
                ElementsEconomy.LOGGER.warn("[Economy] Preview preference save failed for {}: {}", player, ex.toString());
            }
        } else {
            if (!Storage.running()) return;
            JsonObject o = new JsonObject();
            o.addProperty("visible", visible);
            Storage.get().put(Collections.SHOP_PREVIEW_PREFS, player.toString(), o);
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(player);
        if (online != null) ShopDisplays.applyPreference(online, visible);
    }

    public static double previewScale() {
        Double override = previewScaleOverride;
        return override != null ? override : ShopConfig.ITEM_SCALE.get();
    }

    static boolean defaultPreviewVisible() {
        Boolean override = previewDefaultVisibleOverride;
        return override != null ? override : ShopConfig.PREVIEW_DEFAULT_VISIBLE.get();
    }

    /** True when this player has turned floating shop displays off. */
    public static boolean previewHidden(UUID player) {
        // The first read can start an asynchronous lookup. Do not flash a hidden preview.
        if (!new ShopSettingsImpl().previewEnabled(player, defaultPreviewVisible())) return true;
        PreviewPreferenceStore store = previewStore;
        return store != null && store.previewPending(player);
    }

    private static void fire(com.tac5studios.elementsvault.shop.ShopInfo info, ShopUpdatedEvent.Change change) {
        if (Features.on(Features.API, Features.API_EVENTS)) {
            ShopEvents.notifyObservers(new ShopUpdatedEvent(info, change, null, null));
        }
    }
}
