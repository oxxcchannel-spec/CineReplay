package ru.pechenkanow.cinereplay.replay;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.resources.server.ServerPackManager;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.camera.CameraPath;
import ru.pechenkanow.cinereplay.camera.ReplayCamera;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.gui.ReplayListScreen;
import ru.pechenkanow.cinereplay.mixin.MinecraftAccessor;
import ru.pechenkanow.cinereplay.net.PacketCodec;
import ru.pechenkanow.cinereplay.render.VideoRenderer;
import ru.pechenkanow.cinereplay.voice.VoicePlayback;

import java.nio.file.Path;
import java.util.*;

/**
 * Сердце просмотра реплея. Создаёт "фейковое" соединение, через которое клиент Minecraft
 * получает записанные пакеты так, будто играет на сервере.
 * Время управляется тиками клиента: скорость реплея = скорость тиков.
 */
public final class ReplayHandler {
    private static ReplayHandler INSTANCE;
    private static final Set<Connection> REPLAY_CONNECTIONS = Collections.newSetFromMap(new WeakHashMap<>());

    private final ReplayFile file;
    private final ReplayMeta meta;
    private final ReplayFilter filter = new ReplayFilter(this);
    private final ReplayCamera camera = new ReplayCamera();
    private final CameraPath path;
    private final VoicePlayback voice;
    private final GameProfile cameraProfile;

    private PrefetchReader reader;
    private Connection connection;
    private EmbeddedChannel channel;

    private long currentTime;
    private boolean paused;
    private float speed;
    private boolean ended;
    private boolean seeking;
    private boolean restarting;
    private boolean exiting;
    private boolean snapCameraOnTeleport = true;
    private int recordedPlayerId = Integer.MIN_VALUE;
    private List<Packet<? super ClientGamePacketListener>> bundle;
    /** Камера проигрывает траекторию из ключевых кадров. */
    private boolean pathPlayback;
    private final Set<Class<?>> loggedErrors = new HashSet<>();

    // --- Снимки для быстрой перемотки ---
    private final ReplaySnapshots snapshots = new ReplaySnapshots();
    private net.minecraft.network.protocol.game.CommonPlayerSpawnInfo trackedSpawn;
    private net.minecraft.world.level.ChunkPos viewCenter;
    private int chunkRadius = 8;
    private long lastProcessedTime;
    private boolean editorAutoOpened;

    private ReplayHandler(ReplayFile file) {
        this.file = file;
        this.meta = file.meta();
        this.path = CameraPath.load(file.path());
        this.voice = new VoicePlayback(file.readVoice());
        this.speed = CineConfig.get().defaultReplaySpeed;
        this.cameraProfile = new GameProfile(UUID.nameUUIDFromBytes(("CineReplayCamera").getBytes()), "CineCamera");
    }

    // =================================================================== статика

    public static boolean isActive() {
        return INSTANCE != null;
    }

    public static ReplayHandler get() {
        return INSTANCE;
    }

    public static boolean isReplayConnection(Connection c) {
        synchronized (REPLAY_CONNECTIONS) {
            return REPLAY_CONNECTIONS.contains(c);
        }
    }

    /** Открыть реплей. Вызывать из главного меню (вне мира). */
    public static void start(Path replayPath) {
        start(replayPath, 0);
    }

    private long resumeMs;

    /** Открыть реплей и (если resume > 0) сразу перейти к этому моменту. */
    public static void start(Path replayPath, long resume) {
        Minecraft mc = Minecraft.getInstance();
        if (INSTANCE != null) return;
        if (mc.level != null) {
            CineReplay.LOGGER.warn("Нельзя открыть реплей, находясь в мире");
            return;
        }
        ReplayFile f = null;
        try {
            f = new ReplayFile(replayPath);
            if (f.meta().protocolVersion != 0 && f.meta().protocolVersion != net.minecraft.SharedConstants.getProtocolVersion()) {
                CineReplay.LOGGER.warn("Реплей записан на другой версии протокола ({}), возможны ошибки", f.meta().protocolVersion);
            }
            INSTANCE = new ReplayHandler(f);
            INSTANCE.resumeMs = resume;
            INSTANCE.connect();
        } catch (Exception e) {
            CineReplay.LOGGER.error("Не удалось открыть реплей", e);
            if (INSTANCE != null) {
                try {
                    INSTANCE.closeConnection();
                } catch (Throwable ignored) {
                }
            }
            INSTANCE = null;
            // Закрываем файл сразу, иначе Windows не даст его удалить / переименовать
            if (f != null) {
                try {
                    f.close();
                } catch (Exception ignored) {
                }
            }
            try {
                if (mc.getConnection() == null && mc.level == null) {
                    ((MinecraftAccessor) mc).cinereplay$setPendingConnection(null);
                }
            } catch (Throwable ignored) {
            }
            mc.setScreen(new net.minecraft.client.gui.screens.AlertScreen(
                    () -> mc.setScreen(new ReplayListScreen(new TitleScreen())),
                    Component.literal("Не удалось открыть реплей"),
                    Component.literal(String.valueOf(e.getMessage()))));
        }
    }

