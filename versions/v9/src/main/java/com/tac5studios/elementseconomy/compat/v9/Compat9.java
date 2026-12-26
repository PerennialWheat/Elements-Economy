package com.tac5studios.elementseconomy.compat.v9;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.tac5studios.elementseconomy.compat.Profile;
import com.tac5studios.elementseconomy.compat.v6.Compat6;
import com.tac5studios.elementseconomy.shop.ShopCapabilities;
import com.tac5studios.elementseconomy.shop.ShopContainers;
import com.tac5studios.elementseconomy.shop.Slots;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.PlayerInventoryWrapper;
import net.neoforged.neoforge.transfer.item.VanillaContainerWrapper;
import net.neoforged.neoforge.transfer.transaction.Transaction;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/** Minecraft 1.21.9 - 1.21.10: NameAndId player names and NeoForge's transfer API for items. */
@SuppressWarnings("unused") // loaded by name in V
public class Compat9 extends Compat6 {

    private static Profile of(NameAndId n) {
        return new Profile(n.id(), n.name());
    }

    @Override
    public ResolvableProfile headProfile(UUID id, String name) {
        return ResolvableProfile.createResolved(new GameProfile(id, name));
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, String name) {
        return server.services().nameToIdCache().get(name).map(Compat9::of);
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, UUID id) {
        return server.services().nameToIdCache().get(id).map(Compat9::of);
    }

    @Override
    public Collection<Profile> profileArgs(CommandContext<CommandSourceStack> c, String arg) throws CommandSyntaxException {
        return GameProfileArgument.getGameProfiles(c, arg).stream().map(Compat9::of).toList();
    }

    // ---------- items ----------

    @Override
    public @Nullable Slots blockSlots(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be, @Nullable Container container) {
        ResourceHandler<ItemResource> h = handler(level, pos, state, be, container);
        return h == null ? null : new ResourceSlots(h);
    }

    @Override
    public Slots playerSlots(ServerPlayer p) {
        return new ResourceSlots(PlayerInventoryWrapper.of(p).getMainSlots());
    }

    @Override
    public void registerShopLock(RegisterCapabilitiesEvent e, Block[] blocks) {
        e.registerBlock(Capabilities.Item.BLOCK, (level, pos, state, be, side) -> {
            if (!ShopCapabilities.locked(level, pos, state, be)) return null;
            ResourceHandler<ItemResource> inner = ShopContainers.raw(() -> handler(level, pos, state, be, ShopContainers.container(level, pos, state, be)));
            return inner == null ? null : new Guarded(inner, com.tac5studios.elementseconomy.shop.StockChanges.insertion(level, ShopCapabilities.controller(be, pos)));
        }, blocks);
    }

    @Nullable
    private static ResourceHandler<ItemResource> handler(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be, @Nullable Container container) {
        ResourceHandler<ItemResource> h = level.getCapability(Capabilities.Item.BLOCK, pos, state, be, null);
        if (h != null) return h;
        return container == null ? null : VanillaContainerWrapper.of(container);
    }

    static Transaction open() {
        return Transaction.open(null);
    }

    /** Item slots backed by a resource handler. Each call is its own transaction. */
    record ResourceSlots(ResourceHandler<ItemResource> h) implements Slots {
        public int getSlots() {
            return h.size();
        }

        public ItemStack getStackInSlot(int slot) {
            ItemResource r = h.getResource(slot);
            return r.isEmpty() ? ItemStack.EMPTY : r.toStack(h.getAmountAsInt(slot));
        }

        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack.isEmpty()) return stack;
            try (Transaction tx = open()) {
                int in = h.insert(slot, ItemResource.of(stack), stack.getCount(), tx);
                if (!simulate) tx.commit();
                return stack.copyWithCount(stack.getCount() - in);
            }
        }

        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            ItemResource r = h.getResource(slot);
            if (r.isEmpty() || amount <= 0) return ItemStack.EMPTY;
            try (Transaction tx = open()) {
                int out = h.extract(slot, r, amount, tx);
                if (!simulate) tx.commit();
                return out <= 0 ? ItemStack.EMPTY : r.toStack(out);
            }
        }

        public int getSlotLimit(int slot) {
            return h.getCapacityAsInt(slot, h.getResource(slot));
        }

        public boolean isItemValid(int slot, ItemStack stack) {
            return h.isValid(slot, ItemResource.of(stack));
        }

        @Override
        public int room(ItemStack type, int want) {
            if (want <= 0 || type.isEmpty()) return 0;
            try (Transaction tx = open()) {
                return h.insert(ItemResource.of(type), want, tx); // never committed: only counts what fits
            }
        }
    }

    /** Insert allowed, extract blocked. */
    @javax.annotation.ParametersAreNonnullByDefault
    @net.minecraft.MethodsReturnNonnullByDefault
    record Guarded(ResourceHandler<ItemResource> inner, Runnable changed) implements ResourceHandler<ItemResource> {
        public int size() {
            return inner.size();
        }

        public ItemResource getResource(int index) {
            return inner.getResource(index);
        }

        public long getAmountAsLong(int index) {
            return inner.getAmountAsLong(index);
        }

        public long getCapacityAsLong(int index, ItemResource resource) {
            return inner.getCapacityAsLong(index, resource);
        }

        public boolean isValid(int index, ItemResource resource) {
            return inner.isValid(index, resource);
        }

        public int insert(int index, ItemResource resource, int amount, TransactionContext transaction) {
            int accepted = inner.insert(index, resource, amount, transaction);
            // Re-read on the next tick after the transaction commits or rolls back.
            if (accepted > 0) changed.run();
            return accepted;
        }

        public int extract(int index, ItemResource resource, int amount, TransactionContext transaction) {
            return 0;
        }
    }
}
