package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.storage.ItemData;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Reading and moving a shop's stock, live from its container (and linked vault).
 * Items match when item and all components are the same (enchantments, names, contents).
 */
public final class ShopStock {

    private ShopStock() {}

    /** Stable key for an item type: hash of its saved form (count 1). */
    public static String key(ItemStack stack) {
        ItemStack one = stack.copyWithCount(1);
        String json = String.valueOf(ItemData.write(one, Shops.registries()));
        try {
            byte[] h = MessageDigest.getInstance("MD5").digest(json.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(json.hashCode());
        }
    }

    /** Every item type in a handler, one count-1 copy each, in slot order. */
    public static List<ItemStack> types(@Nullable IItemHandler h) {
        List<ItemStack> out = new ArrayList<>();
        if (h == null) return out;
        for (int i = 0; i < h.getSlots(); i++) {
            ItemStack s = h.getStackInSlot(i);
            if (s.isEmpty()) continue;
            boolean seen = false;
            for (ItemStack t : out) {
                if (ShopItems.same(t, s)) {
                    seen = true;
                    break;
                }
            }
            if (!seen) out.add(s.copyWithCount(1));
        }
        return out;
    }

    public static int count(@Nullable IItemHandler h, ItemStack type) {
        if (h == null || type == null) return 0;
        long n = 0;
        for (int i = 0; i < h.getSlots(); i++) {
            ItemStack s = h.getStackInSlot(i);
            if (!s.isEmpty() && ShopItems.same(s, type)) n += s.getCount();
        }
        return (int) Math.min(Integer.MAX_VALUE, n);
    }

    /** Takes up to n of a type. Returns what was taken, as stacks. */
    public static List<ItemStack> extract(@Nullable IItemHandler h, ItemStack type, int n) {
        List<ItemStack> out = new ArrayList<>();
        if (h == null || n <= 0) return out;
        int left = n;
        for (int i = 0; i < h.getSlots() && left > 0; i++) {
            ItemStack s = h.getStackInSlot(i);
            if (s.isEmpty() || !ShopItems.same(s, type)) continue;
            ItemStack got = h.extractItem(i, Math.min(left, s.getCount()), false);
            if (!got.isEmpty()) {
                out.add(got);
                left -= got.getCount();
            }
        }
        return out;
    }

    /** Puts a stack in. Returns what didn't fit. */
    public static ItemStack insert(@Nullable IItemHandler h, ItemStack stack, boolean simulate) {
        if (h == null) return stack;
        ItemStack left = stack.copy();
        for (int i = 0; i < h.getSlots() && !left.isEmpty(); i++) {
            left = h.insertItem(i, left, simulate);
        }
        return left;
    }

    /** How many of a type fit (checked by simulating). */
    public static int room(@Nullable IItemHandler h, ItemStack type, int want) {
        if (h == null) return 0;
        if (want <= 0 || type.isEmpty()) return 0;
        int max = type.getMaxStackSize();
        int slots = h.getSlots();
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
            ItemStack stored = h.getStackInSlot(i);
            if (!stored.isEmpty() && !ItemStack.isSameItemSameComponents(stored, type)) continue;
            int limit = h.getSlotLimit(i);
            int space = Math.min(limit, max) - stored.getCount();
            // Upgrades can store several stacks in a slot. A large limit alone
            // is insufficient: the handler must accept this item in simulation.
            if (limit > 64 && limit > max && limit > stored.getCount()) {
                int probe = Math.min(limit - stored.getCount(), full + remaining);
                int left = h.insertItem(i, type.copyWithCount(probe), true).getCount();
                space = probe - left;
            }
            if (space <= 0) continue;
            if (full > 0 && stack == null) stack = type.copyWithCount(max);
            if (full > 0 && h.isItemValid(i, stack)) {
                int put = Math.min(space, full);
                full -= put;
                space -= put;
            }
            if (space > 0 && remaining > 0 && last == null) last = type.copyWithCount(tail);
            if (space > 0 && remaining > 0 && h.isItemValid(i, last)) {
                remaining -= Math.min(space, remaining);
            }
        }
        // As before, a partially filled full stack stops insertion before the tail.
        return want - full - (full > 0 ? tail : remaining);
    }

    // ---------- shop helpers (always past the shop lock) ----------

    @Nullable
    public static IItemHandler shop(Level level, Shop s) {
        return level.isLoaded(s.pos()) && ShopContainers.matches(level, s) ? ShopContainers.raw(level, s.pos()) : null;
    }

    @Nullable
    public static IItemHandler vault(Level level, Shop s) {
        if (!Features.on(Features.STOCK_VAULTS)) return null;
        var link = StockVaults.registration(s);
        if (link == null || !s.linkedTo(link.owner()) || !ShopContainers.matches(level, s)) return null;
        return StockVaults.matches(level, s.vault, link) ? ShopContainers.raw(level, s.vault) : null;
    }

    public static int countShop(Level level, Shop s, ShopRow r) {
        return count(shop(level, s), r.item);
    }

    public static int countVault(Level level, Shop s, ShopRow r) {
        return count(vault(level, s), r.item);
    }

