package ru.pechenkanow.cinereplay.record;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.format.VoiceFrame;
import ru.pechenkanow.cinereplay.net.PacketCodec;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Управляет записью: старт (с момента входа или со снимком мира), пауза, маркеры, остановка.
 * Пакеты приходят из сетевого потока (ConnectionMixin) и из главного потока (SelfRecorder).
 */
public final class Recorder {
    public enum State {IDLE, STARTING, RECORDING}

    private static final Recorder INSTANCE = new Recorder();

    private volatile State state = State.IDLE;
    private RecordingWriter writer;
    private ReplayMeta meta;
    private long startNanos;
    private long pausedNanosTotal;
    private long pauseStartedNanos;
    private volatile boolean paused;
    private final SelfRecorder self = new SelfRecorder();
    /** Пакеты из сети, пришедшие пока строился снимок мира. */
    private final List<Object[]> pendingDuringSnapshot = new ArrayList<>();
    private final Set<Class<?>> failedClasses = new HashSet<>();
    private int metaSaveCounter;

    public static Recorder get() {
        return INSTANCE;
    }

    public boolean isRecording() {
        return state != State.IDLE;
    }

    public boolean isPaused() {
        return paused;
    }

    public State state() {
        return state;
    }

    /** Текущее время записи в мс (не идёт во время паузы). */
    public synchronized long time() {
        if (state == State.IDLE) return 0;
        long now = paused ? pauseStartedNanos : System.nanoTime();
        return Math.max(0, (now - startNanos - pausedNanosTotal) / 1_000_000L);
    }

    public ReplayMeta meta() {
        return meta;
    }

    // ------------------------------------------------------------------ старт

