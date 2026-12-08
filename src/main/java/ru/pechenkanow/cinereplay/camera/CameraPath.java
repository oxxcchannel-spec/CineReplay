package ru.pechenkanow.cinereplay.camera;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Траектория камеры: ключевые кадры (с переходами, наведением на цель и привязкой к цели),
 * дорожка скорости реплея и пользовательские маркеры. Плюс отмена/повтор действий.
 */
public class CameraPath {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum Interpolation {CATMULL_ROM, LINEAR}

    /** Точка дорожки скорости. */
    public static class SpeedKey {
        public long timeMs;
        public float speed;

        public SpeedKey() {
        }

        public SpeedKey(long timeMs, float speed) {
            this.timeMs = timeMs;
            this.speed = speed;
        }
    }

    /** Свой маркер на таймлайне. */
    public static class UserMarker {
        public long timeMs;
        public String name;

        public UserMarker() {
        }

        public UserMarker(long timeMs, String name) {
            this.timeMs = timeMs;
            this.name = name;
        }
    }

    /** Закладка камеры: сохранённая позиция, к которой можно мгновенно вернуться. */
    public static class Bookmark {
        public String name;
        public double x, y, z;
        public float yaw, pitch, roll, fov;

        public Bookmark() {
        }
    }

    /** Окружение (время, погода, скрытие, направляющие). */
    public ru.pechenkanow.cinereplay.replay.ReplayEnvironment env = new ru.pechenkanow.cinereplay.replay.ReplayEnvironment();
    /** Закладки камеры. */
    public List<Bookmark> bookmarks = new ArrayList<>();
    /** Точки входа/выхода (диапазон для повтора и рендера), -1 = не задано. */
    public long inPoint = -1, outPoint = -1;
    /** Повторять воспроизведение между In и Out. */
    public boolean loop;
    /** Где остановился просмотр в прошлый раз (для "Продолжить"). */
    public long lastViewMs;

    public boolean hasRange() {
        return inPoint >= 0 && outPoint > inPoint;
    }

    private List<CameraKeyframe> keyframes = new ArrayList<>();
    private List<SpeedKey> speedKeys = new ArrayList<>();
    private List<UserMarker> markers = new ArrayList<>();
    public Interpolation interpolation = Interpolation.CATMULL_ROM;
    /** Включена ли дорожка скорости. */
    public boolean speedTrackEnabled = true;

    private final transient Deque<String> undo = new ArrayDeque<>();
    private final transient Deque<String> redo = new ArrayDeque<>();

    public List<CameraKeyframe> keyframes() {
        return keyframes;
    }

    public List<SpeedKey> speedKeys() {
        return speedKeys;
    }

    public List<UserMarker> markers() {
        return markers;
    }

    public boolean isEmpty() {
        return keyframes.isEmpty();
    }

    public int size() {
        return keyframes.size();
    }

    public long startTime() {
        return keyframes.isEmpty() ? 0 : keyframes.get(0).timeMs;
    }

    public long endTime() {
        return keyframes.isEmpty() ? 0 : keyframes.get(keyframes.size() - 1).timeMs;
    }

    /** Добавляет кадр (заменяя кадр почти в то же время). */
    public void add(CameraKeyframe kf) {
        if (kf.dimension == null) kf.dimension = currentDimension();
        keyframes.removeIf(k -> Math.abs(k.timeMs - kf.timeMs) < 25);
        keyframes.add(kf);
        sort();
    }

    public void sort() {
        keyframes.sort(Comparator.comparingLong(k -> k.timeMs));
        speedKeys.sort(Comparator.comparingLong(k -> k.timeMs));
        markers.sort(Comparator.comparingLong(k -> k.timeMs));
    }

    public CameraKeyframe nearest(long t, long maxDist) {
        CameraKeyframe best = null;
        long bestD = maxDist;
        for (CameraKeyframe k : keyframes) {
            long d = Math.abs(k.timeMs - t);
            if (d <= bestD) {
                bestD = d;
                best = k;
            }
        }
        return best;
    }

    public void remove(CameraKeyframe kf) {
        keyframes.remove(kf);
    }

    public void clear() {
        keyframes.clear();
    }

    public CameraKeyframe next(CameraKeyframe k) {
        int i = keyframes.indexOf(k);
        return i >= 0 && i + 1 < keyframes.size() ? keyframes.get(i + 1) : null;
    }

    // ------------------------------------------------------------------ отмена

    private record State(List<CameraKeyframe> k, List<SpeedKey> s, List<UserMarker> m) {
    }