    // =================================================================== соединение

    /** Обработчик в начале пайплайна: всё, что клиент пытается отправить "серверу", выбрасываем. */
    private static final class Sink extends ChannelDuplexHandler {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            ReferenceCountUtil.release(msg);
            promise.setSuccess();
        }
    }

    private void connect() throws Exception {
        Minecraft mc = Minecraft.getInstance();
        reader = new PrefetchReader(file.openPackets());
        currentTime = 0;
        lastProcessedTime = 0;
        ended = false;
        bundle = null;
        recordedPlayerId = Integer.MIN_VALUE;
        snapshots.clear();
        viewCenter = null;

        connection = new Connection(PacketFlow.CLIENTBOUND);
        synchronized (REPLAY_CONNECTIONS) {
            REPLAY_CONNECTIONS.add(connection);
        }
        channel = new EmbeddedChannel(new Sink(), connection);

        mc.getDownloadedPackSource().configureForServerControl(connection,
                CineConfig.get().replayServerResourcePacks ? ServerPackManager.PackPromptStatus.ALLOWED : ServerPackManager.PackPromptStatus.DECLINED);
        ClientHandshakePacketListenerImpl login = new ClientHandshakePacketListenerImpl(connection, mc, null,
                new ReplayListScreen(new TitleScreen()), false, null, status -> {
        }, new LevelLoadTracker(), null);
        connection.setupInboundProtocol(LoginProtocols.CLIENTBOUND, login);
        ((MinecraftAccessor) mc).cinereplay$setPendingConnection(connection);
        mc.setScreen(new GenericMessageScreen(Component.translatable("cinereplay.msg.loading",
                ReplayLibrary.displayServer(file.path(), meta))));

        handle(new ClientboundLoginFinishedPacket(cameraProfile));
        // Конфигурация и стартовые пакеты (время 0) - сразу
        processUntil(0);
    }

    private void closeConnection() {
        try {
            if (channel != null) channel.close();
        } catch (Throwable ignored) {
        }
        try {
            if (reader != null) reader.close();
        } catch (Exception ignored) {
        }
        channel = null;
        connection = null;
        reader = null;
    }

    // =================================================================== обработка пакетов

    @SuppressWarnings("unchecked")
    private void handle(Packet<?> packet) {
        if (connection == null) return;
        PacketListener listener = connection.getPacketListener();
        if (listener == null) return;
        try {
            if (listener.shouldHandleMessage(packet)) {
                ((Packet<PacketListener>) packet).handle(listener);
            }
        } catch (Throwable t) {
            if (loggedErrors.add(packet.getClass())) {
                CineReplay.LOGGER.warn("Ошибка обработки пакета {} в реплее: {}", packet.getClass().getSimpleName(), t.toString());
            }
        }
    }

    /** Обрабатывает все записи до времени t включительно. */
    private void processUntil(long t) {
        Minecraft mc = Minecraft.getInstance();
        int safety = 0;
        while (reader != null) {
            PrefetchReader.Item item = reader.peekItem();
            ReplayFile.Entry e = item == null ? null : item.entry();
            if (e == null) {
                ended = true;
                return;
            }
            boolean noWorld = mc.level == null;
            if (!noWorld && e.timeMs() > t) return;
            if (noWorld && e.timeMs() > t) {
                // Мира нет (идёт (ре)конфигурация) - догоняем без ожидания
                currentTime = Math.max(currentTime, e.timeMs());
            }
            if (seeking && !noWorld && bundle == null && e.timeMs() > lastProcessedTime) {
                maybeSnapshot(lastProcessedTime);
            }
            reader.nextItem();
            processEntry(e, item);
            lastProcessedTime = Math.max(lastProcessedTime, e.timeMs());
            if (connection == null) return; // реплей закрыт во время обработки
            if (++safety > 5_000_000) return;
        }
    }

    @SuppressWarnings("unchecked")
    private void processEntry(ReplayFile.Entry e, PrefetchReader.Item item) {
        switch (e.kind()) {
            case ReplayFormat.KIND_BUNDLE_START -> bundle = new ArrayList<>();
            case ReplayFormat.KIND_BUNDLE_END -> {
                List<Packet<? super ClientGamePacketListener>> b = bundle;
                bundle = null;
                if (b != null && !b.isEmpty()) handle(new ClientboundBundlePacket(b));
            }
            case ReplayFormat.KIND_CONFIG -> {
                Packet<?> p;
                try {
                    p = PacketCodec.decode(PacketCodec.config(), e.data());
                } catch (Throwable t) {
                    logDecode(t);
                    return;
                }
                p = filter.filterConfig(p);
                if (p != null) handle(p);
            }
            case ReplayFormat.KIND_PLAY -> {
                if (connection == null || !(connection.getPacketListener() instanceof ClientPacketListener cpl)) return;
                var codec = PacketCodec.play(cpl.registryAccess());
                reader.setPlayCodec(codec);
                Packet<?> p;
                Packet<?> pre = item != null ? item.decodedWith(codec) : null;
                if (pre != null) {
                    p = pre; // декодирован заранее в фоне
                } else {
                    try {
                        p = PacketCodec.decode(codec, e.data());
                    } catch (Throwable t) {
                        logDecode(t);
                        return;
                    }
                }
                p = filter.filterPlay(p, seeking);
                if (p == null) return;
                if (bundle != null) bundle.add((Packet<? super ClientGamePacketListener>) p);
                else handle(p);
                if (p instanceof net.minecraft.network.protocol.game.ClientboundLoginPacket) {
                    // Камере нужна запись в таблисте с режимом наблюдателя, иначе клиент не считает её спектатором
                    try {
                        handle(ru.pechenkanow.cinereplay.record.SnapshotBuilder.singleInfo(cpl.registryAccess(), cameraProfile,
                                net.minecraft.world.level.GameType.SPECTATOR, false));
                    } catch (Throwable t) {
                        CineReplay.LOGGER.warn("Не удалось добавить камеру в таблист", t);
                    }
                }
            }
            default -> {
            }
        }
    }

    private void logDecode(Throwable t) {
        if (loggedErrors.add(t.getClass())) {
            CineReplay.LOGGER.warn("Не удалось декодировать пакет из реплея: {}", t.toString());
        }
    }

    // =================================================================== события из фильтра

    void markChunkDirty(int x, int z) {
        snapshots.markDirty(x, z);
    }

    private boolean sawResourcePack;
    /** Сколько тиков после перемотки ставить сущности сразу на место (на паузе они не двигаются сами). */
    private int snapAfterSeek;

    /**
     * После перемотки сущности получают новые координаты как "плавный переход", который выполняется
     * только в тиках сущностей. На паузе тики стоят - поэтому раньше игроки появлялись на новом месте
     * только после снятия паузы. Ставим всех сразу в конечную точку.
     */
    /** Сразу поставить сущности на места после перемотки. */
    public void snapNow() {
        snapEntities(Minecraft.getInstance());
    }

    private void snapEntities(Minecraft mc) {
        if (mc.level == null) return;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e == mc.player) continue;
            try {
                var ih = e.getInterpolation();
                if (ih != null && ih.hasActiveInterpolation()) {
                    e.snapTo(ih.position(), ih.yRot(), ih.xRot());
                    ih.cancel();
                }
                if (e instanceof net.minecraft.world.entity.LivingEntity le) {
                    le.yHeadRotO = le.yHeadRot;
                    le.yBodyRotO = le.yBodyRot;
                }
                e.setOldPosAndRot();
            } catch (Throwable ignored) {
            }
        }
    }
    private long loadingScreenSince;

    void onResourcePack() {
        sawResourcePack = true;
    }

    void onSpawnInfo(net.minecraft.network.protocol.game.CommonPlayerSpawnInfo spawn) {
        this.trackedSpawn = spawn;
    }

    void onChunkCenter(int x, int z) {
        this.viewCenter = new net.minecraft.world.level.ChunkPos(x, z);
    }

    void onChunkRadius(int r) {
        this.chunkRadius = r;
    }

    void onRecordedLogin(int playerId) {
        this.recordedPlayerId = playerId;
        this.snapCameraOnTeleport = true;
    }

    /** Ресурспаки, уже применённые в этом реплее (повторная загрузка = долгая перезагрузка ресурсов). */
    private final java.util.Set<java.util.UUID> appliedPacks = new java.util.HashSet<>();

    boolean firstTimePack(java.util.UUID id) {
        return appliedPacks.add(id);
    }

    // Что сохранить при смене измерения (новый мир = новый игрок-камера и экран загрузки)
    private float respawnYaw, respawnPitch, respawnFlySpeed = -1;
    private net.minecraft.client.gui.screens.Screen screenBeforeLoading;
    private Object playerBeforeRespawn;

    void onRecordedRespawn() {
        Minecraft mc = Minecraft.getInstance();
        // Камера следит за целью (облёт/слежка) - цель найдётся снова, телепорт не нужен
        this.snapCameraOnTeleport = camera.mode() == ReplayCamera.Mode.FREE && !camera.isFollowingPath();
        if (mc.player != null) {
            respawnYaw = mc.player.getYRot();
            respawnPitch = mc.player.getXRot();
            respawnFlySpeed = mc.player.getAbilities().getFlyingSpeed();
            playerBeforeRespawn = mc.player;
        }
        if (mc.screen != null && !(mc.screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)) {
            screenBeforeLoading = mc.screen;
        }
        if (mc.player != null && mc.getCameraEntity() != mc.player) {
            // Смотрели глазами записавшего - после перехода в другое измерение вернёмся к нему
            Entity cam = mc.getCameraEntity();
            if (cam != null && cam.getId() == recordedPlayerId) respectateTicks = 100;
            mc.setCameraEntity(mc.player);
        }
    }

    /** Сколько тиков ещё пытаться снова смотреть глазами записавшего после смены измерения. */
    private int respectateTicks;

    void onRecordedTeleport(Vec3 pos, float yaw, float pitch) {
        if (snapCameraOnTeleport && !restarting) {
            snapCameraOnTeleport = false;
            camera.teleport(pos.x, pos.y, pos.z, yaw, pitch);
        }
    }

    // =================================================================== тик / кадр

    /** Начало клиентского тика. */
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (connection == null) return;
        if (!connection.isConnected()) {
            if (!restarting) onExternalExit();
            return;
        }
        if (mc.level == null) {
            // (Ре)конфигурация - соединение должен тикать кто-то, кроме мира
            connection.tick();
            processUntil(currentTime);
            return;
        }
        boolean rendering = VideoRenderer.isRendering();
        // Экран загрузки мира: в реплее камера - зритель, ждать чанков не нужно. Закрываем почти сразу
        // (иначе при отсутствии пакета "начало загрузки" ванилла ждёт до 30 секунд).
        if (mc.screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen && mc.player != null) {
            if (loadingScreenSince == 0) loadingScreenSince = System.currentTimeMillis();
            else if (System.currentTimeMillis() - loadingScreenSince > 100) {
                // Возвращаем редактор (или другой экран), который был открыт до перехода
                var back = screenBeforeLoading;
                screenBeforeLoading = null;
                mc.setScreen(back);
                loadingScreenSince = 0;
            }
        } else {
            loadingScreenSince = 0;
            screenBeforeLoading = null;
        }
        // Новый игрок-камера после смены измерения: вернуть взгляд и скорость полёта
        if (playerBeforeRespawn != null && mc.player != null && mc.player != playerBeforeRespawn) {
            playerBeforeRespawn = null;
            mc.player.setYRot(respawnYaw);
            mc.player.setXRot(respawnPitch);
            mc.player.yRotO = respawnYaw;
            mc.player.xRotO = respawnPitch;
            if (respawnFlySpeed > 0) mc.player.getAbilities().setFlyingSpeed(respawnFlySpeed);
        }
        boolean frozen = paused && !rendering;
        // Дорожка скорости (замедления/ускорения) - работает при воспроизведении
        if (!frozen) {
            float sp = path.speedAt(currentTime);
            if (!Float.isNaN(sp)) setSpeed(sp);
        }
        mc.level.tickRateManager().setFrozen(frozen);
        if (!frozen) {
            currentTime += msPerTick();
            if (ended && currentTime >= meta.durationMs) {
                currentTime = Math.max(meta.durationMs, 0);
                if (!rendering) paused = true;
            }
        }
        processUntil(currentTime);
        if (respectateTicks > 0) {
            respectateTicks--;
            Entity rp = mc.level.getEntity(recordedPlayerId);
            if (rp != null && rp != mc.player) {
                mc.setCameraEntity(rp);
                respectateTicks = 0;
            }
        }
        if (snapAfterSeek > 0) {
            snapEntities(mc);
            snapAfterSeek--;
        }

        // Повтор отрезка In..Out
        if (path.loop && path.hasRange() && !rendering && !paused && !pathPlayback && currentTime >= path.outPoint) {
            seek(path.inPoint);
            paused = false;
        }
        path.env.apply(mc, currentTime);

        // Сразу после загрузки открываем редактор - всё управление под рукой
        if (!editorAutoOpened && mc.screen == null && currentTime > 1000 && !rendering) {
            editorAutoOpened = true;
            if (resumeMs > 1000) {
                long r = Math.min(resumeMs, duration() - 500);
                resumeMs = 0;
                seek(r);
            }
            mc.setScreen(new ru.pechenkanow.cinereplay.gui.ReplayEditorScreen());
        }

        // Камера ещё не поставлена (не было телепорта) - ставим к записавшему игроку
        if (snapCameraOnTeleport && currentTime > 1500 && !restarting) {
            Entity rp = recordedPlayer();
            if (rp != null) {
                snapCameraOnTeleport = false;
                camera.teleport(rp.getX(), rp.getY(), rp.getZ(), rp.getYRot(), rp.getXRot());
            }
        }

        // Камера смотрит глазами сущности, которая исчезла - возвращаемся
        Entity cam = mc.getCameraEntity();
        if (cam != null && cam != mc.player && cam.isRemoved()) {
            mc.setCameraEntity(mc.player);
        }

        if (!rendering && !pathPlayback && bundle == null && !(mc.screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)) {
            maybeSnapshot(currentTime);
        }

        boolean playVoice = !paused && !rendering && Math.abs(speed - 1.0f) < 0.01f && !seeking;
        voice.tick(currentTime, playVoice);
    }

    /** Выделенный в редакторе кадр (подсвечивается в мире). */
    private ru.pechenkanow.cinereplay.camera.CameraKeyframe selectedKeyframe;

    public void setSelectedKeyframe(ru.pechenkanow.cinereplay.camera.CameraKeyframe k) {
        this.selectedKeyframe = k;
    }

    public ru.pechenkanow.cinereplay.camera.CameraKeyframe selectedKeyframe() {
        return selectedKeyframe;
    }

    /** Перед рендером каждого кадра. */
    public void onFrame() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        boolean rendering = VideoRenderer.isRendering();
        path.env.apply(mc, exactTime());
        if (screenshotPending > 0 && --screenshotPending == 0) takeScreenshotNow(mc);
        if (pathPlayback || rendering) {
            double et = exactTime();
            double[] s = path.sample(et);
            if (s != null) {
                double shake = CineConfig.get().cameraShake;
                if (shake > 0.001) {
                    // Плавный "ручной" шум: сумма синусов с разными частотами (детерминирован по времени)
                    double ts = et / 1000.0;
                    s[3] += shake * 1.6 * (Math.sin(ts * 1.7) * 0.6 + Math.sin(ts * 3.1 + 1.3) * 0.3 + Math.sin(ts * 7.3 + 0.7) * 0.1);
                    s[4] += shake * 1.1 * (Math.sin(ts * 2.3 + 2.1) * 0.6 + Math.sin(ts * 4.7 + 0.4) * 0.3 + Math.sin(ts * 9.1) * 0.1);
                    s[5] += shake * 0.6 * Math.sin(ts * 1.3 + 0.9);
                }
                camera.applyPathSample(s);
            }
            if (pathPlayback && !rendering && currentTime >= path.endTime() && !paused) {
                pathPlayback = false;
                paused = true;
                camera.stopFollowingPath();
            }
        } else if (camera.isFollowingPath()) {
            camera.stopFollowingPath();
        }
        boolean editor = mc.screen instanceof ru.pechenkanow.cinereplay.gui.ReplayEditorScreen ed && ed.allowsCameraInput();
        camera.setEditorControl(editor);
        camera.onFrame(mc.screen == null || editor);
        if (!rendering && !camera.isFollowingPath() && CineConfig.get().showPathInWorld && !mc.options.hideGui) {
            ru.pechenkanow.cinereplay.camera.PathPreview.draw(path, selectedKeyframe, exactTime());
        }
    }

    // ------------------------------------------------------------- скриншот

    private int screenshotPending;
    private boolean hudBeforeShot;
    private boolean coverShot;

    /** Сделать скриншот без интерфейса (через кадр - чтобы интерфейс успел скрыться). */
    public void requestScreenshot() {
        Minecraft mc = Minecraft.getInstance();
        if (screenshotPending > 0) return;
        hudBeforeShot = mc.options.hideGui;
        mc.options.hideGui = true;
        coverShot = false;
        screenshotPending = 3;
    }

    /** Текущий кадр (без интерфейса) - обложка реплея в списке. */
    public void requestCover() {
        requestScreenshot();
        coverShot = true;
    }

    private void takeScreenshotNow(Minecraft mc) {
        if (coverShot) {
            coverShot = false;
            try {
                net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget(), img -> {
                    mc.options.hideGui = hudBeforeShot;
                    ReplayLibrary.saveThumbFromFrame(img, ReplayLibrary.thumbPath(file.path()));
                    ReplayLibrary.releaseThumb(file.path());
                    if (mc.player != null) mc.player.displayClientMessage(Component.literal("§6[CineReplay]§r Обложка реплея обновлена"), true);
                });
            } catch (Throwable t) {
                mc.options.hideGui = hudBeforeShot;
            }
            return;
        }
        try {
            net.minecraft.client.Screenshot.grab(mc.gameDirectory, mc.getMainRenderTarget(), msg -> mc.execute(() -> {
                mc.options.hideGui = hudBeforeShot;
                if (mc.player != null) mc.player.displayClientMessage(msg, false);
            }));
        } catch (Throwable t) {
            mc.options.hideGui = hudBeforeShot;
            CineReplay.LOGGER.warn("Скриншот не удался", t);
        }
    }

    /** Захват скриншота выполнен - вернуть интерфейс, если колбэк не пришёл. */
    public boolean isTakingScreenshot() {
        return screenshotPending > 0;
    }

    // ------------------------------------------------------------- закладки

    public void addBookmark() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        CameraPath.Bookmark b = new CameraPath.Bookmark();
        b.name = "Закладка " + (path.bookmarks.size() + 1);
        b.x = mc.player.getX();
        b.y = mc.player.getY();
        b.z = mc.player.getZ();
        b.yaw = mc.player.getYRot();
        b.pitch = mc.player.getXRot();
        b.roll = camera.roll();
        b.fov = camera.fov();
        path.bookmarks.add(b);
        path.save(file.path());
    }

    public void gotoBookmark(CameraPath.Bookmark b) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        mc.setCameraEntity(mc.player);
        if (camera.isFollowingPath()) camera.stopFollowingPath();
        pathPlayback = false;
        camera.teleport(b.x, b.y, b.z, b.yaw, b.pitch);
        camera.setRoll(b.roll);
        camera.setFov(b.fov);
    }

    /** Точное время реплея с учётом доли тика (для плавной камеры). */
    public double exactTime() {
        if (paused) return currentTime;
        float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
        double mpt = msPerTick();
        return currentTime - mpt + partial * mpt;
    }

    /**
     * Выше этой скорости игра не успевает делать тики чаще (8x = 160 тиков в секунду),
     * поэтому дальше ускоряем, проматывая за один тик больше времени реплея.
     */
    public static final float MAX_TICK_SPEED = 8f;

    /** Сколько миллисекунд реплея проходит за один тик. */
    public long msPerTick() {
        return Math.round(50.0 * Math.max(1f, speed / MAX_TICK_SPEED));
    }

    /** Миллисекунд на тик (для миксина Minecraft.getTickTargetMillis). */
    public float tickTargetMillis() {
        return 50.0f / Math.max(0.01f, Math.min(speed, MAX_TICK_SPEED));
    }

    // =================================================================== управление

    public long time() {
        return currentTime;
    }

    public long duration() {
        return Math.max(meta.durationMs, currentTime);
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean p) {
        if (!p && ended && currentTime >= meta.durationMs) {
            // С конца - начинаем сначала
            seek(0);
        }
        this.paused = p;
    }

    public void togglePause() {
        setPaused(!paused);
    }

    public float speed() {
        return speed;
    }

    public void setSpeed(float s) {
        this.speed = Math.max(0.02f, Math.min(128f, s));
    }

    public boolean isSeeking() {
        return seeking;
    }

    /** Сделать снимок, если давно не делали (время t уже полностью применено). */
    private void maybeSnapshot(long t) {
        Minecraft mc = Minecraft.getInstance();
        if (connection == null || mc.level == null || mc.player == null || bundle != null) return;
        if (!(connection.getPacketListener() instanceof ClientPacketListener cpl)) return;
        if (t < 3000 || recordedPlayerId == Integer.MIN_VALUE) return;
        long interval = Math.max(5, CineConfig.get().snapshotIntervalSec) * 1000L;
        if (snapshots.count() > 0 && snapshots.hasNear(t, interval)) return;
        if (reader == null) return;
        try {
            snapshots.take(mc, cpl, t, reader.position(), trackedSpawn, recordedPlayerId, chunkRadius,
                    viewCenter != null ? viewCenter : mc.player.chunkPosition());
        } catch (Throwable ex) {
            CineReplay.LOGGER.warn("Не удалось сделать снимок реплея", ex);
        }
    }

    /** Время ближайших снимков (для отметок на таймлайне). */
    public List<Long> snapshotTimes() {
        return snapshots.times();
    }

    /**
     * Перемотка на время t (мс).
     * Вперёд - быстрая промотка; назад - со снимка мира без переподключения.
     */
    public void seek(long t) {
        snapAfterSeek = 3;
        {
            var scr = Minecraft.getInstance().screen;
            if (scr != null && !(scr instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)
                    && !(scr instanceof GenericMessageScreen)) screenBeforeLoading = scr;
        }
        t = Math.max(0, Math.min(t, duration()));
        Minecraft mc = Minecraft.getInstance();
        if (connection == null) return;
        Object listener = connection.getPacketListener();
        ReplaySnapshots.Snapshot snap = snapshots.best(t, listener);
        boolean useSnapshot = snap != null && mc.level != null
                && (t < currentTime || snap.timeMs > currentTime + 10_000);
        if (t >= currentTime && !useSnapshot) {
            seeking = true;
            try {
                processUntil(t);
            } finally {
                seeking = false;
            }
            currentTime = t;
            voice.seek(t);
            snapEntities(mc);
            return;
        }
        if (useSnapshot) {
            try {
                restoreSnapshot(snap, t);
                snapEntities(mc);
                return;
            } catch (Throwable e) {
                CineReplay.LOGGER.error("Не удалось перемотать со снимка, перезапускаю реплей", e);
            }
        }
        fullRestart(t);
    }

    /**
     * Перемотка перенесла в другое измерение (Незер/Энд/обычный мир): старые координаты камеры там
     * бессмысленны - ставим камеру рядом с записавшим игроком (или пересчитываем 1:8 для Незера).
     */
    private void fixCameraDimension(String oldDim, float yaw, float pitch) {
        String now = CameraPath.currentDimension();
        if (oldDim == null || now == null || oldDim.equals(now)) return;
        Minecraft mc = Minecraft.getInstance();
        Entity rp = mc.level != null ? mc.level.getEntity(recordedPlayerId) : null;
        if (rp != null && rp != mc.player) {
            var look = rp.getLookAngle();
            camera.teleport(rp.getX() - look.x * 3, rp.getY() + 1.5, rp.getZ() - look.z * 3, rp.getYRot(), 20f);
            return;
        }
        double f = 1;
        if (oldDim.equals("overworld") && now.equals("the_nether")) f = 1 / 8.0;
        else if (oldDim.equals("the_nether") && now.equals("overworld")) f = 8;
        camera.teleport(camera.x() * f, Math.max(camera.y(), 70), camera.z() * f, yaw, pitch);
        snapCameraOnTeleport = true; // а когда придёт позиция игрока - встанем к нему
    }

    /** Сбросить мир на месте и применить снимок, затем домотать до t. */
    private void restoreSnapshot(ReplaySnapshots.Snapshot snap, long t) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        String oldDim = CameraPath.currentDimension();
        ClientPacketListener cpl = (ClientPacketListener) connection.getPacketListener();
        List<ReplayFile.Entry> entries = snap.entries();
        float yaw = mc.player != null ? mc.player.getYRot() : 0, pitch = mc.player != null ? mc.player.getXRot() : 0;
        Entity camTarget = mc.getCameraEntity() != mc.player ? mc.getCameraEntity() : null;
        int camTargetId = camTarget != null ? camTarget.getId() : Integer.MIN_VALUE;
        seeking = true;
        try {
            voice.stopAll();
            WorldReset.reset(mc, cpl, cameraProfile.id(), snap.dimension, snap.spawnInfo, viewCenter, this::handle);
            snapshots.clearChunkCache();
            bundle = null;
            for (ReplayFile.Entry e : entries) processRawPlay(e, cpl);
            bundle = null;
            // Поток пакетов - с позиции снимка
            try {
                reader.close();
            } catch (Exception ignored) {
            }
            reader = new PrefetchReader(file.openPackets());
            reader.setPlayCodec(PacketCodec.play(cpl.registryAccess()));
            reader.skipTo(snap.readerPos);
            ended = false;
            currentTime = snap.timeMs;
            lastProcessedTime = snap.timeMs;
            recordedPlayerId = snap.recordedPlayerId;
            trackedSpawn = snap.spawnInfo;
            viewCenter = snap.center;
            chunkRadius = snap.chunkRadius;
            snapCameraOnTeleport = false;
            processUntil(t);
            currentTime = t;
        } finally {
            seeking = false;
        }
        if (mc.player != null) {
            mc.player.setYRot(yaw);
            mc.player.setXRot(pitch);
            mc.player.yRotO = yaw;
            mc.player.xRotO = pitch;
            if (camTargetId != Integer.MIN_VALUE && mc.level != null) {
                Entity again = mc.level.getEntity(camTargetId);
                mc.setCameraEntity(again != null ? again : mc.player);
            }
            fixCameraDimension(oldDim, yaw, pitch);
        }
        voice.seek(t);
    }

    /** Применить пакет снимка (без фильтра - он уже "отфильтрован" клиентом). */
    @SuppressWarnings("unchecked")
    private void processRawPlay(ReplayFile.Entry e, ClientPacketListener cpl) {
        switch (e.kind()) {
            case ReplayFormat.KIND_BUNDLE_START -> bundle = new ArrayList<>();
            case ReplayFormat.KIND_BUNDLE_END -> {
                List<Packet<? super ClientGamePacketListener>> b = bundle;
                bundle = null;
                if (b != null && !b.isEmpty()) handle(new ClientboundBundlePacket(b));
            }
            case ReplayFormat.KIND_PLAY -> {
                Packet<?> p;
                try {
                    p = PacketCodec.decode(PacketCodec.play(cpl.registryAccess()), e.data());
                } catch (Throwable t) {
                    logDecode(t);
                    return;
                }
                if (bundle != null) bundle.add((Packet<? super ClientGamePacketListener>) p);
                else handle(p);
            }
            default -> {
            }
        }
    }

    /** Старый способ: переподключиться и промотать с начала (если снимков ещё нет). */
    private void fullRestart(long t) {
        snapAfterSeek = 60;
        Minecraft mc = Minecraft.getInstance();
        double cx = camera.x(), cy = camera.y(), cz = camera.z();
        float yaw = mc.player != null ? mc.player.getYRot() : 0, pitch = mc.player != null ? mc.player.getXRot() : 0;
        float roll = camera.roll(), fov = camera.fov();
        boolean wasPaused = paused;
        boolean hadCamera = camera.isInitialized();
        String oldDim = CameraPath.currentDimension();
        restarting = true;
        seeking = true;
        try {
            voice.stopAll();
            closeConnection();
            mc.disconnect(new GenericMessageScreen(Component.translatable("cinereplay.msg.seeking")), true);
            connect();
            processUntil(t);
            currentTime = t;
        } catch (Exception e) {
            CineReplay.LOGGER.error("Ошибка перемотки", e);
        } finally {
            seeking = false;
            restarting = false;
        }
        if (hadCamera) {
            camera.teleport(cx, cy, cz, yaw, pitch);
            camera.setRoll(roll);
            camera.setFov(fov);
            fixCameraDimension(oldDim, yaw, pitch);
        }
        snapCameraOnTeleport = false;
        paused = wasPaused;
        voice.seek(t);
    }

    public void exit() {
        if (exiting) return;
        exiting = true;
        Minecraft mc = Minecraft.getInstance();
        path.lastViewMs = currentTime;
        path.save(file.path());
        path.env.restore(mc);
        voice.stopAll();
        pathPlayback = false;
        if (VideoRenderer.isRendering()) VideoRenderer.get().cancel();
        closeConnection();
        if (mc.level != null) {
            // Если сервер не присылал ресурспаков - не трогаем ресурсы (выход без перезагрузки)
            mc.disconnect(new ReplayListScreen(new TitleScreen()), !sawResourcePack);
        }
        finishCleanup();
        mc.setScreen(new ReplayListScreen(new TitleScreen()));
    }

    /** Пользователь вышел через меню паузы ("Отключиться"). */
    private void onExternalExit() {
        if (exiting) return;
        exiting = true;
        path.lastViewMs = currentTime;
        path.save(file.path());
        path.env.restore(Minecraft.getInstance());
        voice.stopAll();
        closeConnection();
        finishCleanup();
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.level == null) mc.setScreen(new ReplayListScreen(new TitleScreen()));
        });
    }

    /** Вызывается из события отключения Fabric. */
    public static void onDisconnectEvent() {
        ReplayHandler h = INSTANCE;
        if (h == null || h.restarting || h.exiting) return;
        h.onExternalExit();
    }

    private void finishCleanup() {
        try {
            file.close();
        } catch (Exception ignored) {
        }
        INSTANCE = null;
    }

    // =================================================================== камера / зрители

    public ReplayCamera camera() {
        return camera;
    }

    public CameraPath path() {
        return path;
    }

    public ReplayMeta meta() {
        return meta;
    }

    public ReplayFile file() {
        return file;
    }

    public VoicePlayback voice() {
        return voice;
    }

    public boolean isPathPlayback() {
        return pathPlayback;
    }

    /** Проиграть траекторию с начала (или от текущего места, если внутри). */
    public void togglePathPlayback() {
        if (pathPlayback) {
            pathPlayback = false;
            camera.stopFollowingPath();
            paused = true;
            return;
        }
        if (path.size() < 2) return;
        if (currentTime < path.startTime() || currentTime >= path.endTime()) {
            seek(path.startTime());
        }
        pathPlayback = true;
        paused = false;
    }

    public Entity recordedPlayer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || recordedPlayerId == Integer.MIN_VALUE) return null;
        return mc.level.getEntity(recordedPlayerId);
    }

    /** Переключиться на вид от первого лица записывающего игрока / обратно. */
    public void toggleSpectateRecordedPlayer() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (mc.getCameraEntity() != mc.player) {
            mc.setCameraEntity(mc.player);
            return;
        }
        Entity e = recordedPlayer();
        if (e != null) mc.setCameraEntity(e);
    }

    /** Смотреть глазами сущности под прицелом. */
    public void spectateTarget() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (mc.getCameraEntity() != mc.player) {
            mc.setCameraEntity(mc.player);
            return;
        }
        if (mc.crosshairPickEntity != null) {
            mc.setCameraEntity(mc.crosshairPickEntity);
        }
    }

    /** Телепорт камеры к записывающему игроку. */
    public void teleportToRecordedPlayer() {
        Entity e = recordedPlayer();
        Minecraft mc = Minecraft.getInstance();
        if (e != null && mc.player != null) {
            mc.setCameraEntity(mc.player);
            camera.teleport(e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot());
        }
    }
}