    private boolean begin(boolean snapshot) {
        if (state != State.IDLE) return false;
        if (ReplayHandler.isActive()) return false;
        Minecraft mc = Minecraft.getInstance();
        meta = new ReplayMeta();
        meta.mcVersion = SharedConstants.getCurrentVersion().name();
        meta.protocolVersion = SharedConstants.getProtocolVersion();
        meta.modVersion = CineReplay.VERSION;
        meta.startedAt = System.currentTimeMillis();
        meta.startedWithSnapshot = snapshot;
        meta.singleplayer = mc.hasSingleplayerServer();
        ServerData sd = mc.getCurrentServer();
        if (sd == null) sd = lastServer;
        if (meta.singleplayer) {
            meta.serverName = mc.getSingleplayerServer() != null ? mc.getSingleplayerServer().getWorldData().getLevelName() : "Одиночная игра";
            meta.serverAddress = "";
        } else if (sd != null) {
            meta.serverName = sd.name;
            meta.serverAddress = sd.ip;
        } else if (lastAddress != null) {
            meta.serverName = "";
            meta.serverAddress = lastAddress;
        } else {
            meta.serverName = "";
        }
        meta.playerName = mc.getUser().getName();
        meta.playerUuid = String.valueOf(mc.getUser().getProfileId());
        if (mc.level != null) meta.dimension = mc.level.dimension().identifier().getPath();
        else if (LiveConnectionTracker.lastSpawnInfo() != null) meta.dimension = LiveConnectionTracker.lastSpawnInfo().dimension().identifier().getPath();

        String label = serverLabel(meta);
        String template = CineConfig.get().fileNameTemplate;
        LocalDateTime now = LocalDateTime.now();
        String name = template
                .replace("%server%", label)
                .replace("%ip%", meta.serverAddress == null || meta.serverAddress.isEmpty() ? label : meta.serverAddress)
                .replace("%player%", meta.playerName)
                .replace("%world%", dimName(meta.dimension))
                .replace("%date%", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")))
                .replace("%time%", now.format(DateTimeFormatter.ofPattern("HH-mm-ss")))
                .replace("%hm%", now.format(DateTimeFormatter.ofPattern("HH-mm")));
        try {
            writer = new RecordingWriter(ReplayFormat.sanitize(name));
        } catch (Exception e) {
            CineReplay.LOGGER.error("Не удалось начать запись", e);
            message(Component.translatable("cinereplay.msg.record_failed", e.getMessage()));
            return false;
        }
        startNanos = System.nanoTime();
        pausedNanosTotal = 0;
        paused = false;
        self.reset();
        failedClasses.clear();
        metaSaveCounter = 0;
        thumbTaken = false;
        writer.writeMetaSnapshot(meta);
        return true;
    }

    /**
     * Старт в момент входа в мир: пакет логина ещё не обработан.
     * Вызывается из сетевого потока прямо перед записью ClientboundLoginPacket.
     */
    public synchronized void startFromJoin() {
        if (!begin(false)) return;
        for (byte[] cfg : LiveConnectionTracker.configCacheCopy()) {
            writer.writePacket(0, ReplayFormat.KIND_CONFIG, cfg);
        }
        state = State.RECORDING;
        Minecraft.getInstance().execute(() -> message(Component.translatable("cinereplay.msg.record_started")));
    }

    /**
     * Старт посреди игры (по клавише). Строит снимок мира.
     * Вызывается из главного потока.
     */
    public void startWithSnapshot() {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener conn = mc.getConnection();
        if (conn == null || mc.level == null || mc.player == null) return;
        ClientboundLoginPacket login = LiveConnectionTracker.lastLogin();
        if (login == null) {
            message(Component.translatable("cinereplay.msg.record_failed", "no login packet"));
            return;
        }
        synchronized (this) {
            if (!begin(true)) return;
            state = State.STARTING;
            pendingDuringSnapshot.clear();
        }
        try {
            for (byte[] cfg : LiveConnectionTracker.configCacheCopy()) {
                writer.writePacket(0, ReplayFormat.KIND_CONFIG, cfg);
            }
            // Синтетический логин с актуальным измерением
            CommonPlayerSpawnInfo spawn = LiveConnectionTracker.lastSpawnInfo();
            int radius = LiveConnectionTracker.chunkRadius();
            int sim = LiveConnectionTracker.simulationDistance();
            ClientboundLoginPacket synthetic = new ClientboundLoginPacket(mc.player.getId(), login.hardcore(), login.levels(),
                    login.maxPlayers(), radius, sim, login.reducedDebugInfo(), login.showDeathScreen(),
                    login.doLimitedCrafting(), spawn != null ? spawn : login.commonPlayerSpawnInfo(), login.enforcesSecureChat());
            writePlay(0, conn, synthetic);
            // Позиция игрока (как телепорт от сервера) - по ней камера реплея встанет на место
            writePlay(0, conn, new ClientboundPlayerPositionPacket(0,
                    new net.minecraft.world.entity.PositionMoveRotation(mc.player.position(), net.minecraft.world.phys.Vec3.ZERO,
                            mc.player.getYRot(), mc.player.getXRot()), java.util.Set.of()));
            for (Packet<? super ClientGamePacketListener> p : SnapshotBuilder.build(mc, radius)) {
                writePlay(0, conn, p);
            }
        } catch (Throwable t) {
            CineReplay.LOGGER.error("Ошибка при создании снимка мира", t);
        }
        synchronized (this) {
            // Пакеты, пришедшие во время построения снимка
            for (Object[] e : pendingDuringSnapshot) {
                writer.writePacket(0, (Byte) e[0], (byte[]) e[1]);
            }
            pendingDuringSnapshot.clear();
            state = State.RECORDING;
        }
        message(Component.translatable("cinereplay.msg.record_started"));
    }

    // ------------------------------------------------------------------ данные

    /** Пакет из сети в фазе конфигурации (уже закодирован трекером). */
    public void onConfigPacket(byte[] encoded) {
        if (state == State.IDLE) return;
        submit(ReplayFormat.KIND_CONFIG, encoded);
    }

    /** Пакет из сети в игровой фазе. */
    public void onPlayPacket(ClientPacketListener listener, Packet<?> packet) {
        if (state == State.IDLE) return;
        if (paused && isEphemeral(packet)) return;
        if (packet instanceof BundlePacket<?> bundle) {
            submit(ReplayFormat.KIND_BUNDLE_START, null);
            for (Packet<?> sub : bundle.subPackets()) {
                byte[] data = safeEncode(listener, sub);
                if (data != null) submit(ReplayFormat.KIND_PLAY, data);
            }
            submit(ReplayFormat.KIND_BUNDLE_END, null);
        } else {
            byte[] data = safeEncode(listener, packet);
            if (data != null) submit(ReplayFormat.KIND_PLAY, data);
        }
    }

    /** Синтетический пакет (собственный игрок, локальные звуки). Главный поток. */
    public void writeSynthetic(Packet<?> packet) {
        if (state == State.IDLE) return;
        ClientPacketListener conn = Minecraft.getInstance().getConnection();
        if (conn == null) return;
        onPlayPacket(conn, packet);
    }

    public void writeVoice(VoiceFrame frameWithoutTime) {
        if (state != State.RECORDING || paused) return;
        VoiceFrame f = new VoiceFrame(time(), frameWithoutTime.type, frameWithoutTime.channelId, frameWithoutTime.entityId,
                frameWithoutTime.x, frameWithoutTime.y, frameWithoutTime.z, frameWithoutTime.distance,
                frameWithoutTime.whispering, frameWithoutTime.opus);
        meta.hasVoice = true;
        meta.voicePacketCount++;
        writer.writeVoice(f);
    }

    private void writePlay(long time, ClientPacketListener conn, Packet<?> packet) {
        if (packet instanceof BundlePacket<?> bundle) {
            writer.writePacket(time, ReplayFormat.KIND_BUNDLE_START, null);
            for (Packet<?> sub : bundle.subPackets()) {
                byte[] d = safeEncode(conn, sub);
                if (d != null) writer.writePacket(time, ReplayFormat.KIND_PLAY, d);
            }
            writer.writePacket(time, ReplayFormat.KIND_BUNDLE_END, null);
        } else {
            byte[] d = safeEncode(conn, packet);
            if (d != null) writer.writePacket(time, ReplayFormat.KIND_PLAY, d);
        }
    }

    private synchronized void submit(byte kind, byte[] data) {
        if (state == State.STARTING) {
            pendingDuringSnapshot.add(new Object[]{kind, data});
            return;
        }
        if (state != State.RECORDING) return;
        writer.writePacket(time(), kind, data);
    }

    private byte[] safeEncode(ClientPacketListener listener, Packet<?> packet) {
        try {
            return PacketCodec.encode(PacketCodec.play(listener.registryAccess()), packet);
        } catch (Throwable t) {
            synchronized (failedClasses) {
                if (failedClasses.add(packet.getClass())) {
                    CineReplay.LOGGER.warn("Не удалось записать пакет {}: {}", packet.getClass().getSimpleName(), t.toString());
                }
            }
            return null;
        }
    }

    /** Пакеты, которые во время паузы не нужны (эффекты). */
    private static boolean isEphemeral(Packet<?> p) {
        return p instanceof ClientboundSoundPacket || p instanceof ClientboundSoundEntityPacket
                || p instanceof ClientboundLevelParticlesPacket || p instanceof ClientboundAnimatePacket
                || p instanceof ClientboundHurtAnimationPacket || p instanceof ClientboundDamageEventPacket;
    }

    // ------------------------------------------------------------------ управление

    public void tick(Minecraft mc) {
        if (state != State.RECORDING) return;
        self.tick(mc, this);
        // Обложка для списка реплеев: кадр через несколько секунд после начала
        if (!thumbTaken && time() > 4000 && mc.level != null && mc.screen == null && writer != null) {
            thumbTaken = true;
            Path out = writer.tempDir().resolve(ru.pechenkanow.cinereplay.format.ReplayFormat.ENTRY_THUMB);
            try {
                net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget(),
                        img -> ru.pechenkanow.cinereplay.replay.ReplayLibrary.saveThumbFromFrame(img, out));
            } catch (Throwable t) {
                CineReplay.LOGGER.debug("Обложка не снята", t);
            }
        }
        if (++metaSaveCounter >= 20 * 30) { // раз в 30 секунд сохраняем meta для восстановления после краша
            metaSaveCounter = 0;
            meta.durationMs = time();
            writer.writeMetaSnapshot(meta);
        }
    }

