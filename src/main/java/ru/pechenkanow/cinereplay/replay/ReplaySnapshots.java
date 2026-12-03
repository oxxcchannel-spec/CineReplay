package ru.pechenkanow.cinereplay.replay;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.net.PacketCodec;
import ru.pechenkanow.cinereplay.record.SnapshotBuilder;

import java.io.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Снимки мира, которые делаются прямо во время просмотра.
 * Перемотка назад = сбросить мир на месте + применить ближайший снимок + домотать несколько секунд.
 * Никакого переподключения и экрана загрузки.
 */
final class ReplaySnapshots {
    static final class Snapshot {
        final long timeMs;
        final long readerPos;
        final Object listener;
        final ResourceKey<Level> dimension;
        final CommonPlayerSpawnInfo spawnInfo;
        final int recordedPlayerId;
        final int chunkRadius;
        final ChunkPos center;
        volatile byte[] compressed;

        Snapshot(long timeMs, long readerPos, Object listener, ResourceKey<Level> dimension, CommonPlayerSpawnInfo spawnInfo,
                 int recordedPlayerId, int chunkRadius, ChunkPos center) {
            this.timeMs = timeMs;
            this.readerPos = readerPos;
            this.listener = listener;
            this.dimension = dimension;
            this.spawnInfo = spawnInfo;
            this.recordedPlayerId = recordedPlayerId;
            this.chunkRadius = chunkRadius;
            this.center = center;
        }

        boolean ready() {
            return compressed != null;
        }

