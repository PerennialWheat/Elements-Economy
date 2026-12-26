package com.tac5studios.elementseconomy.compat.v26;

import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.Permission;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.tac5studios.elementseconomy.compat.Compat;
import com.tac5studios.elementseconomy.compat.Profile;
import com.tac5studios.elementseconomy.shop.ShopCapabilities;
import com.tac5studios.elementseconomy.shop.ShopContainers;
import com.tac5studios.elementseconomy.shop.Slots;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.transfer.ResourceHandler;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.item.PlayerInventoryWrapper;
import net.neoforged.neoforge.transfer.item.VanillaContainerWrapper;
import net.neoforged.neoforge.transfer.transaction.Transaction;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;
import org.jetbrains.annotations.Nullable;

/** Minecraft 1.21.11. */
@SuppressWarnings("unused") // loaded by name in V
public class Compat26 implements Compat {

    /** The lines that hiding the extra tooltip used to cover. */
    private static final List<DataComponentType<?>> EXTRA = List.of(
            DataComponents.ATTRIBUTE_MODIFIERS, DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS,
            DataComponents.UNBREAKABLE, DataComponents.DYED_COLOR, DataComponents.TRIM, DataComponents.CAN_BREAK,
            DataComponents.CAN_PLACE_ON, DataComponents.JUKEBOX_PLAYABLE, DataComponents.POTION_CONTENTS,
            DataComponents.BANNER_PATTERNS, DataComponents.CONTAINER, DataComponents.BUNDLE_CONTENTS,
            DataComponents.FIREWORKS, DataComponents.FIREWORK_EXPLOSION);

    static Transaction open() {
        return Transaction.open(null);
    }

    @Override
    public void moveTo(Entity e, double x, double y, double z, float yaw, float pitch) {
        e.snapTo(x, y, z, yaw, pitch);
    }

    @Override
    public CompoundTag saveEntity(Entity e, HolderLookup.Provider registries) {
        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        e.saveWithoutId(out);
        return out.buildResult();
    }

    @Override
    public void loadEntity(Entity e, CompoundTag tag, HolderLookup.Provider registries) {
        e.load(TagValueInput.create(ProblemReporter.DISCARDING, registries, tag));
    }

    @Override
    public Tag displayText(Component text, HolderLookup.Provider registries) {
        return ComponentSerialization.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), text).getOrThrow();
    }

    @Override
    public ClickEvent runCommand(String command) {
        return new ClickEvent.RunCommand(command);
    }

    @Override
    public ClickEvent suggestCommand(String command) {
        return new ClickEvent.SuggestCommand(command);
    }

    @Override
    public HoverEvent showText(Component text) {
        return new HoverEvent.ShowText(text);
    }

    @Override
    public boolean hasOp(ServerPlayer player, int level) {
        return opLevel(player.permissions(), level);
    }

    @Override
    public boolean hasOp(CommandSourceStack source, int level) {
        return opLevel(source.permissions(), level);
    }

    /** Op levels are checked through permission sets from 1.21.11 on. */
    private static boolean opLevel(PermissionSet permissions, int level) {
        return permissions.hasPermission(new Permission.HasCommandLevel(PermissionLevel.byId(level)));
    }

    @Override
    public void notifySound(ServerPlayer player, SoundEvent sound, SoundSource source, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), source,
                player.getX(), player.getY(), player.getZ(), volume, pitch, player.getRandom().nextLong()));
    }

    @Override
    public void hideTooltip(ItemStack s) {
        s.set(DataComponents.TOOLTIP_DISPLAY, new TooltipDisplay(true, TooltipDisplay.DEFAULT.hiddenComponents()));
    }

    @Override
    public void hideExtraTooltip(ItemStack s) {
        TooltipDisplay d = s.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT);
        for (DataComponentType<?> type : EXTRA) d = d.withHidden(type, true);
        s.set(DataComponents.TOOLTIP_DISPLAY, d);
    }

    @Override
    public int nbtInt(CompoundTag t, String key) {
        return t.getIntOr(key, 0);
    }

    @Override
    public ResolvableProfile headProfile(UUID id, String name) {
        return ResolvableProfile.createResolved(new GameProfile(id, name));
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, String name) {
        return server.services().nameToIdCache().get(name).map(Compat26::of);
    }

    @Override
    public Optional<Profile> cached(MinecraftServer server, UUID id) {
        return server.services().nameToIdCache().get(id).map(Compat26::of);
    }

    @Override
    public Collection<Profile> profileArgs(CommandContext<CommandSourceStack> c, String arg) throws CommandSyntaxException {
        return GameProfileArgument.getGameProfiles(c, arg).stream().map(Compat26::of).toList();
    }

    // ---------- items ----------

    private static Profile of(NameAndId n) {
        return new Profile(n.id(), n.name());
    }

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

    /** Insert allowed, extract blocked. */
    @org.jspecify.annotations.NullMarked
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

}
