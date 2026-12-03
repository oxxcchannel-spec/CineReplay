package ru.pechenkanow.cinereplay.replay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Библиотека реплеев: кэш meta.json, свои названия / избранное / заметки, обложки.
 * Свои данные лежат рядом в папке replays/.library, сам файл реплея не переписывается
 * (переписывать архив на сотни мегабайт ради названия - долго).
 */
public final class ReplayLibrary {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final int THUMB_W = 320, THUMB_H = 180;

    private ReplayLibrary() {
    }

    /** Пользовательские данные о реплее. */
    public static class Info {
        public String title = "";
        public boolean favorite;
        public String note = "";
    }

    public static Path libDir() {
        Path p = ReplayFormat.replaysDir().resolve(".library");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    private static String key(Path replay) {
        String n = replay.getFileName().toString();
        return n.endsWith(ReplayFormat.EXTENSION) ? n.substring(0, n.length() - ReplayFormat.EXTENSION.length()) : n;
    }

    public static Path infoPath(Path replay) {
        return libDir().resolve(key(replay) + ".json");
    }

    public static Path thumbPath(Path replay) {
        return libDir().resolve(key(replay) + ".png");
    }

    // ------------------------------------------------------------------ info

    private static final Map<Path, Info> INFO = new ConcurrentHashMap<>();

    public static Info info(Path replay) {
        return INFO.computeIfAbsent(replay, p -> {
            Path f = infoPath(p);
            if (Files.exists(f)) {
                try {
                    Info i = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), Info.class);
                    if (i != null) {
                        if (i.title == null) i.title = "";
                        if (i.note == null) i.note = "";
                        return i;
                    }
                } catch (Exception ignored) {
                }
            }
            return new Info();
        });
    }

    public static void saveInfo(Path replay, Info info) {
        INFO.put(replay, info);
        try {
            Files.writeString(infoPath(replay), GSON.toJson(info), StandardCharsets.UTF_8);
        } catch (IOException e) {
            CineReplay.LOGGER.warn("Не удалось сохранить данные реплея", e);
        }
    }

    /** Переименовать файл реплея вместе с его данными, траекторией и обложкой. */
    public static Path renameFile(Path from, String newBase) throws IOException {
        Path to = from.resolveSibling(ReplayFormat.sanitize(newBase) + ReplayFormat.EXTENSION);
        if (Files.exists(to)) throw new IOException("Файл с таким именем уже есть");
        Path oldInfo = infoPath(from), oldThumb = thumbPath(from);
        Path oldPath = ReplayFormat.pathsDir().resolve(from.getFileName() + ".path.json");
        Files.move(from, to);
        if (Files.exists(oldInfo)) Files.move(oldInfo, infoPath(to));
        if (Files.exists(oldThumb)) Files.move(oldThumb, thumbPath(to));
        if (Files.exists(oldPath)) Files.move(oldPath, ReplayFormat.pathsDir().resolve(to.getFileName() + ".path.json"));
        INFO.remove(from);
        META.remove(from);
        releaseThumb(from);
        return to;
    }

    /** Удалить реплей и всё, что к нему относится. */
    public static void delete(Path replay) throws IOException {
        Files.deleteIfExists(replay);
        Files.deleteIfExists(infoPath(replay));
        Files.deleteIfExists(thumbPath(replay));
        INFO.remove(replay);
        META.remove(replay);
        releaseThumb(replay);
    }

    // ------------------------------------------------------------------ meta (кэш)

    private record CachedMeta(long mtime, long size, ReplayMeta meta, String error) {
    }

    private static final Map<Path, CachedMeta> META = new ConcurrentHashMap<>();

    /** meta.json из кэша; файл открывается только если он изменился. */
    public static ReplayMeta meta(Path replay, String[] errorOut) {
        long mtime, size;
        try {
            mtime = Files.getLastModifiedTime(replay).toMillis();
            size = Files.size(replay);
        } catch (IOException e) {
            if (errorOut != null) errorOut[0] = e.getMessage();
            return null;
        }
        CachedMeta c = META.get(replay);
        if (c != null && c.mtime == mtime && c.size == size) {
            if (errorOut != null) errorOut[0] = c.error;
            return c.meta;
        }
        ReplayMeta m = null;
        String err = null;
        try {
            m = ReplayFile.readMeta(replay);
        } catch (Exception e) {
            err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        META.put(replay, new CachedMeta(mtime, size, m, err));
        if (errorOut != null) errorOut[0] = err;
        return m;
    }

    // ------------------------------------------------------------------ обложки

    /** Сжать кадр в обложку 16:9 (обрезка по центру). Изображение src не закрывается. */
    public static NativeImage makeThumb(NativeImage src) {
        int w = src.getWidth(), h = src.getHeight();
        int cw = w, ch = (int) (w * 9L / 16);
        if (ch > h) {
            ch = h;
            cw = (int) (h * 16L / 9);
        }
        NativeImage out = new NativeImage(THUMB_W, THUMB_H, false);
        src.resizeSubRectTo((w - cw) / 2, (h - ch) / 2, cw, ch, out);
        return out;
    }

    /** Сохранить кадр как обложку реплея (в фоне). Изображение full закрывается. */
    public static void saveThumbFromFrame(NativeImage full, Path out) {
        NativeImage thumb;
        try {
            thumb = makeThumb(full);
        } finally {
            full.close();
        }
        net.minecraft.util.Util.ioPool().execute(() -> {
            try (thumb) {
                Files.createDirectories(out.getParent());
                thumb.writeToFile(out);
            } catch (Exception e) {
                CineReplay.LOGGER.warn("Не удалось сохранить обложку", e);
            }
        });
    }

    private record Tex(Identifier id, long stamp) {
    }

    private static final Map<Path, Tex> TEXTURES = new HashMap<>();
    private static final Map<Path, Long> MISSING = new HashMap<>();
    private static int texCounter;

    /**
     * Текстура обложки для списка (главный поток). Сначала своя обложка, потом из файла реплея.
     * null - обложки нет.
     */
    public static Identifier thumbTexture(Path replay) {
        Path side = thumbPath(replay);
        long stamp;
        try {
            stamp = Files.exists(side) ? Files.getLastModifiedTime(side).toMillis() : -Files.getLastModifiedTime(replay).toMillis();
        } catch (IOException e) {
            return null;
        }
        Tex t = TEXTURES.get(replay);
        if (t != null && t.stamp == stamp) return t.id;
        Long miss = MISSING.get(replay);
        if (miss != null && miss == stamp) return null;
        byte[] png = null;
        try {
            if (stamp > 0) {
                png = Files.readAllBytes(side);
            } else {
                try (ZipFile z = new ZipFile(replay.toFile())) {
                    ZipEntry e = z.getEntry(ReplayFormat.ENTRY_THUMB);
                    if (e != null) {
                        try (InputStream in = z.getInputStream(e)) {
                            png = in.readAllBytes();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (png == null) {
            MISSING.put(replay, stamp);
            return null;
        }
        try {
            NativeImage img = NativeImage.read(png);
            releaseThumb(replay);
            Identifier id = Identifier.fromNamespaceAndPath(CineReplay.MOD_ID, "thumb/" + (texCounter++));
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "cinereplay thumb", img));
            TEXTURES.put(replay, new Tex(id, stamp));
            return id;
        } catch (Exception e) {
            MISSING.put(replay, stamp);
            return null;
        }
    }

    public static void releaseThumb(Path replay) {
        Tex t = TEXTURES.remove(replay);
        MISSING.remove(replay);
        if (t != null) {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> mc.getTextureManager().release(t.id));
        }
    }

    /** Освободить все текстуры обложек (при закрытии списка). */
    public static void releaseAllThumbs() {
        for (Path p : new java.util.ArrayList<>(TEXTURES.keySet())) releaseThumb(p);
        MISSING.clear();
    }
}
