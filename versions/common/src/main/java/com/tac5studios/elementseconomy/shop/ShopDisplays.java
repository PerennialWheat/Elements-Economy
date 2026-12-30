package com.tac5studios.elementseconomy.shop;

import net.minecraft.nbt.NbtOps;
import com.tac5studios.elementseconomy.compat.V;
import net.minecraft.world.entity.EntitySpawnReason;
import com.mojang.math.Transformation;
import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.config.ShopConfig;
import com.tac5studios.elementseconomy.core.ShopSettingsImpl;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.mixin.DisplayInvoker;
import com.tac5studios.elementseconomy.mixin.TextDisplayInvoker;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The little shop front above each player shop, made of vanilla display entities (no client mod):
 *  - a floating item (cycles through what the shop trades), and
 *  - a small sign: the shop's name, FOR SALE / WE BUY, and OPEN / CLOSED / SOLD OUT / NOT BUYING.
 *
 * Detached displays supply vanilla spawn and metadata packets. They never enter the world,
 * so hoppers cannot scan them and chunks never save them.
 */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class ShopDisplays {

    /** Scoreboard tag on every display entity Economy makes. */
    public static final String TAG = "elements_economy_shop_display";

    private static final class Front {
        final DisplayAudience items = new DisplayAudience();
        final DisplayAudience signs = new DisplayAudience();
        Display.ItemDisplay item;
        Display.TextDisplay sign;
        ItemStack shown;
        double itemScale;
        SignState state;
        int cycle;
    }

    private static final Map<String, Front> FRONTS = new HashMap<>();
    private static final ShopCycle<String> cycle = new ShopCycle<>();

    private record SignState(String name, ShopType type, Status status, boolean showName,
                             double scale, boolean background) {}

    private ShopDisplays() {}

    static void indexed(String id) { cycle.added(id); }

    // Keep a two-chunk margin for tracking transitions and the one-second refresh.
    private static boolean nearby(ServerPlayer player, BlockPos pos, int range) {
        var chunk = player.chunkPosition();
        return Math.abs(chunk.getMinBlockX() / 16 - (pos.getX() >> 4)) <= range
                && Math.abs(chunk.getMinBlockZ() / 16 - (pos.getZ() >> 4)) <= range;
    }

    private static boolean watched(ServerLevel level, BlockPos pos, int range) {
        for (var player : level.players()) if (nearby(player, pos, range)) return true;
        return false;
    }

    // ---------- lifecycle ----------

    /** Saved copies of our display entities are dropped as they load; live ones are made fresh. */
    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent e) {
        if (e.loadedFromDisk() && e.getEntity().getTags().contains(TAG)) e.setCanceled(true);
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) {
        for (Front f : FRONTS.values()) discard(f);
        FRONTS.clear();
        cycle.clear();
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        boolean showItem = Features.on(Features.PLAYER_SHOPS, Features.PS_DISPLAY);
        boolean showSign = Features.on(Features.PLAYER_SHOPS, Features.PS_SIGN);
        if (!showItem && !showSign && FRONTS.isEmpty()) return;
        boolean start = cycle.starting();
        List<String> due = cycle.next(Shops.ids(), 20);
        MinecraftServer server = e.getServer();

        // Fronts of removed shops go away.
        if (start) FRONTS.entrySet().removeIf(en -> {
            if (Shops.get(en.getKey()) != null) return false;
            discard(en.getValue());
            return true;
        });

        int range = server.getPlayerList().getViewDistance() + 2;
        Map<ServerPlayer, Boolean> hidden = new java.util.IdentityHashMap<>();
        for (String id : due) {
            Shop s = Shops.get(id);
            if (s == null) continue;
            ServerLevel level = server.getLevel(s.dimension);
            if (level == null || !level.isLoaded(s.pos()) || !(showItem && s.hologram || showSign)
                    || !watched(level, s.pos(), range)) {
                Front f = FRONTS.remove(s.id);
                if (f != null) discard(f);
                continue;
            }
            Front f = FRONTS.computeIfAbsent(s.id, k -> new Front());
            try {
                if ((f.item != null && f.item.level() != level) || (f.sign != null && f.sign.level() != level)) discard(f);
                update(level, s, f, showItem && s.hologram, showSign);
                f.signs.sync(level, f.sign, hidden);
                f.items.sync(level, f.item, hidden);
            } catch (RuntimeException ex) {
                ElementsEconomy.LOGGER.warn("[Economy] Shop display for {} failed: {}", s.id, ex.toString());
            }
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        ShopSettingsImpl.forgetPreview(e.getEntity().getUUID());
        reset(e, false);
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent e) { reset(e, true); }

    @SubscribeEvent
    public static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent e) { reset(e, true); }

    private static void reset(PlayerEvent event, boolean connected) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        for (Front f : FRONTS.values()) {
            f.items.forget(player, connected);
            f.signs.forget(player, connected);
        }
    }

    public static void hideFor(ServerPlayer player) {
        for (Front f : FRONTS.values()) f.items.hide(player);
    }

    /** Hide immediately. Re-enabling pairs just this viewer on the next refresh. */
    public static void applyPreference(ServerPlayer player, boolean visible) {
        if (!visible) hideFor(player);
    }

    /** Remove a shop's front now (shop removed). */
    public static void remove(String shopId) {
        Front f = FRONTS.remove(shopId);
        if (f != null) discard(f);
    }

    /** Redraw a shop's front on the next update (rename, open/closed, prices). */
    public static void touch(String shopId) {
        Front f = FRONTS.get(shopId);
        if (f != null) {
            f.state = null;
            f.shown = null;
        }
    }

    private static void discard(Front f) {
        f.items.clear();
        f.signs.clear();
        f.item = null;
        f.sign = null;
    }

    // ---------- drawing ----------

    /** Centre of the top of the shop (both halves of a double chest). */
    private static Vec3 top(Shop s) {
        double x = 0, z = 0, y = Integer.MIN_VALUE;
        for (BlockPos p : s.positions) {
            x += p.getX() + 0.5;
            z += p.getZ() + 0.5;
            y = Math.max(y, p.getY());
        }
        int n = s.positions.size();
        return new Vec3(x / n, y + 1.0, z / n);
    }

    private static void update(ServerLevel level, Shop s, Front f, boolean showItem, boolean showSign) {
        Vec3 top = top(s);
        double itemScale = ShopSettingsImpl.previewScale();
        List<ShopRow> rows = s.open && (showItem || showSign) ? featured(level, s, showItem) : List.of();
        Status status = !s.open ? Status.CLOSED : rows.isEmpty() ? Status.EMPTY : Status.OPEN;

        // Floating item
        if (showItem) {
            ItemStack shown = ItemStack.EMPTY;
            if (!rows.isEmpty() && status != Status.CLOSED) {
                f.cycle = (f.cycle + 1) % (rows.size() * ShopConfig.DISPLAY_CYCLE.get());
                shown = rows.get(f.cycle / ShopConfig.DISPLAY_CYCLE.get()).item;
            }
            double itemY = top.y + 0.25 * itemScale + 0.05;
            if (f.item == null || f.item.isRemoved()) {
                f.item = spawnItem(level, new Vec3(top.x, itemY, top.z), itemScale);
                f.shown = null;
                f.itemScale = itemScale;
            }
            if (f.item != null) {
                if (f.item.getX() != top.x || f.item.getY() != itemY || f.item.getZ() != top.z) {
                    f.item.setPos(top.x, itemY, top.z);
                }
                // Compare the rendered stack directly. Serializing the item just to hash it
                // is expensive even when the same item stays on display for several cycles.
                if (f.shown == null || f.itemScale != itemScale || !ItemStack.isSameItemSameComponents(f.shown, shown)) {
                    ItemStack next = shown.copyWithCount(1);
                    setItem(level, f.item, next, itemScale);
                    f.shown = next;
                    f.itemScale = itemScale;
                }
            }
        } else if (f.item != null) {
            f.item = null;
            f.shown = null;
        }

        // Sign
        if (showSign) {
            double signY = top.y + (showItem ? 0.55 * itemScale + 0.15 : 0.1);
            var state = new SignState(s.name, s.effectiveType(), status, ShopConfig.SIGN_NAME.get(),
                    ShopConfig.SIGN_SCALE.get(), ShopConfig.SIGN_BACKGROUND.get());
            if (f.sign == null || f.sign.isRemoved()) {
                f.sign = spawnSign(level, new Vec3(top.x, signY, top.z));
                f.state = null;
            }
            // Toggling a hologram changes the height even when the text is unchanged.
            if (f.sign != null && (f.sign.getY() != signY || f.sign.getX() != top.x || f.sign.getZ() != top.z)) {
                f.sign.setPos(top.x, signY, top.z);
            }
            if (f.sign != null && !state.equals(f.state)) {
                setSign(f.sign, signText(s, status), state);
                f.state = state;
            }
        } else if (f.sign != null) {
            f.sign = null;
        }
    }

    // ---------- what the front says ----------

    enum Status { OPEN, CLOSED, EMPTY }

    /** Rows a customer could trade right now on at least one side. */
    private static List<ShopRow> featured(ServerLevel level, Shop s, boolean rotate) {
        List<ShopRow> out = new ArrayList<>();
        for (ShopRow r : s.rows.values()) {
            if (!r.listed()) continue;
            boolean buyOk = r.buyListed() && ShopStock.available(level, s, r) >= r.per;
            // A buyable offer is already featured. Paid sell quotes include room checks.
            if (buyOk || (r.sellListed() && r.wantedLeft() >= r.per && canPay(level, s, r))) {
                out.add(r);
                if (!rotate) break; // A sign only needs to know if any row is tradable.
            }
        }
        return out;
    }

    private static boolean canPay(ServerLevel level, Shop s, ShopRow r) {
        if (r.sellPrice == null) return false;
        if (r.sellPrice.signum() <= 0) return s.admin || ShopStock.roomForSold(level, s, r, r.per) >= r.per;
        return ShopTrade.sellableItems(level, s, r, new java.util.UUID(0L, 0L)) >= r.per;
    }

    private static Component signText(Shop s, Status status) {
        MutableComponent text = Component.empty();
        if (ShopConfig.SIGN_NAME.get()) text.append(Msg.text("display.name", "shop", s.name)).append("\n");
        ShopType type = s.effectiveType();
        text.append(Msg.text(switch (type) {
            case BUY -> "display.for_sale";
            case SELL -> "display.we_buy";
            case BOTH -> "display.buy_and_sell";
        })).append("\n");
        String key = switch (status) {
            case OPEN -> "display.open";
            case CLOSED -> "display.closed";
            case EMPTY -> switch (type) {
                case BUY -> "display.sold_out";
                case SELL -> "display.not_buying";
                case BOTH -> "display.unavailable";
            };
        };
        text.append(Msg.text(key));
        return text;
    }

    // ---------- detached vanilla displays ----------

    @Nullable
    private static Display.ItemDisplay spawnItem(ServerLevel level, Vec3 at, double scale) {
        Display.ItemDisplay d = EntityType.ITEM_DISPLAY.create(level, EntitySpawnReason.COMMAND);
        if (d == null) return null;
        CompoundTag tag = V.C.saveEntity(d, level.registryAccess());
        tag.putString("billboard", "vertical");
        tag.putString("item_display", "fixed");
        tag.put("transformation", transformation((float) scale));
        tag.putFloat("view_range", 0.5f);
        V.C.loadEntity(d, tag, level.registryAccess());
        place(d, at);
        return d;
    }

    @Nullable
    private static Display.TextDisplay spawnSign(ServerLevel level, Vec3 at) {
        Display.TextDisplay d = EntityType.TEXT_DISPLAY.create(level, EntitySpawnReason.COMMAND);
        if (d == null) return null;
        place(d, at);
        return d;
    }

    private static void place(Entity d, Vec3 at) {
        d.setPos(at.x, at.y, at.z);
        d.addTag(TAG);
        d.setInvulnerable(true);
    }

    private static void setItem(ServerLevel level, Display.ItemDisplay d, ItemStack stack, double scale) {
        CompoundTag tag = V.C.saveEntity(d, level.registryAccess());
        tag.put("transformation", transformation((float) scale));
        if (stack.isEmpty()) tag.remove("item");
        else tag.put("item", ItemStack.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack).getOrThrow());
        V.C.loadEntity(d, tag, level.registryAccess());
    }

    // Update vanilla synced fields directly. Saving and reloading a whole entity here also
    // serializes unrelated state and round-trips every text component through a codec.
    private static void setSign(Display.TextDisplay sign, Component text, SignState state) {
        DisplayInvoker display = (DisplayInvoker) sign;
        display.elementsEconomy$billboard(Display.BillboardConstraints.CENTER);
        display.elementsEconomy$viewRange(0.5f);
        display.elementsEconomy$transform(new Transformation(null, null, new Vector3f((float) state.scale()), null));
        TextDisplayInvoker label = (TextDisplayInvoker) sign;
        label.elementsEconomy$text(text);
        label.elementsEconomy$lineWidth(200);
        label.elementsEconomy$background(state.background() ? 0x40000000 : 0);
        label.elementsEconomy$flags(state.background() ? 0 : Display.TextDisplay.FLAG_SHADOW);
    }

    private static CompoundTag transformation(float scale) {
        CompoundTag t = new CompoundTag();
        t.put("left_rotation", floats(0, 0, 0, 1));
        t.put("right_rotation", floats(0, 0, 0, 1));
        t.put("translation", floats(0, 0, 0));
        t.put("scale", floats(scale, scale, scale));
        return t;
    }

    private static ListTag floats(float... v) {
        ListTag l = new ListTag();
        for (float f : v) l.add(FloatTag.valueOf(f));
        return l;
    }
}
