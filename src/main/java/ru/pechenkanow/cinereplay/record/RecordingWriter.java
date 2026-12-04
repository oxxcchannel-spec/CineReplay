package ru.pechenkanow.cinereplay.record;

import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.format.VoiceFrame;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Пишет запись на диск в отдельном потоке.
 * Во время записи данные лежат во временной папке (переживают краш игры),
 * при остановке упаковываются в один файл .crp.
 */
public class RecordingWriter {
    private final Path tempDir;
    private final String baseName;
    private final DataOutputStream packets;
    private final DataOutputStream voice;
    private final ExecutorService executor;
    private volatile boolean closed;
    private volatile long lastTime;
    private volatile IOException error;

    public RecordingWriter(String baseName) throws IOException {
        this.baseName = baseName;
        this.tempDir = ReplayFormat.recordingTempDir().resolve(baseName);
        Files.createDirectories(tempDir);
        this.packets = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempDir.resolve(ReplayFormat.ENTRY_PACKETS)), 1 << 16));
        this.voice = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempDir.resolve(ReplayFormat.ENTRY_VOICE)), 1 << 14));
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "CineReplay-Writer");
            t.setDaemon(true);
            return t;
        });
    }

    public Path tempDir() {
        return tempDir;
    }

    public long lastTime() {
        return lastTime;
    }

    public void writePacket(long timeMs, byte kind, byte[] data) {
        if (closed) return;
        executor.execute(() -> {
            try {
                packets.writeInt((int) timeMs);
                packets.writeByte(kind);
                packets.writeInt(data == null ? 0 : data.length);
                if (data != null) packets.write(data);
                lastTime = Math.max(lastTime, timeMs);
            } catch (IOException e) {
                error = e;
            }
        });
    }

    public void writeVoice(VoiceFrame frame) {
        if (closed) return;
        executor.execute(() -> {
            try {
                frame.write(voice);
            } catch (IOException e) {
                error = e;
            }
        });
    }

    /** Сохраняет meta.json во временную папку (для восстановления после краша). */
    public void writeMetaSnapshot(ReplayMeta meta) {
        if (closed) return;
        String json = meta.toJson();
        executor.execute(() -> {
            try {
                Files.writeString(tempDir.resolve(ReplayFormat.ENTRY_META), json, StandardCharsets.UTF_8);
            } catch (IOException e) {
                error = e;
            }
        });
    }

    /**
     * Завершает запись и упаковывает её в .crp. Блокирует до окончания.
     */
    public Path finish(ReplayMeta meta) throws IOException {
        closed = true;
        executor.shutdown();
        try {
            executor.awaitTermination(2, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        }
        packets.close();
        voice.close();
        if (error != null) CineReplay.LOGGER.error("Ошибка во время записи (часть данных может отсутствовать)", error);
        Files.writeString(tempDir.resolve(ReplayFormat.ENTRY_META), meta.toJson(), StandardCharsets.UTF_8);
        return pack(tempDir, baseName);
    }

    /** Упаковывает временную папку записи в файл реплея и удаляет её. */
    public static Path pack(Path dir, String baseName) throws IOException {
        Path out = ReplayFormat.replaysDir().resolve(baseName + ReplayFormat.EXTENSION);
        int n = 1;
        while (Files.exists(out)) {
            out = ReplayFormat.replaysDir().resolve(baseName + "_" + (n++) + ReplayFormat.EXTENSION);
        }
        Path tmpOut = out.resolveSibling(out.getFileName() + ".part");
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmpOut), 1 << 16))) {
            zip.setLevel(ru.pechenkanow.cinereplay.CineConfig.get().recordingCompression);
            for (String name : new String[]{ReplayFormat.ENTRY_META, ReplayFormat.ENTRY_THUMB, ReplayFormat.ENTRY_PACKETS, ReplayFormat.ENTRY_VOICE}) {
                Path f = dir.resolve(name);
                if (!Files.exists(f)) continue;
                zip.putNextEntry(new ZipEntry(name));
                Files.copy(f, zip);
                zip.closeEntry();
            }
        }
        Files.move(tmpOut, out);
        deleteRecursively(dir);
        return out;
    }

    /**
     * Восстанавливает записи, которые не были завершены (игра упала / закрылась во время записи).
     */
    public static void recoverUnfinished() {
        // Недописанные архивы (.part) остаются, если игру закрыли во время упаковки. При запуске упаковка
        // ещё не идёт, значит все .part - мусор (данные всё равно лежат во временной папке и восстановятся ниже).
        try (Stream<Path> s = Files.list(ReplayFormat.replaysDir())) {
            for (Path p : s.filter(f -> f.getFileName().toString().endsWith(".part")).toList()) {
                long mb = Files.size(p) >> 20;
                Files.deleteIfExists(p);
                CineReplay.LOGGER.info("Удалён недописанный файл {} ({} МБ)", p.getFileName(), mb);
            }
        } catch (IOException e) {
            CineReplay.LOGGER.warn("Не удалось убрать .part файлы", e);
        }
        Path tmp = ReplayFormat.recordingTempDir();
        try (Stream<Path> s = Files.list(tmp)) {
            for (Path dir : s.toList()) {
                if (!Files.isDirectory(dir)) continue;
                Path packetsFile = dir.resolve(ReplayFormat.ENTRY_PACKETS);
                if (!Files.exists(packetsFile) || Files.size(packetsFile) < 16) {
                    deleteRecursively(dir);
                    continue;
                }
                Path metaFile = dir.resolve(ReplayFormat.ENTRY_META);
                ReplayMeta meta;
                if (Files.exists(metaFile)) {
                    meta = ReplayMeta.fromJson(Files.readString(metaFile, StandardCharsets.UTF_8));
                } else {
                    meta = new ReplayMeta();
                    meta.serverName = "recovered";
                }
                meta.durationMs = scanDuration(packetsFile);
                Files.writeString(metaFile, meta.toJson(), StandardCharsets.UTF_8);
                Path out = pack(dir, dir.getFileName().toString() + "_recovered");
                CineReplay.LOGGER.info("Восстановлена незавершённая запись: {}", out);
            }
        } catch (IOException e) {
            CineReplay.LOGGER.error("Ошибка восстановления записей", e);
        }
    }

    /** Читает packets.bin до конца (или до обрыва) и возвращает время последнего пакета. */
    private static long scanDuration(Path packetsFile) {
        long last = 0;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(packetsFile), 1 << 16))) {
            while (true) {
                long t = in.readInt() & 0xFFFFFFFFL;
                in.readByte();
                int len = in.readInt();
                if (len < 0 || in.skipBytes(len) < len) break;
                last = Math.max(last, t);
            }
        } catch (IOException ignored) {
            // EOF или обрезанный хвост - нормально
        }
        return last;
    }

    public static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
