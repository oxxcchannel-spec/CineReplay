package ru.pechenkanow.cinereplay.record;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.net.PacketCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * Следит за "живым" соединением клиента с сервером:
 * хранит пакеты фазы конфигурации (реестры, теги и т.д.) и последнее состояние логина,
 * чтобы запись можно было начать в любой момент.
 */
public final class LiveConnectionTracker {
    private static Connection current;
    private static ConnectionProtocol lastProtocol;
    private static final List<byte[]> configCache = new ArrayList<>();
    private static volatile ClientboundLoginPacket lastLogin;
    private static volatile CommonPlayerSpawnInfo lastSpawn;
    private static volatile int chunkRadius = 8;
    private static volatile int simulationDistance = 8;

    private LiveConnectionTracker() {
    }

    /** Вызывается из ConnectionMixin для каждого входящего пакета клиента (сетевой поток). */
    public static void onPacket(Connection connection, PacketListener listener, Packet<?> packet) {
        ConnectionProtocol proto = listener.protocol();
        synchronized (configCache) {
            if (connection != current) {
                current = connection;
                configCache.clear();
                lastProtocol = null;
                lastLogin = null;
                lastSpawn = null;
            }
            if (proto == ConnectionProtocol.CONFIGURATION) {
                if (lastProtocol != ConnectionProtocol.CONFIGURATION) {
                    configCache.clear();
                }
                lastProtocol = proto;
                byte[] data;
                try {
                    data = PacketCodec.encode(PacketCodec.config(), packet);
                } catch (Throwable t) {
                    CineReplay.LOGGER.warn("Не удалось закодировать пакет конфигурации {}", packet.getClass().getSimpleName(), t);
                    return;
                }
                configCache.add(data);
                Recorder.get().onConfigPacket(data);
                return;
            }
            lastProtocol = proto;
        }
        if (proto != ConnectionProtocol.PLAY || !(listener instanceof ClientPacketListener cpl)) return;

        if (packet instanceof ClientboundLoginPacket login) {
            lastLogin = login;
            lastSpawn = login.commonPlayerSpawnInfo();
            chunkRadius = login.chunkRadius();
            simulationDistance = login.simulationDistance();
            Recorder rec = Recorder.get();
            if (!rec.isRecording()) {
                Minecraft mc = Minecraft.getInstance();
                boolean sp = mc.hasSingleplayerServer();
                CineConfig cfg = CineConfig.get();
                if ((sp && cfg.autoRecordSingleplayer) || (!sp && cfg.autoRecordMultiplayer)) {
                    rec.startFromJoin();
                }
            }
        } else if (packet instanceof ClientboundRespawnPacket respawn) {
            lastSpawn = respawn.commonPlayerSpawnInfo();
        } else if (packet instanceof ClientboundSetChunkCacheRadiusPacket r) {
            chunkRadius = r.getRadius();
        } else if (packet instanceof ClientboundSetSimulationDistancePacket s) {
            simulationDistance = s.simulationDistance();
        }
        Recorder.get().onPlayPacket(cpl, packet);
    }

    public static List<byte[]> configCacheCopy() {
        synchronized (configCache) {
            return new ArrayList<>(configCache);
        }
    }

    public static ClientboundLoginPacket lastLogin() {
        return lastLogin;
    }

    public static CommonPlayerSpawnInfo lastSpawnInfo() {
        return lastSpawn;
    }

    public static int chunkRadius() {
        return chunkRadius;
    }

    public static int simulationDistance() {
        return simulationDistance;
    }
}