        /** Распаковать в список записей (kind, data). */
        List<ReplayFile.Entry> entries() throws IOException {
            List<ReplayFile.Entry> out = new ArrayList<>();
            try (DataInputStream in = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(compressed)))) {
                while (true) {
                    byte kind;
                    try {
                        kind = in.readByte();
                    } catch (EOFException e) {
                        break;
                    }
                    int len = in.readInt();
                    byte[] d = new byte[len];
                    in.readFully(d);
                    out.add(new ReplayFile.Entry(timeMs, kind, d));
                }
            }
            return out;
        }
    }

    private final List<Snapshot> list = new ArrayList<>();
    /** Кэш закодированных чанков: неизменённые чанки не кодируются заново (снимок в разы быстрее). */
    private final java.util.Map<Long, byte[]> chunkCache = new java.util.HashMap<>();
    private final java.util.Set<Long> dirtyChunks = new java.util.HashSet<>();

    /** Чанк изменился (пришёл пакет блоков/света/чанка) - его надо будет закодировать заново. */
    void markDirty(int x, int z) {
        dirtyChunks.add(net.minecraft.world.level.ChunkPos.asLong(x, z));
    }

    /** После перемотки со снимка кэш недействителен (состояние мира "откатилось"). */
    void clearChunkCache() {
        chunkCache.clear();
        dirtyChunks.clear();
    }
    private final ExecutorService compressor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CineReplay-Snapshot");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    synchronized void clear() {
        list.clear();
        chunkCache.clear();
        dirtyChunks.clear();
    }

    synchronized int count() {
        return list.size();
    }

    synchronized List<Long> times() {
        List<Long> t = new ArrayList<>();
        for (Snapshot s : list) t.add(s.timeMs);
        return t;
    }

    /** Есть ли снимок недалеко от этого времени. */
    synchronized boolean hasNear(long t, long within) {
        for (Snapshot s : list) if (Math.abs(s.timeMs - t) < within) return true;
        return false;
    }

    /** Лучший готовый снимок не позже t для текущего соединения. */
    synchronized Snapshot best(long t, Object listener) {
        Snapshot best = null;
        for (Snapshot s : list) {
            if (s.timeMs <= t && s.listener == listener && s.ready() && (best == null || s.timeMs > best.timeMs)) best = s;
        }
        return best;
    }

    /**
     * Сделать снимок текущего состояния мира.
     */
    void take(Minecraft mc, ClientPacketListener cpl, long timeMs, long readerPos, CommonPlayerSpawnInfo spawn,
              int recordedPlayerId, int chunkRadius, ChunkPos center) {
        if (mc.level == null) return;
        long t0 = System.nanoTime();
        List<Packet<? super ClientGamePacketListener>> packets = SnapshotBuilder.build(mc, Math.min(chunkRadius + 1, 34), center, false, false);
        // Кодируем сразу (данные сущностей могут измениться), сжимаем в фоне
        ByteArrayOutputStream raw = new ByteArrayOutputStream(1 << 20);
        DataOutputStream out = new DataOutputStream(raw);
        var codec = PacketCodec.play(cpl.registryAccess());
        int reused = 0, encoded = 0;
        try {
            // Сначала центр хранилища и чанки (из кэша, если чанк не менялся)
            byte[] centerPkt = safeEncode(codec, new net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket(center.x, center.z));
            if (centerPkt != null) write(out, ReplayFormat.KIND_PLAY, centerPkt);
            int r = Math.min(Math.min(chunkRadius + 1, 34) + 3, 40);
            java.util.Set<Long> seen = new java.util.HashSet<>();
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    var chunk = mc.level.getChunkSource().getChunk(center.x + dx, center.z + dz,
                            net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
                    if (chunk == null || chunk.isEmpty()) continue;
                    long key = chunk.getPos().toLong();
                    seen.add(key);
                    byte[] d = dirtyChunks.contains(key) ? null : chunkCache.get(key);
                    if (d == null) {
                        try {
                            d = safeEncode(codec, new net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket(
                                    chunk, mc.level.getLightEngine(), null, null));
                        } catch (Throwable t) {
                            d = null;
                        }
                        if (d != null) chunkCache.put(key, d);
                        encoded++;
                    } else {
                        reused++;
                    }
                    if (d != null) write(out, ReplayFormat.KIND_PLAY, d);
                }
            }
            dirtyChunks.clear();
            chunkCache.keySet().retainAll(seen);
            for (Packet<?> p : packets) {
                if (p instanceof BundlePacket<?> b) {
                    write(out, ReplayFormat.KIND_BUNDLE_START, new byte[0]);
                    for (Packet<?> sub : b.subPackets()) {
                        byte[] d = safeEncode(codec, sub);
                        if (d != null) write(out, ReplayFormat.KIND_PLAY, d);
                    }
                    write(out, ReplayFormat.KIND_BUNDLE_END, new byte[0]);
                } else {
                    byte[] d = safeEncode(codec, p);
                    if (d != null) write(out, ReplayFormat.KIND_PLAY, d);
                }
            }
        } catch (IOException e) {
            return;
        }
        Snapshot s = new Snapshot(timeMs, readerPos, cpl, mc.level.dimension(), spawn, recordedPlayerId, chunkRadius, center);
        byte[] rawBytes = raw.toByteArray();
        synchronized (this) {
            list.add(s);
            list.sort(Comparator.comparingLong(x -> x.timeMs));
        }
        compressor.execute(() -> {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(rawBytes.length / 3 + 1024);
                Deflater def = new Deflater(1);
                try (DeflaterOutputStream dos = new DeflaterOutputStream(bos, def)) {
                    dos.write(rawBytes);
                } finally {
                    def.end();
                }
                s.compressed = bos.toByteArray();
                trimMemory();
            } catch (Throwable t) {
                synchronized (this) {
                    list.remove(s);
                }
            }
        });
        CineReplay.LOGGER.debug("Снимок реплея {} мс: {} пакетов, чанков новых {} / из кэша {}, {} КБ, {} мс", timeMs, packets.size(),
                encoded, reused, rawBytes.length / 1024, (System.nanoTime() - t0) / 1_000_000);
    }

    private static void write(DataOutputStream out, byte kind, byte[] d) throws IOException {
        out.writeByte(kind);
        out.writeInt(d.length);
        out.write(d);
    }

    private static byte[] safeEncode(net.minecraft.network.ProtocolInfo<?> codec, Packet<?> p) {
        try {
            return PacketCodec.encode(codec, p);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Держим снимки в пределах лимита памяти: выкидываем те, что стоят ближе всего к соседям. */
    private synchronized void trimMemory() {
        long limit = Math.max(64, CineConfig.get().snapshotMemoryMb) * 1024L * 1024L;
        while (true) {
            long total = 0;
            for (Snapshot s : list) if (s.compressed != null) total += s.compressed.length;
            if (total <= limit || list.size() <= 2) return;
            int victim = 1;
            long bestGap = Long.MAX_VALUE;
            for (int i = 1; i < list.size() - 1; i++) {
                long gap = list.get(i + 1).timeMs - list.get(i - 1).timeMs;
                if (gap < bestGap) {
                    bestGap = gap;
                    victim = i;
                }
            }
            list.remove(victim);
        }
    }
}