    public SelfRecorder self() {
        return self;
    }

    public synchronized void togglePause() {
        if (state != State.RECORDING) return;
        if (paused) {
            pausedNanosTotal += System.nanoTime() - pauseStartedNanos;
            paused = false;
            message(Component.translatable("cinereplay.msg.record_resumed"));
        } else {
            pauseStartedNanos = System.nanoTime();
            paused = true;
            message(Component.translatable("cinereplay.msg.record_paused"));
        }
    }

    public void addMarker(String name) {
        if (state != State.RECORDING) return;
        long t = time();
        meta.markers.add(new ReplayMeta.Marker(t, name == null ? "Маркер " + (meta.markers.size() + 1) : name));
        message(Component.translatable("cinereplay.msg.marker_added", ru.pechenkanow.cinereplay.util.TimeFmt.format(t)));
    }

    // ------------------------------------------------------------- имя сервера

    private boolean thumbTaken;
    private static volatile ServerData lastServer;
    private static volatile String lastAddress;

    /** Вызывается при подключении к серверу (из ConnectScreen). */
    public static void rememberServer(ServerData data, net.minecraft.client.multiplayer.resolver.ServerAddress address) {
        lastServer = data;
        lastAddress = address == null ? null : address.getHost() + (address.getPort() == 25565 ? "" : ":" + address.getPort());
    }