    private String stateJson() {
        return GSON.toJson(new State(keyframes, speedKeys, markers));
    }

    private void applyJson(String json) {
        State st = GSON.fromJson(json, State.class);
        keyframes = st.k() != null ? new ArrayList<>(st.k()) : new ArrayList<>();
        speedKeys = st.s() != null ? new ArrayList<>(st.s()) : new ArrayList<>();
        markers = st.m() != null ? new ArrayList<>(st.m()) : new ArrayList<>();
    }

    /** Запомнить состояние перед изменением. */
    public void pushUndo() {
        undo.push(stateJson());
        while (undo.size() > 100) undo.removeLast();
        redo.clear();
    }

    public boolean undo() {
        if (undo.isEmpty()) return false;
        redo.push(stateJson());
        applyJson(undo.pop());
        return true;
    }

    public boolean redo() {
        if (redo.isEmpty()) return false;
        undo.push(stateJson());
        applyJson(redo.pop());
        return true;
    }

    // ------------------------------------------------------------------ скорость

    /** Скорость реплея в момент t по дорожке скорости (NaN - дорожки нет). */
    public float speedAt(double t) {
        if (!speedTrackEnabled || speedKeys.isEmpty()) return Float.NaN;
        if (t <= speedKeys.get(0).timeMs) return speedKeys.get(0).speed;
        SpeedKey last = speedKeys.get(speedKeys.size() - 1);
        if (t >= last.timeMs) return last.speed;
        for (int i = 0; i + 1 < speedKeys.size(); i++) {
            SpeedKey a = speedKeys.get(i), b = speedKeys.get(i + 1);
            if (t >= a.timeMs && t <= b.timeMs) {
                double u = (t - a.timeMs) / (double) Math.max(1, b.timeMs - a.timeMs);
                // плавно в логарифмах - чтобы 1x -> 4x шло равномерно
                return (float) Math.exp(Math.log(a.speed) + (Math.log(b.speed) - Math.log(a.speed)) * u);
            }
        }
        return last.speed;
    }

    // ------------------------------------------------------------------ цели

