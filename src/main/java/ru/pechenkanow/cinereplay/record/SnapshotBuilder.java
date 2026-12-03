package ru.pechenkanow.cinereplay.record;

import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.*;

/**
 * Строит "снимок" текущего состояния мира в виде пакетов.
 * Нужен, когда запись начинается не с момента входа на сервер (как во Flashback).
 */
public final class SnapshotBuilder {
    private SnapshotBuilder() {
    }

    /** Пакеты, описывающие появление сущности со всеми её данными. */
    public static void entitySpawn(Entity e, List<Packet<? super ClientGamePacketListener>> out) {
        int data = 0;
        if (e instanceof HangingEntity h) {
            data = h.getDirection().get3DDataValue();
        } else if (e instanceof FallingBlockEntity fb) {
            data = Block.getId(fb.getBlockState());
        } else if (e instanceof Projectile p) {
            Entity owner = p.getOwner();
            data = owner == null ? 0 : owner.getId();
        }
        // Если сущность ещё "доезжает" до позиции из пакета - берём целевую позицию
        double x = e.getX(), y = e.getY(), z = e.getZ();
        float xRot = e.getXRot(), yRot = e.getYRot();
        var interp = e.getInterpolation();
        if (interp != null && interp.hasActiveInterpolation()) {
            var target = interp.position();
            x = target.x;
            y = target.y;
            z = target.z;
            xRot = interp.xRot();
            yRot = interp.yRot();
        }
        out.add(new ClientboundAddEntityPacket(e.getId(), e.getUUID(), x, y, z,
                xRot, yRot, e.getType(), data, e.getDeltaMovement(), e.getYHeadRot()));

        List<SynchedEntityData.DataValue<?>> values = e.getEntityData().getNonDefaultValues();
        if (values != null && !values.isEmpty()) {
            out.add(new ClientboundSetEntityDataPacket(e.getId(), values));
        }
        if (e instanceof LivingEntity living) {
            List<Pair<EquipmentSlot, ItemStack>> eq = new ArrayList<>();
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                ItemStack st = living.getItemBySlot(slot);
                if (!st.isEmpty()) eq.add(Pair.of(slot, st.copy()));
            }
            if (!eq.isEmpty()) out.add(new ClientboundSetEquipmentPacket(e.getId(), eq));
            try {
                var attrs = living.getAttributes().getSyncableAttributes();
                if (!attrs.isEmpty()) out.add(new ClientboundUpdateAttributesPacket(e.getId(), attrs));
            } catch (Throwable ignored) {
            }
            out.add(new ClientboundRotateHeadPacket(e, net.minecraft.util.Mth.packDegrees(e.getYHeadRot())));
        }
    }

    /**
     * Пакет информации об игроке (таблист), без чат-сессии.
     */
    public static ClientboundPlayerInfoUpdatePacket playerInfo(ClientPacketListener conn, Collection<PlayerInfo> infos) {
        EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions = EnumSet.of(
                ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LIST_ORDER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_HAT);
        Collection<PlayerInfo> listed = conn.getListedOnlinePlayers();
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), conn.registryAccess());
        buf.writeEnumSet(actions, ClientboundPlayerInfoUpdatePacket.Action.class);
        buf.writeVarInt(infos.size());
        for (PlayerInfo info : infos) {
            buf.writeUUID(info.getProfile().id());
            // ADD_PLAYER
            ByteBufCodecs.PLAYER_NAME.encode(buf, info.getProfile().name());
            ByteBufCodecs.GAME_PROFILE_PROPERTIES.encode(buf, info.getProfile().properties());
            // UPDATE_GAME_MODE
            buf.writeVarInt(info.getGameMode().getId());
            // UPDATE_LISTED
            buf.writeBoolean(listed.contains(info));
            // UPDATE_LATENCY
            buf.writeVarInt(info.getLatency());
            // UPDATE_DISPLAY_NAME
            FriendlyByteBuf.writeNullable(buf, info.getTabListDisplayName(), ComponentSerialization.TRUSTED_STREAM_CODEC);
            // UPDATE_LIST_ORDER
            buf.writeVarInt(info.getTabListOrder());
            // UPDATE_HAT
            buf.writeBoolean(info.showHat());
        }
        return ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.decode(buf);
    }

    /**
     * Запись таблиста для одного профиля (используется для камеры в реплее).
     */
    public static ClientboundPlayerInfoUpdatePacket singleInfo(net.minecraft.core.RegistryAccess access,
                                                               com.mojang.authlib.GameProfile profile,
                                                               net.minecraft.world.level.GameType mode, boolean listed) {
        EnumSet<ClientboundPlayerInfoUpdatePacket.Action> actions = EnumSet.of(
                ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED);
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
        buf.writeEnumSet(actions, ClientboundPlayerInfoUpdatePacket.Action.class);
        buf.writeVarInt(1);
        buf.writeUUID(profile.id());
        ByteBufCodecs.PLAYER_NAME.encode(buf, profile.name());
        ByteBufCodecs.GAME_PROFILE_PROPERTIES.encode(buf, profile.properties());
        buf.writeVarInt(mode.getId());
        buf.writeBoolean(listed);
        return ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.decode(buf);
    }

    /**
     * Полный снимок мира: игроки, время, погода, граница, скорборд, чанки, сущности.
     * Пакет логина сюда не входит - его пишет Recorder.
     */
    public static List<Packet<? super ClientGamePacketListener>> build(Minecraft mc, int chunkRadius) {
        return build(mc, chunkRadius, null, true);
    }

    /**
     * @param centerOverride центр хранилища чанков (в реплее это позиция записавшего игрока, а не камеры)
     * @param loadStart      добавить событие "чанки загружены" (нужно при старте записи)
     */
    public static List<Packet<? super ClientGamePacketListener>> build(Minecraft mc, int chunkRadius, ChunkPos centerOverride, boolean loadStart) {
        return build(mc, chunkRadius, centerOverride, loadStart, true);
    }

    public static List<Packet<? super ClientGamePacketListener>> build(Minecraft mc, int chunkRadius, ChunkPos centerOverride,
                                                                     boolean loadStart, boolean includeChunks) {
        List<Packet<? super ClientGamePacketListener>> out = new ArrayList<>();
        ClientLevel level = mc.level;
        ClientPacketListener conn = mc.getConnection();
        if (level == null || conn == null || mc.player == null) return out;

        // Таблист
        Collection<PlayerInfo> infos = new ArrayList<>(conn.getOnlinePlayers());
        if (!infos.isEmpty()) {
            try {
                out.add(playerInfo(conn, infos));
            } catch (Throwable t) {
                ru.pechenkanow.cinereplay.CineReplay.LOGGER.warn("Не удалось записать таблист в снимок", t);
            }
        }

        // Время и погода
        out.add(new ClientboundSetTimePacket(level.getGameTime(), level.getDayTime(), true));
        if (level.isRaining()) {
            out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.START_RAINING, 0));
            out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, level.getRainLevel(1f)));
            out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, level.getThunderLevel(1f)));
        } else {
            out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.STOP_RAINING, 0));
        }
        out.add(new ClientboundInitializeBorderPacket(level.getWorldBorder()));

        // Скорборд и команды
        try {
            Scoreboard sb = level.getScoreboard();
            for (Objective obj : sb.getObjectives()) {
                out.add(new ClientboundSetObjectivePacket(obj, ClientboundSetObjectivePacket.METHOD_ADD));
                for (PlayerScoreEntry e : sb.listPlayerScores(obj)) {
                    out.add(new ClientboundSetScorePacket(e.owner(), obj.getName(), e.value(),
                            Optional.ofNullable(e.display()), Optional.ofNullable(e.numberFormatOverride())));
                }
            }
            for (DisplaySlot slot : DisplaySlot.values()) {
                Objective obj = sb.getDisplayObjective(slot);
                if (obj != null) out.add(new ClientboundSetDisplayObjectivePacket(slot, obj));
            }
            for (PlayerTeam team : sb.getPlayerTeams()) {
                out.add(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
            }
        } catch (Throwable t) {
            ru.pechenkanow.cinereplay.CineReplay.LOGGER.warn("Скорборд не попал в снимок", t);
        }

        // Чанки вокруг игрока
        ChunkPos center = centerOverride != null ? centerOverride : mc.player.chunkPosition();
        out.add(new ClientboundSetChunkCacheCenterPacket(center.x, center.z));
        int r = includeChunks ? Math.min(chunkRadius + 3, 40) : -1;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(center.x + dx, center.z + dz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) continue;
                try {
                    out.add(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
                } catch (Throwable t) {
                    ru.pechenkanow.cinereplay.CineReplay.LOGGER.debug("Чанк {} пропущен", chunk.getPos(), t);
                }
            }
        }

        // Сущности (кроме своего игрока - его пишет SelfRecorder)
        List<Entity> vehicles = new ArrayList<>();
        for (Entity e : level.entitiesForRendering()) {
            if (e == mc.player || e.isRemoved()) continue;
            List<Packet<? super ClientGamePacketListener>> spawn = new ArrayList<>();
            try {
                entitySpawn(e, spawn);
                out.add(new ClientboundBundlePacket(spawn));
            } catch (Throwable t) {
                ru.pechenkanow.cinereplay.CineReplay.LOGGER.debug("Сущность {} пропущена", e, t);
            }
            if (!e.getPassengers().isEmpty()) vehicles.add(e);
        }
        for (Entity v : vehicles) {
            out.add(new ClientboundSetPassengersPacket(v));
        }

        if (loadStart) out.add(new ClientboundGameEventPacket(ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START, 0));
        return out;
    }
}
