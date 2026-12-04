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
        /** Версия распознавания сервера (0 - ещё не распознавали). */
        public int scanVersion;
        public String scanSidebar = "";
        public String scanTab = "";
        public String scanDomain = "";
        /** Сервер, распознанный по содержимому записи (для старых реплеев). */
        public String detectedServer = "";
        /** Когда отправлен в корзину (мс), 0 - не в корзине. */
        public long trashedAt;
    }

    public static final int SCAN_VERSION = 1;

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
                        if (i.scanSidebar == null) i.scanSidebar = "";
                        if (i.scanTab == null) i.scanTab = "";
                        if (i.scanDomain == null) i.scanDomain = "";
                        if (i.detectedServer == null) i.detectedServer = "";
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
        checkNotOpen(from);
        releaseThumb(from);
        moveWithRetry(from, to);
        if (Files.exists(oldInfo)) Files.move(oldInfo, infoPath(to));
        if (Files.exists(oldThumb)) Files.move(oldThumb, thumbPath(to));
        if (Files.exists(oldPath)) Files.move(oldPath, ReplayFormat.pathsDir().resolve(to.getFileName() + ".path.json"));
        INFO.remove(from);
        META.remove(from);
        releaseThumb(from);
        return to;
    }

    /** Удалить реплей и всё, что к нему относится (навсегда). */
    public static void delete(Path replay) throws IOException {
        checkNotOpen(replay);
        releaseThumb(replay);
        deleteWithRetry(replay);
        Files.deleteIfExists(infoPath(replay));
        Files.deleteIfExists(thumbPath(replay));
        Files.deleteIfExists(ReplayFormat.pathsDir().resolve(replay.getFileName() + ".path.json"));
        INFO.remove(replay);
        META.remove(replay);
    }

    /** Реплей сейчас открыт - его нельзя удалять/переносить. */
    private static void checkNotOpen(Path replay) throws IOException {
        ReplayHandler h = ReplayHandler.get();
        if (h != null && h.file().path().toAbsolutePath().equals(replay.toAbsolutePath())) {
            throw new IOException("этот реплей сейчас открыт - сначала выйди из него");
        }
    }

    /**
     * Windows не даёт удалить файл, пока он где-то открыт. Незакрытые дескрипторы (например, после
     * неудачного открытия реплея) закрывает сборщик мусора - поэтому при ошибке пробуем ещё раз после GC.
     */
    private static void deleteWithRetry(Path p) throws IOException {
        IOException last = null;
        for (int i = 0; i < 4; i++) {
            try {
                Files.deleteIfExists(p);
                return;
            } catch (IOException e) {
                last = e;
                System.gc();
                try {
                    Thread.sleep(80L * (i + 1));
                } catch (InterruptedException ignored) {
                }
            }
        }
        throw new IOException("файл занят другой программой (" + last.getClass().getSimpleName() + ")", last);
    }

    private static void moveWithRetry(Path from, Path to) throws IOException {
        IOException last = null;
        for (int i = 0; i < 4; i++) {
            try {
                Files.move(from, to);
                return;
            } catch (java.nio.file.FileAlreadyExistsException e) {
                throw e;
            } catch (IOException e) {
                last = e;
                System.gc();
                try {
                    Thread.sleep(80L * (i + 1));
                } catch (InterruptedException ignored) {
                }
            }
        }
        throw new IOException("файл занят другой программой", last);
    }

    // ------------------------------------------------------------------ корзина

    public static Path trashDir() {
        Path p = ReplayFormat.replaysDir().resolve(".trash");
        try {
            Files.createDirectories(p);
        } catch (IOException ignored) {
        }
        return p;
    }

    /** Переместить в корзину (можно вернуть). Данные (название, заметка, обложка) остаются в .library. */
    public static Path moveToTrash(Path replay) throws IOException {
        checkNotOpen(replay);
        releaseThumb(replay);
        Info info = info(replay);
        Path to = trashDir().resolve(replay.getFileName());
        if (Files.exists(to)) deleteWithRetry(to);
        moveWithRetry(replay, to);
        info.trashedAt = System.currentTimeMillis();
        INFO.remove(replay);
        META.remove(replay);
        saveInfo(to, info);
        return to;
    }

    public static Path restoreFromTrash(Path trashed) throws IOException {
        Path to = ReplayFormat.replaysDir().resolve(trashed.getFileName());
        int n = 1;
        String base = key(trashed);
        while (Files.exists(to)) to = ReplayFormat.replaysDir().resolve(base + "_" + (n++) + ReplayFormat.EXTENSION);
        Info info = info(trashed);
        info.trashedAt = 0;
        releaseThumb(trashed);
        moveWithRetry(trashed, to);
        INFO.remove(trashed);
        META.remove(trashed);
        saveInfo(to, info);
        return to;
    }

    /** Удалить из корзины всё старше days дней (days = 0 - всё). Возвращает число удалённых. */
    public static int purgeTrash(int days) {
        int n = 0;
        long border = System.currentTimeMillis() - days * 86_400_000L;
        try (java.util.stream.Stream<Path> s = Files.list(trashDir())) {
            for (Path p : s.filter(f -> f.getFileName().toString().endsWith(ReplayFormat.EXTENSION)).toList()) {
                long at = info(p).trashedAt;
                if (at == 0) at = Files.getLastModifiedTime(p).toMillis();
                if (days == 0 || at < border) {
                    try {
                        delete(p);
                        n++;
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return n;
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
        Minecraft mcx = Minecraft.getInstance();
        if (!mcx.isSameThread()) {
            mcx.execute(() -> releaseThumb(replay));
            return;
        }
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

    // ------------------------------------------------------------------ распознавание серверов

    /** Название сервера для показа: из записи, а для старых реплеев - распознанное по содержимому. */
    public static String displayServer(Path replay, ReplayMeta m) {
        String l = ru.pechenkanow.cinereplay.record.Recorder.serverLabel(m);
        if (!"сервер".equals(l)) return l;
        Info i = info(replay);
        if (!i.detectedServer.isEmpty()) return i.detectedServer;
        return i.scanVersion >= SCAN_VERSION ? "неизвестный сервер" : "сервер…";
    }

    private static volatile Thread scanThread;
    private static volatile int scanDone, scanTotal;
    private static volatile boolean scanChanged;

    public static boolean isScanning() {
        return scanThread != null;
    }

    public static String scanProgress() {
        return scanDone + "/" + scanTotal;
    }

    /** Вернуть true один раз после того, как фоновое распознавание что-то изменило. */
    public static boolean consumeChanged() {
        boolean c = scanChanged;
        scanChanged = false;
        return c;
    }

    /** Запустить распознавание в фоне для всех реплеев, где оно ещё не делалось. */
    public static synchronized void startScan(java.util.List<Path> replays) {
        if (scanThread != null) return;
        java.util.List<Path> todo = new java.util.ArrayList<>();
        for (Path p : replays) if (info(p).scanVersion < SCAN_VERSION) todo.add(p);
        if (todo.isEmpty()) {
            // всё уже отсканировано, но могли появиться новые известные адреса - просто пересчитать
            Thread t = new Thread(() -> {
                try {
                    if (resolveAll(replays)) scanChanged = true;
                } finally {
                    scanThread = null;
                }
            }, "CineReplay-Resolve");
            t.setDaemon(true);
            scanThread = t;
            t.start();
            return;
        }
        scanDone = 0;
        scanTotal = todo.size();
        Thread t = new Thread(() -> {
            try {
                // Сначала маленькие файлы - результат виден быстрее
                todo.sort(java.util.Comparator.comparingLong(p -> {
                    try {
                        return Files.size(p);
                    } catch (IOException e) {
                        return Long.MAX_VALUE;
                    }
                }));
                for (Path p : todo) {
                    if (!Files.exists(p)) {
                        scanDone++;
                        continue;
                    }
                    ServerDetector.Found f = ServerDetector.scan(p);
                    Info i = info(p);
                    i.scanVersion = SCAN_VERSION;
                    i.scanSidebar = f.sidebar;
                    i.scanTab = f.tabHeader;
                    i.scanDomain = f.domain;
                    saveInfo(p, i);
                    scanDone++;
                }
                resolveAll(replays);
                scanChanged = true;
            } catch (Throwable e) {
                CineReplay.LOGGER.warn("Ошибка распознавания серверов", e);
            } finally {
                scanThread = null;
            }
        }, "CineReplay-ServerScan");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        scanThread = t;
        t.start();
    }

    private static boolean isDefaultServerName(String n) {
        if (n == null) return true;
        String s = n.trim().toLowerCase(java.util.Locale.ROOT);
        return s.isEmpty() || s.equals("сервер minecraft") || s.equals("minecraft server") || s.equals("server") || s.equals("сервер");
    }

    /**
     * Сопоставить старые реплеи с известными серверами: по адресу из текста, по заголовку табло,
     * по шапке таба (сравнивая с новыми реплеями, где сервер известен) и по списку серверов игры.
     * Затем переименовать файлы вида *_server.crp. Возвращает true, если что-то изменилось.
     */
    private static boolean resolveAll(java.util.List<Path> replays) {
        Map<String, String> byBase = new HashMap<>();
        Map<String, String> bySidebar = new HashMap<>();
        Map<String, String> byTab = new HashMap<>();
        // Список серверов игры
        try {
            net.minecraft.client.multiplayer.ServerList list = new net.minecraft.client.multiplayer.ServerList(Minecraft.getInstance());
            list.load();
            for (int i = 0; i < list.size(); i++) {
                var sd = list.get(i);
                if (sd.ip == null || sd.ip.isBlank()) continue;
                String host = sd.ip.trim().replaceFirst(":25565$", "");
                byBase.putIfAbsent(ServerDetector.base(host), isDefaultServerName(sd.name) ? host : sd.name.trim());
            }
        } catch (Throwable ignored) {
        }
        // Реплеи, где сервер известен точно (новые записи)
        for (Path p : replays) {
            ReplayMeta m = meta(p, null);
            if (m == null) continue;
            String label = ru.pechenkanow.cinereplay.record.Recorder.serverLabel(m);
            if ("сервер".equals(label)) continue;
            if (m.serverAddress != null && !m.serverAddress.isBlank()) byBase.put(ServerDetector.base(m.serverAddress), label);
            Info i = info(p);
            if (!i.scanSidebar.isEmpty()) bySidebar.putIfAbsent(i.scanSidebar.toLowerCase(java.util.Locale.ROOT), label);
            if (!i.scanTab.isEmpty()) byTab.putIfAbsent(i.scanTab.toLowerCase(java.util.Locale.ROOT), label);
        }
        boolean changed = false;
        for (Path p : replays) {
            ReplayMeta m = meta(p, null);
            if (m == null || !"сервер".equals(ru.pechenkanow.cinereplay.record.Recorder.serverLabel(m))) continue;
            Info i = info(p);
            if (i.scanVersion < SCAN_VERSION) continue;
            String label = "";
            if (!i.scanDomain.isEmpty()) label = byBase.getOrDefault(ServerDetector.base(i.scanDomain), i.scanDomain);
            if (label.isEmpty() && !i.scanSidebar.isEmpty()) label = bySidebar.getOrDefault(i.scanSidebar.toLowerCase(java.util.Locale.ROOT), "");
            if (label.isEmpty() && !i.scanTab.isEmpty()) label = byTab.getOrDefault(i.scanTab.toLowerCase(java.util.Locale.ROOT), "");
            if (label.isEmpty() && !i.scanSidebar.isEmpty()) label = i.scanSidebar;
            if (label.isEmpty() && !i.scanTab.isEmpty()) label = i.scanTab;
            if (!label.equals(i.detectedServer)) {
                i.detectedServer = label;
                saveInfo(p, i);
                changed = true;
            }
            // Старые файлы с "_server" в имени - переименовать
            if (!label.isEmpty()) {
                String name = p.getFileName().toString();
                java.util.regex.Matcher mt = java.util.regex.Pattern.compile("^(.*)_server((?:_recovered)?(?:_\\d+)?)\\.crp$").matcher(name);
                if (mt.matches() && p.getParent().equals(ReplayFormat.replaysDir())) {
                    String newBase = mt.group(1) + "_" + ReplayFormat.sanitize(label) + mt.group(2);
                    try {
                        renameFile(p, newBase);
                        changed = true;
                    } catch (IOException e) {
                        CineReplay.LOGGER.debug("Не переименован {}: {}", name, e.getMessage());
                    }
                }
            }
        }
        return changed;
    }
}