    /** Найти сущность по UUID (игроки быстро, остальные перебором). */
    public static Entity findEntity(String uuid) {
        if (uuid == null) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        // Кэш: поиск сущности перебором раньше шёл тысячи раз за кадр (рисование траектории)
        EntityRef ref = ENTITY_CACHE.get(uuid);
        long now = System.nanoTime();
        if (ref != null) {
            Entity e = ref.entity;
            if (e != null && !e.isRemoved() && e.level() == mc.level) {
                LAST_POS.put(uuid + "@" + currentDimension(), e.position());
                return e;
            }
            if (e == null && now - ref.at < 250_000_000L && ref.level == mc.level) return null; // недавно не нашли
        }
        Entity found = null;
        try {
            UUID id = UUID.fromString(uuid);
            found = mc.level.getPlayerByUUID(id);
            if (found == null) {
                for (Entity e : mc.level.entitiesForRendering()) {
                    if (id.equals(e.getUUID())) {
                        found = e;
                        break;
                    }
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        if (ENTITY_CACHE.size() > 256) ENTITY_CACHE.clear();
        if (found != null) LAST_POS.put(uuid + "@" + currentDimension(), found.position());
        ENTITY_CACHE.put(uuid, new EntityRef(found, now, mc.level));
        return found;
    }

    private record EntityRef(Entity entity, long at, Object level) {
    }

    private static final java.util.Map<String, EntityRef> ENTITY_CACHE = new java.util.HashMap<>();
    /** Последняя известная позиция цели (если она пропала из мира). */
    private static final java.util.Map<String, Vec3> LAST_POS = new java.util.HashMap<>();

    /** Сделать кадр привязанным к цели: позиция -> смещение от цели. */
    public static void attach(CameraKeyframe k, Entity target) {
        Vec3 tp = target.position();
        k.lookAt = target.getUUID().toString();
        k.attached = true;
        k.anchorX = tp.x;
        k.anchorY = tp.y;
        k.anchorZ = tp.z;
        k.hasAnchor = true;
        k.x -= tp.x;
        k.y -= tp.y;
        k.z -= tp.z;
    }

    /**
     * Новый кадр продолжает привязку соседнего: если предыдущий кадр привязан к цели, новый
     * тоже станет смещением от неё (иначе камера между ними "уплывает" от игрока).
     */
    public void inheritAttachment(CameraKeyframe kf) {
        if (kf.attached) return;
        CameraKeyframe prev = null, next = null;
        for (CameraKeyframe k : keyframes) {
            if (k == kf) continue;
            if (k.timeMs <= kf.timeMs) prev = k;
            else if (next == null) next = k;
        }
        CameraKeyframe src = prev != null ? prev : next;
        if (src == null || !src.attached || src.lookAt == null) return;
        Entity e = findEntity(src.lookAt);
        if (e == null) return;
        attach(kf, e);
    }

    /** Сделать у всех кадров такую же привязку, как у этого (камера на всём пути держится так же относительно цели). */
    public void applyAttachmentToAll(CameraKeyframe src) {
        if (!src.attached || src.lookAt == null) return;
        for (CameraKeyframe k : keyframes) {
            if (k == src) continue;
            k.attached = true;
            k.lookAt = src.lookAt;
            k.x = src.x;
            k.y = src.y;
            k.z = src.z;
            k.anchorX = src.anchorX;
            k.anchorY = src.anchorY;
            k.anchorZ = src.anchorZ;
            k.hasAnchor = src.hasAnchor;
            k.yaw = src.yaw;
            k.pitch = src.pitch;
        }
    }

    /** Записать в кадр мировую позицию с учётом привязки (для привязанного - как смещение от цели сейчас). */
    public static void setWorldPos(CameraKeyframe k, double x, double y, double z) {
        if (k.attached && k.lookAt != null) {
            Entity e = findEntity(k.lookAt);
            Vec3 lp = LAST_POS.get(k.lookAt + "@" + currentDimension());
            Vec3 tp = e != null ? e.position() : lp != null ? lp
                    : k.hasAnchor ? new Vec3(k.anchorX, k.anchorY, k.anchorZ) : null;
            if (tp != null) {
                k.x = x - tp.x;
                k.y = y - tp.y;
                k.z = z - tp.z;
                k.anchorX = tp.x;
                k.anchorY = tp.y;
                k.anchorZ = tp.z;
                k.hasAnchor = true;
                return;
            }
            k.attached = false; // цели нет вообще - делаем кадр обычным
        }
        k.x = x;
        k.y = y;
        k.z = z;
    }

    /** Отпечаток траектории: меняется при любом изменении кадров (для кэша отрисовки). */
    public long fingerprint() {
        long h = interpolation.ordinal();
        for (CameraKeyframe k : keyframes) {
            h = h * 31 + k.timeMs;
            h = h * 31 + Double.hashCode(k.x);
            h = h * 31 + Double.hashCode(k.y);
            h = h * 31 + Double.hashCode(k.z);
            h = h * 31 + Float.hashCode(k.yaw) + Float.hashCode(k.pitch) * 7 + Float.hashCode(k.roll) * 13 + Float.hashCode(k.fov) * 17;
            h = h * 31 + (k.ease == null ? 0 : k.ease.ordinal() + 1);
            h = h * 31 + Float.hashCode(k.bx1) + Float.hashCode(k.by1) * 3 + Float.hashCode(k.bx2) * 5 + Float.hashCode(k.by2) * 7;
            h = h * 31 + (k.attached ? 1 : 0) + (k.lookAt == null ? 0 : k.lookAt.hashCode());
        }
        return h;
    }

    /** Есть ли кадры, привязанные к движущейся цели (тогда траекторию нельзя кэшировать). */
    public boolean hasAttached() {
        for (CameraKeyframe k : keyframes) if (k.attached && k.lookAt != null) return true;
        return false;
    }

    /** Мировая позиция кадра (с учётом привязки к цели). */
    public static Vec3 worldPos(CameraKeyframe k, float partial) {
        if (k.attached && k.lookAt != null) {
            Entity e = findEntity(k.lookAt);
            if (e != null) return e.getPosition(partial).add(k.x, k.y, k.z);
            // Цель не загружена (далеко / ещё не появилась): иначе смещение стало бы координатами
            // и камера улетела бы к 0,0,0
            Vec3 last = LAST_POS.get(k.lookAt + "@" + currentDimension());
            if (last != null) return last.add(k.x, k.y, k.z);
            if (k.hasAnchor && (k.dimension == null || k.dimension.equals(currentDimension())))
                return new Vec3(k.anchorX + k.x, k.anchorY + k.y, k.anchorZ + k.z);
            // Цели нет и в этом измерении она не была - держим камеру над записавшим игроком
            Minecraft mc = Minecraft.getInstance();
            var rh = ru.pechenkanow.cinereplay.replay.ReplayHandler.get();
            Entity rp = rh != null ? rh.recordedPlayer() : null;
            if (rp != null && rp != mc.player) return rp.getPosition(partial).add(k.x, k.y, k.z);
        }
        return new Vec3(k.x, k.y, k.z);
    }

    /** Поворот кадра {yaw, pitch}: свой или "смотреть на цель" из позиции pos. */
    public static float[] worldRot(CameraKeyframe k, Vec3 pos, float partial) {
        if (k.lookAt != null) {
            Entity e = findEntity(k.lookAt);
            if (e != null) {
                Minecraft mc = Minecraft.getInstance();
                double eye = mc.player != null ? mc.player.getEyeHeight() : 1.62;
                Vec3 from = pos.add(0, eye, 0);
                Vec3 to = e.getEyePosition(partial);
                Vec3 d = to.subtract(from);
                double h = Math.sqrt(d.x * d.x + d.z * d.z);
                float yaw = (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90f;
                float pitch = (float) -(Mth.atan2(d.y, h) * Mth.RAD_TO_DEG);
                return new float[]{yaw, pitch};
            }
        }
        return new float[]{k.yaw, k.pitch};
    }

    // ------------------------------------------------------------------ выборка

    /**
     * Состояние камеры в момент t (мс).
     * Возвращает {x, y, z, yaw, pitch, roll, fov} или null, если кадров нет.
     */
    /** Текущее измерение ("overworld", "the_nether", ...), null - мира нет. */
    public static String currentDimension() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.dimension().identifier().getPath();
    }

    private List<CameraKeyframe> dimCache;
    private String dimCacheKey;
    private int dimCacheSize = -1;
    private long dimCacheFp;

    /**
     * Кадры текущего измерения. В Незере координаты другие (1 к 8), поэтому кадры, поставленные
     * в обычном мире, там не используются - у каждого измерения своя траектория.
     */
    public List<CameraKeyframe> keyframesHere() {
        String dim = currentDimension();
        boolean mixed = false;
        String first = null;
        for (CameraKeyframe k : keyframes) {
            if (k.dimension == null || isRelative(k)) continue;
            if (first == null) first = k.dimension;
            else if (!first.equals(k.dimension)) {
                mixed = true;
                break;
            }
        }
        if (dim == null || (!mixed && (first == null || first.equals(dim)))) return keyframes;
        long fp = 0;
        for (CameraKeyframe k : keyframes) fp = fp * 31 + k.timeMs + (k.dimension == null ? 0 : k.dimension.hashCode());
        if (dimCache != null && dim.equals(dimCacheKey) && dimCacheSize == keyframes.size() && dimCacheFp == fp) return dimCache;
        List<CameraKeyframe> out = new ArrayList<>();
        for (CameraKeyframe k : keyframes) if (k.dimension == null || isRelative(k) || k.dimension.equals(dim)) out.add(k);
        dimCache = out;
        dimCacheKey = dim;
        dimCacheSize = keyframes.size();
        dimCacheFp = fp;
        return out;
    }

    /** Кадр привязан к цели: его позиция - смещение от неё, поэтому он работает в любом измерении. */
    private static boolean isRelative(CameraKeyframe k) {
        return k.attached && k.lookAt != null;
    }

    public double[] sample(double t) {
        float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        List<CameraKeyframe> keyframes = keyframesHere();
        int n = keyframes.size();
        if (n == 0) return null;
        if (n == 1 || t <= keyframes.get(0).timeMs) return resolved(keyframes.get(0), partial);
        if (t >= keyframes.get(n - 1).timeMs) return resolved(keyframes.get(n - 1), partial);

        int i = 0;
        while (i < n - 2 && keyframes.get(i + 1).timeMs <= t) i++;
        CameraKeyframe k1 = keyframes.get(i);
        CameraKeyframe k2 = keyframes.get(i + 1);
        CameraKeyframe k0 = i > 0 ? keyframes.get(i - 1) : k1;
        CameraKeyframe k3 = i + 2 < n ? keyframes.get(i + 2) : k2;
        double span = Math.max(1, k2.timeMs - k1.timeMs);
        double u = k1.easeProgress((t - k1.timeMs) / span);

        double[] r0 = resolved(k0, partial), r1 = resolved(k1, partial), r2 = resolved(k2, partial), r3 = resolved(k3, partial);
        // Углы "разворачиваем", чтобы камера не крутилась через 360
        r0[3] = unwrap(r1[3], r0[3]);
        r2[3] = unwrap(r1[3], r2[3]);
        r3[3] = unwrap(r2[3], r3[3]);

        CameraKeyframe.Ease ease = k1.ease == null ? CameraKeyframe.Ease.SMOOTH : k1.ease;
        boolean linear = ease == CameraKeyframe.Ease.LINEAR || interpolation == Interpolation.LINEAR;
        double[] out = new double[7];
        for (int c = 0; c < 7; c++) {
            out[c] = linear ? lerp(r1[c], r2[c], u) : catmull(r0[c], r1[c], r2[c], r3[c], u);
        }
        out[4] = Math.max(-90, Math.min(90, out[4]));
        return out;
    }

    private static double[] resolved(CameraKeyframe k, float partial) {
        Vec3 p = worldPos(k, partial);
        float[] rot = worldRot(k, p, partial);
        return new double[]{p.x, p.y, p.z, rot[0], rot[1], k.roll, k.fov};
    }

    /** Скорость камеры (блоков в секунду реплея) в момент t - для графика. */
    public double cameraSpeedAt(double t) {
        double dt = 25;
        double[] a = sample(t - dt), b = sample(t + dt);
        if (a == null || b == null) return 0;
        double dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz) / (2 * dt / 1000.0);
    }

    private static double unwrap(double prev, double cur) {
        double d = cur - prev;
        while (d > 180) d -= 360;
        while (d < -180) d += 360;
        return prev + d;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    /** Catmull-Rom сплайн (проходит через p1 и p2). */
    private static double catmull(double p0, double p1, double p2, double p3, double t) {
        double t2 = t * t, t3 = t2 * t;
        return 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
    }

    // ------------------------------------------------------------- сохранение

    private static class Stored {
        String interpolation;
        Boolean speedTrackEnabled;
        List<CameraKeyframe> keyframes;
        List<SpeedKey> speedKeys;
        List<UserMarker> markers;
        ru.pechenkanow.cinereplay.replay.ReplayEnvironment env;
        List<Bookmark> bookmarks;
        Long inPoint, outPoint;
        Boolean loop;
        Long lastViewMs;
    }

    private static Path fileFor(Path replayFile) {
        String name = replayFile.getFileName().toString();
        return ReplayFormat.pathsDir().resolve(name + ".path.json");
    }

    public void save(Path replayFile) {
        try {
            Stored s = new Stored();
            s.interpolation = interpolation.name();
            s.speedTrackEnabled = speedTrackEnabled;
            s.keyframes = keyframes;
            s.speedKeys = speedKeys;
            s.markers = markers;
            s.env = env;
            s.bookmarks = bookmarks;
            s.inPoint = inPoint;
            s.outPoint = outPoint;
            s.loop = loop;
            s.lastViewMs = lastViewMs;
            Files.writeString(fileFor(replayFile), GSON.toJson(s), StandardCharsets.UTF_8);
        } catch (Exception e) {
            CineReplay.LOGGER.warn("Не удалось сохранить траекторию камеры", e);
        }
    }

    public static CameraPath load(Path replayFile) {
        CameraPath p = new CameraPath();
        Path f = fileFor(replayFile);
        if (!Files.exists(f)) return p;
        try {
            Stored s = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), Stored.class);
            if (s != null) {
                if (s.keyframes != null) {
                    for (CameraKeyframe k : s.keyframes) {
                        if (k.ease == null) k.ease = CameraKeyframe.Ease.SMOOTH;
                        p.keyframes.add(k);
                    }
                }
                if (s.speedKeys != null) p.speedKeys.addAll(s.speedKeys);
                if (s.markers != null) p.markers.addAll(s.markers);
                if (s.speedTrackEnabled != null) p.speedTrackEnabled = s.speedTrackEnabled;
                if (s.env != null) p.env = s.env;
                if (s.bookmarks != null) p.bookmarks.addAll(s.bookmarks);
                if (s.inPoint != null) p.inPoint = s.inPoint;
                if (s.outPoint != null) p.outPoint = s.outPoint;
                if (s.loop != null) p.loop = s.loop;
                if (s.lastViewMs != null) p.lastViewMs = s.lastViewMs;
                try {
                    p.interpolation = Interpolation.valueOf(s.interpolation);
                } catch (Exception ignored) {
                }
                p.sort();
            }
        } catch (Exception e) {
            CineReplay.LOGGER.warn("Не удалось прочитать траекторию камеры", e);
        }
        return p;
    }
}
