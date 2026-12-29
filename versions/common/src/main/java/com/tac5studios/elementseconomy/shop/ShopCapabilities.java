package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.adapters.Reflect;
import com.tac5studios.elementseconomy.compat.V;
import com.tac5studios.elementseconomy.config.Features;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The shop lock. Registered first for every block that has a block entity, so it answers before the
 * block's own handler. For shop containers and linked stock vaults it hands out a guarded handler:
 * items can go in (hoppers, belts, farms), nothing comes out except through Economy.
 * For every other block it answers nothing and the block's own handler is used as normal.
 * Vanilla hoppers ask this capability first too (NeoForge's hopper hook). The handler type differs per
 * Minecraft version, so the version classes (compat) build it.
 */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class ShopCapabilities {

    // Multiblock membership can change. Only the class's API is stable.
    private static final ClassValue<Boolean> HAS_CONTROLLER = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return Reflect.hasMethod(type.getName(), "getController", 0);
        }
    };

    private ShopCapabilities() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void register(RegisterCapabilitiesEvent e) {
        List<Block> blocks = new ArrayList<>();
        for (Block b : BuiltInRegistries.BLOCK) {
            if (b instanceof EntityBlock) blocks.add(b);
        }
        V.C.registerShopLock(e, blocks.toArray(new Block[0]));
        ElementsEconomy.LOGGER.info("[Economy] Shop lock ready for {} storage blocks.", blocks.size());
    }

    /** True when this block hands out the locked handler: insert allowed, extract blocked. */
    public static boolean locked(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be) {
        if (ShopContainers.RAW.get() || level.isClientSide()) return false;
        // Not tied to the player_shops switch: shops that already exist keep their lock even when the
        // feature is off (or the overlap guard turned it off), so nobody can drain their stock.
        boolean shop = Features.on(Features.PS_BLOCK_EXTRACTION) && Shops.isShop(level, pos);
        return shop || state.is(ShopContainers.STOCK_VAULTS) && StockVaults.isLinked(level, controller(be, pos));
    }

    /** The controller block of a multiblock (Create vaults), or the block itself. */
    public static BlockPos controller(@Nullable BlockEntity be, BlockPos pos) {
        if (be == null) return pos;
        try {
            if (HAS_CONTROLLER.get(be.getClass())) {
                Object c = Reflect.call(be, "getController");
                if (c instanceof BlockPos p) return p;
            }
        } catch (RuntimeException ignored) {
            // not a multiblock
        }
        return pos;
    }
}