    /** What buyers can buy: the shop plus the vault when overflow sales are on. Admin shops are unlimited. */
    public static int available(Level level, Shop s, ShopRow r) {
        if (s.admin) return Integer.MAX_VALUE;
        int n = countShop(level, s, r);
        if (Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)) n += Math.min(Integer.MAX_VALUE - n, countVault(level, s, r));
        return n;
    }

    /** Combine counts already measured for a registry snapshot. */
    public static int available(int inShop, int inVault) {
        return Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)
                ? inShop + Math.min(Integer.MAX_VALUE - inShop, inVault) : inShop;
    }

    /** Takes n for a sale: shop first, then the vault. */
    public static List<ItemStack> takeForSale(Level level, Shop s, ShopRow r, int n) {
        List<ItemStack> out = extract(shop(level, s), r.item, n);
        int got = 0;
        for (ItemStack st : out) got += st.getCount();
        if (got < n && Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)) {
            if (out.addAll(extract(vault(level, s), r.item, n - got))) StockChanges.vaultChanged(s);
        }
        return out;
    }

    /** SELL: how many sold items the shop can store (its container, plus the vault when overflow is on). Admin shops take anything. */
    public static int roomForSold(Level level, Shop s, ShopRow r, int want) {
        if (s.admin) return want;
        int n = room(shop(level, s), r.item, want);
        if (n < want && Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)) {
            n += room(vault(level, s), r.item, want - n);
        }
        return n;
    }

    /** Snapshot only. Both handlers have already been resolved for this read. */
    public static int snapshotCapacity(@Nullable IItemHandler shop, @Nullable IItemHandler vault, ShopRow row, int want) {
        int n = room(shop, row.item, want);
        if (n < want && Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)) {
            n += room(vault, row.item, want - n);
        }
        return n;
    }

    /** SELL: store items bought from a player, shop first, then the vault. Returns what didn't fit. */
    public static ItemStack storeSold(Level level, Shop s, ItemStack stack) {
        ItemStack left = insert(shop(level, s), stack, false);
        if (!left.isEmpty() && Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES)) {
            int before = left.getCount();
            left = insert(vault(level, s), left, false);
            if (left.getCount() < before) StockChanges.vaultChanged(s);
        }
        return left;
    }

    /** SELL: take back items just stored (when a payment fails), shop first, then the vault. */
    public static List<ItemStack> takeBackSold(Level level, Shop s, ShopRow r, int n) {
        List<ItemStack> out = extract(shop(level, s), r.item, n);
        int got = 0;
        for (ItemStack st : out) got += st.getCount();
        if (got < n && out.addAll(extract(vault(level, s), r.item, n - got))) StockChanges.vaultChanged(s);
        return out;
    }

    static void restoreStock(Level level, Shop s, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            ItemStack left = storeSold(level, s, stack);
            if (!left.isEmpty()) {
                BlockPos pos = s.pos();
                net.minecraft.world.Containers.dropItemStack(level, pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5, left);
            }
        }
    }

    /** Stage the actual stacks before payment. Only undo slots touched by this trade. */
    static final class Deposit {
        private record Entry(IItemHandler inventory, int slot, ItemStack stack) {}
        private final List<Entry> entries = new ArrayList<>();

        boolean store(Level level, Shop s, List<ItemStack> remaining) {
            IItemHandler container = shop(level, s);
            IItemHandler overflow = Features.on(Features.STOCK_VAULTS, Features.SV_OVERFLOW_SALES) ? vault(level, s) : null;
            for (int i = 0; i < remaining.size(); i++) {
                ItemStack left = stage(container, remaining.get(i));
                if (!left.isEmpty()) {
                    int before = left.getCount();
                    left = stage(overflow, left);
                    if (left.getCount() < before) StockChanges.vaultChanged(s);
                }
                remaining.set(i, left);
                if (!left.isEmpty()) return false;
            }
            return true;
        }

        private ItemStack stage(@Nullable IItemHandler inventory, ItemStack left) {
            if (inventory == null) return left;
            for (int slot = 0; slot < inventory.getSlots() && !left.isEmpty(); slot++) {
                ItemStack rest = inventory.insertItem(slot, left, false);
                int added = left.getCount() - rest.getCount();
                if (added > 0) entries.add(new Entry(inventory, slot, left.copyWithCount(added)));
                left = rest;
            }
            return left;
        }

        List<ItemStack> rollback(List<ItemStack> remaining) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry entry = entries.get(i);
                if (ItemStack.isSameItemSameComponents(entry.inventory.getStackInSlot(entry.slot), entry.stack)) {
                    remaining.add(entry.inventory.extractItem(entry.slot, entry.stack.getCount(), false));
                }
            }
            return remaining;
        }
    }

    /** SELL: move items the shop bought into the vault, keeping the shop free for more. */
    public static int moveShopToVault(Level level, Shop s, ShopRow r) {
        IItemHandler shop = shop(level, s);
        IItemHandler vault = vault(level, s);
        if (shop == null || vault == null || r.item == null) return 0;
        int available = count(shop, r.item);
        int want = Math.min(available, room(vault, r.item, available));
        if (want <= 0) return 0;
        int moved = 0;
        for (ItemStack st : extract(shop, r.item, want)) {
            ItemStack left = insert(vault, st, false);
            moved += st.getCount() - left.getCount();
            if (!left.isEmpty()) insert(shop, left, false); // put back what didn't fit
        }
        if (moved > 0) StockChanges.vaultChanged(s);
        return moved;
    }

    /** Moves up to max of a row's item from the vault into the shop, as far as it fits. */
    public static int moveVaultToShop(Level level, Shop s, ShopRow r, int max) {
        IItemHandler shop = shop(level, s);
        IItemHandler vault = vault(level, s);
        if (shop == null || vault == null || r.item == null) return 0;
        int want = Math.min(max, Math.min(count(vault, r.item), room(shop, r.item, Integer.MAX_VALUE / 2)));
        if (want <= 0) return 0;
        int moved = 0;
        for (ItemStack st : extract(vault, r.item, want)) {
            ItemStack left = insert(shop, st, false);
            moved += st.getCount() - left.getCount();
            if (!left.isEmpty()) insert(vault, left, false); // put back what didn't fit
        }
        if (moved > 0) StockChanges.vaultChanged(s);
        return moved;
    }
}
