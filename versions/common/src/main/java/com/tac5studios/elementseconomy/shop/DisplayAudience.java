package com.tac5studios.elementseconomy.shop;

import com.tac5studios.elementseconomy.core.ShopSettingsImpl;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Server-thread tracking for one detached vanilla display. Its constructor reserves a normal entity ID. */
final class DisplayAudience {
    private final List<ServerPlayer> viewers = new ArrayList<>();
    private int id;
    private Vec3 position;

    void sync(ServerLevel level, Display display, Map<ServerPlayer, Boolean> hidden) {
        if (display == null) {
            clear();
            return;
        }
        // Re-pair on a move, including a sign height change. No version-specific teleport packet.
        if (id != display.getId() || !display.position().equals(position)) {
            clear();
            id = display.getId();
            position = display.position();
        }

        var data = display.getEntityData();
        var dirty = data.packDirty();
        var update = dirty == null ? null : new ClientboundSetEntityDataPacket(id, dirty);
        ClientboundBundlePacket spawn = null;
        var server = level.getServer();
        int range = server.getScaledTrackingDistance(display.getType().clientTrackingRange() * 16);
        int view = server.getPlayerList().getViewDistance();
        for (var player : level.players()) {
            int distance = Math.min(range, 16 * Math.clamp(player.requestedViewDistance(), 2, view));
            if (!tracked(player, display, distance)
                    || (display instanceof Display.ItemDisplay
                    && hidden.computeIfAbsent(player, p -> ShopSettingsImpl.previewHidden(p.getUUID())))) {
                hide(player);
            } else if (!viewers.contains(player)) {
                if (spawn == null) spawn = spawn(display);
                player.connection.send(spawn);
                viewers.add(player);
            } else if (update != null) {
                player.connection.send(update);
            }
        }
    }

    // Mirror vanilla horizontal tracking and wait until the chunk packet has been sent.
    private static boolean tracked(ServerPlayer player, Display display, int range) {
        double dx = player.getX() - display.getX();
        double dz = player.getZ() - display.getZ();
        var chunk = display.chunkPosition();
        // ChunkPos packing has different names across the supported game versions.
        long key = Integer.toUnsignedLong(chunk.getMinBlockX() >> 4) | ((long) (chunk.getMinBlockZ() >> 4) << 32);
        return dx * dx + dz * dz <= (double) range * range
                && player.getChunkTrackingView().contains(chunk)
                && !player.connection.chunkSender.isPending(key)
                && display.broadcastToPlayer(player);
    }

    private static ClientboundBundlePacket spawn(Display display) {
        var add = new ClientboundAddEntityPacket(display.getId(), display.getUUID(),
                display.getX(), display.getY(), display.getZ(), display.getXRot(), display.getYRot(),
                display.getType(), 0, Vec3.ZERO, display.getYRot());
        var values = display.getEntityData().getNonDefaultValues();
        return values == null ? new ClientboundBundlePacket(List.of(add))
                : new ClientboundBundlePacket(List.of(add, new ClientboundSetEntityDataPacket(display.getId(), values)));
    }

    void hide(ServerPlayer player) {
        if (viewers.remove(player)) player.connection.send(new ClientboundRemoveEntitiesPacket(id));
    }

    // Respawn may replace the player object but keep the connection.
    void forget(ServerPlayer player, boolean connected) {
        for (int i = viewers.size() - 1; i >= 0; i--) {
            if (!viewers.get(i).getUUID().equals(player.getUUID())) continue;
            viewers.remove(i);
            if (connected) player.connection.send(new ClientboundRemoveEntitiesPacket(id));
        }
    }

    void clear() {
        if (viewers.isEmpty()) return;
        var remove = new ClientboundRemoveEntitiesPacket(id);
        for (var player : viewers) player.connection.send(remove);
        viewers.clear();
    }
}
