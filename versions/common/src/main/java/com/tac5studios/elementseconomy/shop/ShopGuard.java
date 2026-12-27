package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.compat.V;
import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.perms.Perm;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shop container protection:
 *  - Right-click: customers get the shop screen; the owner gets the owner screen. Claim mods decide
 *    first, unless the owner switched on claim access (then customers go straight to the shop screen)
 *    (sneak with an empty hand opens the container itself). Staff with economy.shop.bypass can sneak to open it.
 *  - Breaking: only the owner (removes the shop) and staff. Linked stock vaults likewise.
 *  - Explosions skip shops and linked vaults.
 *  - Pistons and Create (drills, saws, contraptions) can't break or move shops and linked vaults.
 *  - Nobody but the owner can join a chest onto a shop chest to reach its stock.
 */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class ShopGuard {

    private ShopGuard() {}

    static boolean controls(ServerPlayer player, Shop shop) {
        return shop.controlledBy(player.getUUID(),
                !shop.owner.equals(player.getUUID()) && Perm.has(player, Perm.SHOP_OTHERS),
                shop.admin && Perm.has(player, Perm.SHOP_ADMIN));
    }

    /**
     * Called by the mixin at the very start of a right-click on a block, before any mod's click event.
     * Only for customers of a shop whose owner switched on claim access: they get the shop screen and the
     * click ends there. The container is never touched, so no claim mod needs to step in (and none warns).
     * Returns true when the click was handled.
     */
    public static boolean earlyClick(ServerPlayer p, BlockPos pos, InteractionHand hand) {
        if (p.isSpectator() || !Features.on(Features.PLAYER_SHOPS, Features.PS_CLAIM_ACCESS)) return false;
        Shop s = Shops.at(p.level(), pos);
        boolean manager = s != null && controls(p, s);
        if (s == null || !s.claimAccess || manager) return false;
        if (p.isSecondaryUseActive() && (Perm.has(p, Perm.SHOP_BYPASS) || !Features.on(Features.PS_PROTECTION))) return false;
        if (!ShopPolicy.canAccess(p, s, com.tac5studios.elementsvault.event.ShopAccessEvent.Action.OPEN)) return false;
        if (hand == InteractionHand.MAIN_HAND) openFor(p, s);
        return true;
    }

    /**
     * Every other shop click. Runs after claim mods (OPAC, FTB Chunks): when a claim blocks a customer,
     * the claim's rules stand. The owner can switch on claim access to let customers through instead.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onUse(PlayerInteractEvent.RightClickBlock e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        Shop s = Shops.at(e.getLevel(), e.getPos());
        if (s == null) return;

        if (!ShopContainers.matches(e.getLevel(), s)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.FAIL);
            if (e.getHand() == InteractionHand.MAIN_HAND) Msg.send(p, "shop.closed", "shop", s.name);
            return;
        }

        if (!Features.on(Features.PLAYER_SHOPS)) {
            // Shops are switched off: no shop screens, but existing shops stay locked.
            // The owner and staff can still open the container to take their stock back.
            if (s.owner.equals(p.getUUID()) || V.C.hasOp(p, 2) || !Features.on(Features.PS_PROTECTION)) return;
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.FAIL);
            if (e.getHand() == InteractionHand.MAIN_HAND) Msg.send(p, "shop.protected", "owner", s.ownerName);
            return;
        }

        boolean manager = controls(p, s);
        boolean sneaking = p.isSecondaryUseActive();
        if (sneaking && (manager || Perm.has(p, Perm.SHOP_BYPASS) || !Features.on(Features.PS_PROTECTION))) {
            if (!ShopPolicy.canAccess(p, s, com.tac5studios.elementsvault.event.ShopAccessEvent.Action.OPEN_CONTAINER)) {
                e.setCanceled(true);
                e.setCancellationResult(InteractionResult.FAIL);
            }
            return;                                                            // the container itself opens
        }

        boolean manage = manager && Features.on(Features.PS_MANAGE) && Perm.has(p, Perm.SHOP_MANAGE);
        if (!ShopPolicy.canAccess(p, s, manage ? com.tac5studios.elementsvault.event.ShopAccessEvent.Action.MANAGE
                : com.tac5studios.elementsvault.event.ShopAccessEvent.Action.OPEN)) {
            e.setCanceled(true);
            e.setCancellationResult(InteractionResult.FAIL);
            return;
        }
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (e.getHand() != InteractionHand.MAIN_HAND) return;                  // open once, not per hand

        if (manage) {
            new OwnerMenu(s).open(p);
        } else {
            openFor(p, s);
        }
    }

    /** Customer screen, or a "closed" note when the owner has closed the shop. */
    private static void openFor(ServerPlayer p, Shop s) {
        if (!s.open) {
            Msg.send(p, "shop.closed", "shop", s.name);
            return;
        }
        new TradeMenu(s).open(p);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onBreak(BlockEvent.BreakEvent e) {
        if (!(e.getLevel() instanceof Level level) || !(e.getPlayer() instanceof ServerPlayer p)) return;
        BlockPos pos = e.getPos();

        Shop s = Shops.at(level, pos);
        if (s != null) {
            if (!ShopPolicy.canAccess(p, s, com.tac5studios.elementsvault.event.ShopAccessEvent.Action.BREAK)) {
                e.setCanceled(true);
                return;
            }
            boolean owner = controls(p, s);
            boolean staff = Perm.has(p, Perm.SHOP_BYPASS);
            if (!owner && (s.admin || (!staff && Features.on(Features.PS_PROTECTION)))) {
                e.setCanceled(true);
                Msg.send(p, "shop.protected", "owner", s.ownerName);
                return;
            }
            // Owner or staff breaks it: the shop goes, but only if its till can be paid out.
            if (!ShopCommands.remove(p, s)) e.setCanceled(true);
            return;
        }

        if (level.getBlockState(pos).is(ShopContainers.STOCK_VAULTS)) {
            BlockPos controller = ShopCapabilities.controller(level.getBlockEntity(pos), pos);
            UUID owner = StockVaults.owner(level, controller);
            if (owner == null) return;
            if (!owner.equals(p.getUUID()) && !Perm.has(p, Perm.SHOP_BYPASS)) {
                e.setCanceled(true);
                Msg.send(p, "shop.protected", "owner", "?");
                return;
            }
            StockVaults.unlink(level, controller);
        }
    }

    @SubscribeEvent
    public static void onExplode(ExplosionEvent.Detonate e) {
        if (!Features.on(Features.PLAYER_SHOPS, Features.PS_EXPLOSION_BLOCK)) return;
        Level level = e.getLevel();
        e.getAffectedBlocks().removeIf(pos -> Shops.isShop(level, pos) || linkedVault(level, pos));
    }

    /**
     * True for a shop container or a linked stock vault. Used by every non-player guard (pistons, Create).
     * Protection stays on for shops that exist even when player shops are switched off, so their stock stays safe.
     */
    public static boolean isProtected(Level level, BlockPos pos) {
        if (level == null || level.isClientSide() || !Features.on(Features.PS_PROTECTION)) return false;
        return Shops.isShop(level, pos) || linkedVault(level, pos);
    }

    /** Pistons can't push, pull or pop shops and linked vaults (shulker-box shops would break). */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onPiston(PistonEvent.Pre e) {
        if (!(e.getLevel() instanceof Level level) || level.isClientSide()) return;
        PistonStructureResolver resolver = e.getStructureHelper();
        if (resolver == null) return;
        resolver.resolve();
        for (BlockPos pos : resolver.getToPush()) {
            if (isProtected(level, pos)) {
                e.setCanceled(true);
                return;
            }
        }
        for (BlockPos pos : resolver.getToDestroy()) {
            if (isProtected(level, pos)) {
                e.setCanceled(true);
                return;
            }
        }
    }

    private static boolean linkedVault(Level level, BlockPos pos) {
        BlockState st = level.getBlockState(pos);
        return st.is(ShopContainers.STOCK_VAULTS)
                && StockVaults.isLinked(level, ShopCapabilities.controller(level.getBlockEntity(pos), pos));
    }

    @SubscribeEvent
    public static void onPlace(BlockEvent.EntityPlaceEvent e) {
        if (!(e.getLevel() instanceof Level level) || !(e.getPlacedBlock().getBlock() instanceof ChestBlock)) return;
        List<Shop> next = new ArrayList<>();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            Shop s = Shops.at(level, e.getPos().relative(d));
            if (s != null && level.getBlockState(s.pos()).getBlock() instanceof ChestBlock) next.add(s);
        }
        if (next.isEmpty()) return;
        UUID placer = e.getEntity() == null ? null : e.getEntity().getUUID();
        for (Shop s : next) {
            if (!s.owner.equals(placer)
                    || (s.admin && (!(e.getEntity() instanceof ServerPlayer actor) || !controls(actor, s)))) {
                e.setCanceled(true);
                if (e.getEntity() instanceof ServerPlayer p) Msg.send(p, "shop.protected", "owner", s.ownerName);
                return;
            }
        }
        BlockPos placed = e.getPos().immutable();
        var extension = level.getBlockEntity(placed);
        // The owner extended their shop chest: index the new half next tick, once the chests have joined.
        if (level.getServer() == null) return;
        level.getServer().schedule(new TickTask(level.getServer().getTickCount(), () -> {
            for (Shop s : next) {
                List<BlockPos> positions = new ArrayList<>();
                positions.add(s.pos());
                BlockPos other = ShopContainers.otherHalf(level, s.pos());
                if (s.boundContainer) {
                    if (other == null || !other.equals(placed) || s.positions.size() != 1
                            || extension == null || level.getBlockEntity(placed) != extension
                            || Shops.at(level, s.pos()) != s || !ShopContainers.marked(level, s.pos(), s)) continue;
                    ShopContainers.mark(level, other, s);
                }
                if (other != null) positions.add(other);
                Shops.reindex(s, positions);
                for (BlockPos bp : positions) level.invalidateCapabilities(bp);
            }
        }));
    }
}
