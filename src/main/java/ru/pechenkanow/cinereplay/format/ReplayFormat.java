package ru.pechenkanow.cinereplay.format;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Формат файла .crp (это zip):
 * <pre>
 *  meta.json   - описание записи
 *  packets.bin - поток записей: int timeMs, byte kind, int len, byte[len]
 *  voice.bin   - поток голосовых пакетов SVC (см. VoiceFrame)
 * </pre>
 */
public final class ReplayFormat {
    public static final int FORMAT_VERSION = 1;
    public static final String EXTENSION = ".crp";

    public static final String ENTRY_META = "meta.json";
    public static final String ENTRY_PACKETS = "packets.bin";
    public static final String ENTRY_VOICE = "voice.bin";
    /** Обложка 320x180 (необязательно). */
    public static final String ENTRY_THUMB = "thumb.png";

    /** Пакет фазы конфигурации. */
    public static final byte KIND_CONFIG = 0;
    /** Пакет игровой фазы. */
    public static final byte KIND_PLAY = 1;
    /** Начало bundle (пакеты ниже до KIND_BUNDLE_END применяются атомарно). */
    public static final byte KIND_BUNDLE_START = 2;
    public static final byte KIND_BUNDLE_END = 3;

    private ReplayFormat() {
    }

    public static Path rootDir() {
        Path p = FabricLoader.getInstance().getGameDir().resolve("cinereplay");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    public static Path replaysDir() {
        Path p = rootDir().resolve("replays");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    public static Path recordingTempDir() {
        Path p = rootDir().resolve("recording_tmp");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    public static Path pathsDir() {
        Path p = rootDir().resolve("camera_paths");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    public static Path rendersDir() {
        Path p = rootDir().resolve("renders");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    public static String sanitize(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "-").replaceAll("\\s+", "_").replaceAll("_{2,}", "_");
        s = s.replaceAll("^[._-]+|[._ -]+$", "");
        if (s.length() > 100) s = s.substring(0, 100);
        if (s.isEmpty()) s = "replay";
        return s;
    }
}
