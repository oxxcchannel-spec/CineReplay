package ru.pechenkanow.cinereplay.replay;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Очищает мир клиента "на месте" (без отключения): сущности, чанки, таблист, скорборд, боссбары.
 * После этого на чистый мир накатывается снимок.
 */
final class WorldReset {
    private WorldReset() {
    }

    static void reset(Minecraft mc, ClientPacketListener cpl, UUID cameraUuid, ResourceKey<Level> dimension,
                      CommonPlayerSpawnInfo spawnInfo, ChunkPos viewCenter, Consumer<Packet<?>> handle) {
        ClientLevel level = mc.level;
        if (level == null) return;

        if (spawnInfo != null && !level.dimension().equals(dimension)) {
            // Другое измерение - клиент сам создаст новый пустой мир
            handle.accept(new ClientboundRespawnPacket(spawnInfo, (byte) 0));
            level = mc.level;
        } else {
            // Сущности (кроме камеры)
            List<Integer> ids = new ArrayList<>();
            for (Entity e : level.entitiesForRendering()) {
                if (e != mc.player) ids.add(e.getId());
            }
            if (!ids.isEmpty()) {
                int[] arr = new int[ids.size()];
                for (int i = 0; i < arr.length; i++) arr[i] = ids.get(i);
                handle.accept(new ClientboundRemoveEntitiesPacket(arr));
            }
            // Чанки
            ChunkPos c = viewCenter != null ? viewCenter : (mc.player != null ? mc.player.chunkPosition() : new ChunkPos(0, 0));
            int r = 40;
            List<ChunkPos> loaded = new ArrayList<>();
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    LevelChunk chunk = level.getChunkSource().getChunk(c.x + dx, c.z + dz, ChunkStatus.FULL, false);
                    if (chunk != null) loaded.add(chunk.getPos());
                }
            }
            for (ChunkPos pos : loaded) handle.accept(new ClientboundForgetLevelChunkPacket(pos));
        }
        if (level == null) return;

        // Таблист (кроме камеры)
        List<UUID> remove = new ArrayList<>();
        for (PlayerInfo info : cpl.getOnlinePlayers()) {
            UUID id = info.getProfile().id();
            if (!id.equals(cameraUuid)) remove.add(id);
        }
        if (!remove.isEmpty()) handle.accept(new ClientboundPlayerInfoRemovePacket(remove));

        // Скорборд
        Scoreboard sb = level.getScoreboard();
        for (PlayerTeam team : new ArrayList<>(sb.getPlayerTeams())) {
            handle.accept(ClientboundSetPlayerTeamPacket.createRemovePacket(team));
        }
        for (Objective obj : new ArrayList<>(sb.getObjectives())) {
            handle.accept(new ClientboundSetObjectivePacket(obj, ClientboundSetObjectivePacket.METHOD_REMOVE));
        }

        // Интерфейс
        try {
            mc.gui.getBossOverlay().reset();
            mc.gui.clearTitles();
        } catch (Throwable ignored) {
        }
    }
}
