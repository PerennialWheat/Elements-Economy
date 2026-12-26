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
        int requested = (int) Math.min(want, (long) slots * max);
        int tail = requested % max;
        int full = requested - tail;
        // All full stacks have identical slot filters. Pack them in one pass, then
        // count any spare space eligible for the differently sized final stack.
        ItemStack stack = type.copyWithCount(max);
        ItemStack last = type.copyWithCount(tail);
        int remaining = tail;
        for (int i = 0; i < slots && (full > 0 || remaining > 0); i++) {
            ItemStack stored = getStackInSlot(i);
            if (!stored.isEmpty() && !ItemStack.isSameItemSameComponents(stored, type)) continue;
            int space = Math.min(getSlotLimit(i), max) - stored.getCount();
            if (space <= 0) continue;
            if (full > 0 && isItemValid(i, stack)) {
                int put = Math.min(space, full);
                full -= put;
                space -= put;
            }
            if (space > 0 && remaining > 0 && isItemValid(i, last)) {
                remaining -= Math.min(space, remaining);
            }
        }
        // As before, a partially filled full stack stops insertion before the tail.
        return requested - full - (full > 0 ? tail : remaining);
    }
}
