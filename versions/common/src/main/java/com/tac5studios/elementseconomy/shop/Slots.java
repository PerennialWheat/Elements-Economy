package com.tac5studios.elementseconomy.shop;

import net.minecraft.world.item.ItemStack;

/** A block's or player's item slots, the same on every Minecraft version. */
public interface Slots {

    int getSlots();

    ItemStack getStackInSlot(int slot);

    /** Returns what didn't fit. */
    ItemStack insertItem(int slot, ItemStack stack, boolean simulate);

    /** Returns what was taken. */
    ItemStack extractItem(int slot, int amount, boolean simulate);

    int getSlotLimit(int slot);

    boolean isItemValid(int slot, ItemStack stack);

    /** How many of a type fit, up to {@code want}. */
    default int room(ItemStack type, int want) {
        if (want <= 0 || type.isEmpty()) return 0;
        int max = type.getMaxStackSize();
        int slots = getSlots();
        int tail = want % max;
        int full = want - tail;
        // All full stacks have identical slot filters. Pack them in one pass, then
        // count any spare space eligible for the differently sized final stack.
        // Most capacity reads consume only full stacks. Quotes for one item use only
        // the tail. Keep both probes private to this read for modded slot filters.
        ItemStack stack = null;
        ItemStack last = null;
        int remaining = tail;
        for (int i = 0; i < slots && (full > 0 || remaining > 0); i++) {
            ItemStack stored = getStackInSlot(i);
            if (!stored.isEmpty() && !ItemStack.isSameItemSameComponents(stored, type)) continue;
            int limit = getSlotLimit(i);
            int space = Math.min(limit, max) - stored.getCount();
            // Upgrades can store several stacks in a slot. A large limit alone
            // is insufficient: the handler must accept this item in simulation.
            if (limit > 64 && limit > max && limit > stored.getCount()) {
                int probe = Math.min(limit - stored.getCount(), full + remaining);
                int left = insertItem(i, type.copyWithCount(probe), true).getCount();
                space = probe - left;
            }
            if (space <= 0) continue;
            if (full > 0 && stack == null) stack = type.copyWithCount(max);
            if (full > 0 && isItemValid(i, stack)) {
                int put = Math.min(space, full);
                full -= put;
                space -= put;
            }
            if (space > 0 && remaining > 0 && last == null) last = type.copyWithCount(tail);
            if (space > 0 && remaining > 0 && isItemValid(i, last)) {
                remaining -= Math.min(space, remaining);
            }
        }
        // As before, a partially filled full stack stops insertion before the tail.
        return want - full - (full > 0 ? tail : remaining);
    }
}
