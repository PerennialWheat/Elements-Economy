package com.tac5studios.elementseconomy.compat.v3;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.tac5studios.elementseconomy.compat.Compat;
import com.tac5studios.elementseconomy.compat.Profile;
import com.tac5studios.elementseconomy.shop.ShopCapabilities;
import com.tac5studios.elementseconomy.shop.ShopContainers;
import com.tac5studios.elementseconomy.shop.Slots;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Unit;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/** Minecraft 1.21.3 - 1.21.4. */
public class Compat3 implements Compat {

    @Override
    public void moveTo(Entity e, double x, double y, double z, float yaw, float pitch) {
        e.moveTo(x, y, z, yaw, pitch);
    }

    @Override
    public CompoundTag saveEntity(Entity e, HolderLookup.Provider registries) {
        return e.saveWithoutId(new CompoundTag());
    }

    @Override
    public void loadEntity(Entity e, CompoundTag tag, HolderLookup.Provider registries) {
        e.load(tag);
    }

    @Override
    public Tag displayText(Component text, HolderLookup.Provider registries) {
        return StringTag.valueOf(Component.Serializer.toJson(text, registries));
    }

    @Override
    public ClickEvent runCommand(String command) {
        return new ClickEvent(ClickEvent.Action.RUN_COMMAND, command);
    }

    @Override
    public ClickEvent suggestCommand(String command) {
        return new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command);
    }

    @Override
    public HoverEvent showText(Component text) {
        return new HoverEvent(HoverEvent.Action.SHOW_TEXT, text);
    }

    @Override
    public boolean hasOp(ServerPlayer player, int level) {
        return player.hasPermissions(level);
    }

    @Override
    public boolean hasOp(CommandSourceStack source, int level) {
        return source.hasPermission(level);
    }

    @Override
    public void notifySound(ServerPlayer player, SoundEvent sound, SoundSource source, float volume, float pitch) {
        player.playNotifySound(sound, source, volume, pitch);
    }

    @Override
    public void hideTooltip(ItemStack s) {
        s.set(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
    }

    @Override
    public void hideExtraTooltip(ItemStack s) {
        s.set(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
    }

    @Override
    public int nbtInt(CompoundTag t, String key) {
        return t.getInt(key);
    }

    @Override
    public ResolvableProfile headProfile(UUID id, String name) {
        return new ResolvableProfile(new GameProfile(id, name));
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, String name) {
        var cache = server.getProfileCache();
        return cache == null ? Optional.empty() : cache.get(name).map(Compat3::of);
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, UUID id) {
        var cache = server.getProfileCache();
        return cache == null ? Optional.empty() : cache.get(id).map(Compat3::of);
    }

    @Override
    public Collection<Profile> profileArgs(CommandContext<CommandSourceStack> c, String arg) throws CommandSyntaxException {
        return GameProfileArgument.getGameProfiles(c, arg).stream().map(Compat3::of).toList();
    }

    static Profile of(GameProfile g) {
        return new Profile(g.getId(), g.getName());
    }

    @Override
    public @Nullable Slots blockSlots(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be, @Nullable Container container) {
        IItemHandler h = handler(level, pos, state, be, container);
        return h == null ? null : new HandlerSlots(h);
    }

    @Override
    public Slots playerSlots(ServerPlayer p) {
        return new HandlerSlots(new PlayerMainInvWrapper(p.getInventory()));
    }

    @Override
    public void registerShopLock(RegisterCapabilitiesEvent e, Block[] blocks) {
        e.registerBlock(Capabilities.ItemHandler.BLOCK, (level, pos, state, be, side) -> {
            if (!ShopCapabilities.locked(level, pos, state, be)) return null;
            IItemHandler inner = ShopContainers.raw(() -> handler(level, pos, state, be, ShopContainers.container(level, pos, state, be)));
            return inner == null ? null : new Guarded(inner, com.tac5studios.elementseconomy.shop.StockChanges.insertion(level, ShopCapabilities.controller(be, pos)));
        }, blocks);
    }

    @Nullable
    private static IItemHandler handler(Level level, BlockPos pos, BlockState state, @Nullable BlockEntity be, @Nullable Container container) {
        IItemHandler h = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, null);
        if (h != null) return h;
        return container == null ? null : new InvWrapper(container);
    }

    /** Item slots backed by an item handler. */
    public record HandlerSlots(IItemHandler h) implements Slots {
        public int getSlots() {
            return h.getSlots();
        }

        public ItemStack getStackInSlot(int slot) {
            return h.getStackInSlot(slot);
        }

        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return h.insertItem(slot, stack, simulate);
        }

        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return h.extractItem(slot, amount, simulate);
        }

        public int getSlotLimit(int slot) {
            return h.getSlotLimit(slot);
        }

        public boolean isItemValid(int slot, ItemStack stack) {
            return h.isItemValid(slot, stack);
        }
    }

    /** Insert allowed, extract blocked. */
    @javax.annotation.ParametersAreNonnullByDefault
    @net.minecraft.MethodsReturnNonnullByDefault
    public record Guarded(IItemHandler inner, Runnable changed) implements IItemHandler {
        public int getSlots() {
            return inner.getSlots();
        }

        public ItemStack getStackInSlot(int slot) {
            return inner.getStackInSlot(slot);
        }

        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            int before = stack.getCount();
            ItemStack rest = inner.insertItem(slot, stack, simulate);
            if (!simulate && rest.getCount() < before) changed.run();
            return rest;
        }

        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return ItemStack.EMPTY;
        }

        public int getSlotLimit(int slot) {
            return inner.getSlotLimit(slot);
        }

        public boolean isItemValid(int slot, ItemStack stack) {
            return inner.isItemValid(slot, stack);
        }
    }
}
