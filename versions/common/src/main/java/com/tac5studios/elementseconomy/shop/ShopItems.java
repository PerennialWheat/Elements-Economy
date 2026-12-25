package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.ShopConfig;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Item comparison for shop stock and trading. By default two stacks match when their item and all
 * components match; {@code items.excluded_item_attributes} in {@code shops.toml} can list components
 * (e.g. {@code minecraft:repair_cost}) that are ignored, so an anvil-combined item trades as its
 * plain equivalent.
 */
public final class ShopItems {

    private static volatile List<? extends String> cachedRaw;
    private static volatile Set<ResourceLocation> cachedExcluded = Set.of();

    private ShopItems() {}

    public static boolean same(ItemStack one, ItemStack two) {
        if (one == null || two == null) return one == two;
        if (one.isEmpty() || two.isEmpty()) return one.isEmpty() && two.isEmpty();
        if (!one.is(two.getItem())) return false;
        if (ItemStack.isSameItemSameComponents(one, two)) return true;
        Set<ResourceLocation> excluded = excluded();
        if (excluded.isEmpty()) return false;
        return ItemStack.isSameItemSameComponents(strip(one, excluded), strip(two, excluded));
    }

    private static ItemStack strip(ItemStack stack, Set<ResourceLocation> excluded) {
        ItemStack copy = stack.copyWithCount(1);
        for (DataComponentType<?> type : stack.getComponents().keySet()) {
            ResourceLocation id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (id != null && excluded.contains(id)) copy.remove(type);
        }
        return copy;
    }

    /** Normalized ids of components ignored by {@link #same(ItemStack, ItemStack)}. */
    public static Set<ResourceLocation> excluded() {
        if (!ShopConfig.SPEC.isLoaded()) return Set.of();
        List<? extends String> raw = ShopConfig.EXCLUDED_ITEM_ATTRIBUTES.get();
        if (raw == cachedRaw) return cachedExcluded;
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        if (raw != null) {
            for (String token : raw) {
                ResourceLocation id = parse(token);
                if (id != null) ids.add(id);
            }
        }
        cachedExcluded = Set.copyOf(ids);
        cachedRaw = raw;
        return cachedExcluded;
    }

    private static ResourceLocation parse(String token) {
        if (token == null) return null;
        String text = token.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (text.isEmpty()) return null;
        if (!text.contains(":")) text = "minecraft:" + text;
        return ResourceLocation.tryParse(text);
    }
}