    /** Стандартные имена сервера, которые ничего не говорят ("Сервер Minecraft" и т.п.). */
    private static boolean isDefaultName(String n) {
        if (n == null) return true;
        String s = n.trim().toLowerCase(java.util.Locale.ROOT);
        return s.isEmpty() || s.equals("server") || s.equals("сервер") || s.equals("minecraft server") || s.equals("сервер minecraft")
                || s.equals("servidor de minecraft") || s.equals("minecraft-server") || s.equals("serveur minecraft") || s.equals("recovered");
    }

    /** Понятное название сервера для имени файла и списка: имя из списка серверов, а если оно стандартное - адрес. */
    public static String serverLabel(ReplayMeta m) {
        if (m == null) return "неизвестно";
        if (m.singleplayer) return m.serverName == null || m.serverName.isEmpty() ? "Одиночная игра" : m.serverName;
        String addr = m.serverAddress == null ? "" : m.serverAddress.trim();
        // Адрес без порта по умолчанию и без "play." / "mc." - короче и узнаваемее
        String shortAddr = addr.replaceFirst(":25565$", "");
        if (!isDefaultName(m.serverName)) return m.serverName.trim();
        if (!shortAddr.isEmpty()) return shortAddr;
        return "сервер";
    }

    public static String dimName(String dim) {
        if (dim == null || dim.isEmpty()) return "мир";
        return switch (dim) {
            case "overworld" -> "Верхний мир";
            case "the_nether" -> "Незер";
            case "the_end" -> "Энд";
            default -> dim;
        };
    }

    /** Останавливает запись и упаковывает файл в фоне. */
    public void stop() {
        RecordingWriter w;
        ReplayMeta m;
        synchronized (this) {
            if (state == State.IDLE) return;
            m = meta;
            m.durationMs = time();
            w = writer;
            state = State.IDLE;
            paused = false;
            writer = null;
            meta = null;
        }
        message(Component.literal("Сохраняю запись…"));
        Thread t = new Thread(() -> {
            try {
                Path out = w.finish(m);
                CineReplay.LOGGER.info("Запись сохранена: {}", out);
                Minecraft.getInstance().execute(() -> message(Component.translatable("cinereplay.msg.record_saved", out.getFileName().toString())));
            } catch (Exception e) {
                CineReplay.LOGGER.error("Не удалось сохранить запись", e);
                Minecraft.getInstance().execute(() -> message(Component.translatable("cinereplay.msg.record_failed", e.getMessage())));
            }
        }, "CineReplay-Finish");
        FINISHING.add(t);
        t.start();
    }

    private static final java.util.List<Thread> FINISHING = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** При закрытии игры дождаться упаковки начатых сохранений, иначе файл окажется "восстановленным". */
    public static void awaitPendingSaves() {
        for (Thread t : FINISHING) {
            try {
                t.join(120_000);
            } catch (InterruptedException ignored) {
            }
        }
        FINISHING.clear();
    }

    /** Синхронная остановка (при закрытии игры). */
    public void stopBlocking() {
        RecordingWriter w;
        ReplayMeta m;
        synchronized (this) {
            if (state == State.IDLE) return;
            m = meta;
            m.durationMs = time();
            w = writer;
            state = State.IDLE;
            paused = false;
            writer = null;
            meta = null;
        }
        try {
            Path out = w.finish(m);
            CineReplay.LOGGER.info("Запись сохранена при выходе: {}", out);
        } catch (Exception e) {
            CineReplay.LOGGER.error("Не удалось сохранить запись при выходе (она восстановится при следующем запуске)", e);
        }
    }

    public void toggle() {
        if (isRecording()) stop();
        else startWithSnapshot();
    }

    static void message(Component c) {
        if (!CineConfig.get().notifyInChat) {
            CineReplay.LOGGER.info(c.getString());
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[CineReplay] ").withStyle(net.minecraft.ChatFormatting.GOLD).append(c), false);
        } else {
            CineReplay.LOGGER.info(c.getString());
        }
    }
}
