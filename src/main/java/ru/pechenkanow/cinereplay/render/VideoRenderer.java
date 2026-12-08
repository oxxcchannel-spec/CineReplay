package ru.pechenkanow.cinereplay.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Рендер видео: кадры снимаются с фиксированным шагом времени (не зависит от FPS компьютера),
 * передаются в ffmpeg (mp4) или сохраняются как PNG. Голос SVC сводится в отдельную дорожку
 * и вклеивается в видео.
 * <p>
 * Любая ошибка (ffmpeg упал, закрыл канал и т.д.) только останавливает рендер с сообщением -
 * игра не должна вылетать.
 */
public final class VideoRenderer {
    public static final class Settings {
        public long startMs;
        public long endMs;
        public int fps = 60;
        public float speed = 1.0f;
        public boolean exportVoice = true;
        public boolean hideHud = true;
        public String name = "render";
        /** Результат проверки ffmpeg (null - PNG). */
        public FfmpegProbe.Result ffmpeg;
    }

    private static VideoRenderer INSTANCE;
    /** Очередь рендера: отрезки, которые отрендерятся друг за другом. */
    public static final java.util.List<Settings> QUEUE = new java.util.ArrayList<>();

    /** Запустить очередь (если сейчас ничего не рендерится). */
    public static void startQueue() {
        if (INSTANCE != null || QUEUE.isEmpty()) return;
        start(QUEUE.remove(0));
    }

    private final Settings settings;
    private final Path outDir;
    private final Path videoFile;
    private int width, height;
    private int framesRequested;
    private final AtomicInteger framesDelivered = new AtomicInteger();
    private int totalFrames;
    private float tickResidual;
    private Process ffmpeg;
    private OutputStream ffmpegIn;
    private boolean pngMode;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CineReplay-VideoWriter");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger queued = new AtomicInteger();
    private final ConcurrentSkipListMap<Integer, Object> reorder = new ConcurrentSkipListMap<>();
    private int nextToWrite;
    private volatile boolean failed;
    private volatile String failReason;
    /** После закрытия кадры, ещё летящие с видеокарты, просто выбрасываются. */
    private volatile boolean closed;
    private boolean finishing;
    private boolean oldHideGui;
    private boolean oldPauseOnLostFocus;
    private VoiceMixer mixer;
    private boolean cancelled;
    private int warmupFrames;
    private Object lastLevel;
    private ByteBuffer frameBuf;
    private long renderStartNanos;

    private VideoRenderer(Settings s) {
        this.settings = s;
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
        this.outDir = ReplayFormat.rendersDir();
        this.videoFile = outDir.resolve(ReplayFormat.sanitize(s.name) + "_" + stamp + ".mp4");
    }

    public static boolean isRendering() {
        return INSTANCE != null;
    }

    public static VideoRenderer get() {
        return INSTANCE;
    }

    public Settings settings() {
        return settings;
    }

    public int framesDone() {
        return framesDelivered.get();
    }

    public int totalFrames() {
        return totalFrames;
    }

    public boolean isWarmingUp() {
        return warmupFrames > 0;
    }

    public static void start(Settings s) {
        ReplayHandler h = ReplayHandler.get();
        if (h == null || INSTANCE != null) return;
        Minecraft mc = Minecraft.getInstance();
        VideoRenderer r = new VideoRenderer(s);
        r.width = mc.getMainRenderTarget().width;
        r.height = mc.getMainRenderTarget().height;
        // Число кадров с учётом дорожки скорости (замедления/ускорения)
        boolean allNormal = Math.abs(s.speed - 1f) < 0.01f;
        if (!Float.isNaN(h.path().speedAt(s.startMs))) {
            double frames = 0;
            for (long t = s.startMs; t < s.endMs; t += 10) {
                float sp = h.path().speedAt(t);
                frames += 0.010 * s.fps / Math.max(0.01f, sp);
                if (Math.abs(sp - 1f) > 0.01f) allNormal = false;
            }
            r.totalFrames = (int) Math.max(1, Math.round(frames));
        } else {
            r.totalFrames = (int) Math.max(1, (s.endMs - s.startMs) / 1000.0 * s.fps / s.speed);
        }
        try {
            r.openOutput();
        } catch (Exception e) {
            CineReplay.LOGGER.error("Не удалось начать рендер", e);
            chat(Component.translatable("cinereplay.render.failed", String.valueOf(e.getMessage())));
            r.shutdownQuietly();
            return;
        }
        h.setPaused(true);
        h.seek(s.startMs);
        mc.setScreen(null);
        r.oldHideGui = mc.options.hideGui;
        r.oldPauseOnLostFocus = mc.options.pauseOnLostFocus;
        mc.options.pauseOnLostFocus = false; // иначе при сворачивании окна откроется меню паузы
        mc.getWindow().updateVsync(false); // VSync тормозит рендер до частоты монитора
        if (s.hideHud) mc.options.hideGui = true;
        if (s.exportVoice && allNormal && h.voice().hasVoice()) {
            r.mixer = new VoiceMixer(h.voice().frames(), s.startMs);
        }
        h.setSpeed(s.speed);
        h.voice().stopAll();
        r.warmupFrames = 600; // ждём прогрузки чанков после перемотки (максимум ~10 сек)
        INSTANCE = r;
        h.setPaused(false);
    }

    private void openOutput() throws IOException {
        Files.createDirectories(outDir);
        FfmpegProbe.Result ff = settings.ffmpeg;
        if (ff != null && ff.ok()) {
            List<String> cmd = new ArrayList<>(List.of(ff.path(), "-y", "-hide_banner", "-loglevel", "error",
                    "-f", "rawvideo", "-pix_fmt", "rgba", "-s", width + "x" + height, "-r", String.valueOf(settings.fps),
                    "-i", "-",
                    "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
                    "-c:v", ff.encoder()));
            cmd.addAll(ff.qualityArgs());
            cmd.addAll(List.of("-pix_fmt", "yuv420p", videoFile.toString()));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(outDir.resolve("ffmpeg_log.txt").toFile());
            ffmpeg = pb.start();
            ffmpegIn = ffmpeg.getOutputStream();
            pngMode = false;
        } else {
            if (!CineConfig.get().renderPngSequenceIfNoFfmpeg) {
                throw new IOException(ff == null ? "ffmpeg не проверен" : ff.error());
            }
            pngMode = true;
            Files.createDirectories(pngDir());
            CineReplay.LOGGER.warn("ffmpeg недоступен, сохраняю PNG-кадры в {}", pngDir());
        }
    }

    private Path pngDir() {
        String n = videoFile.getFileName().toString();
        return outDir.resolve(n.substring(0, n.length() - 4) + "_frames");
    }

    // ------------------------------------------------------------------ время

    /**
     * Сколько тиков сделать в этом кадре (вызывается из миксина DeltaTracker.Timer).
     * Возвращает {тиков, частичный тик, дельта}.
     */
    public float[] advance() {
        if (warmupFrames > 0 || finishing || closed) {
            return new float[]{0, tickResidual, 0};
        }
        ReplayHandler h = ReplayHandler.get();
        float speed = h != null ? h.speed() : settings.speed;
        float perFrame = 20f * Math.min(speed, ReplayHandler.MAX_TICK_SPEED) / settings.fps; // дальше - через msPerTick
        tickResidual += perFrame;
        int ticks = (int) tickResidual;
        tickResidual -= ticks;
        return new float[]{ticks, tickResidual, perFrame};
    }

    // ------------------------------------------------------------------ кадры

    /** После отрисовки кадра (хвост GameRenderer.render). */
    public void onFrameRendered() {
        try {
            onFrameRenderedUnsafe();
        } catch (Throwable t) {
            CineReplay.LOGGER.error("Ошибка рендера", t);
            failed = true;
            failReason = t.toString();
            cancel();
        }
    }

    private void onFrameRenderedUnsafe() {
        Minecraft mc = Minecraft.getInstance();
        if (closed) return;
        if (cancelled) {
            finish();
            return;
        }
        if (failed) {
            chat(Component.translatable("cinereplay.render.failed", failReason + " (см. cinereplay/renders/ffmpeg_log.txt)"));
            cancel();
            return;
        }
        // Смена измерения (портал в Незер/Энд): новый мир пустой - ждём прогрузки, кадры не пишем,
        // время реплея не идёт. Экран загрузки сразу закрываем, чтобы он не попал в видео.
        if (mc.screen instanceof net.minecraft.client.gui.screens.LevelLoadingScreen) {
            mc.setScreen(null);
            if (warmupFrames < 60) warmupFrames = 600;
            return;
        }
        if (mc.level != lastLevel) {
            boolean changed = lastLevel != null;
            lastLevel = mc.level;
            if (changed) {
                warmupFrames = 600;
                return;
            }
        }
        if (warmupFrames > 0) {
            warmupFrames--;
            if (warmupFrames < 580 && mc.levelRenderer.hasRenderedAllSections()) warmupFrames = 0;
            return;
        }
        if (finishing) {
            if (framesDelivered.get() >= framesRequested) finish();
            return;
        }
        ReplayHandler h = ReplayHandler.get();
        if (h == null) {
            cancel();
            return;
        }
        if (mixer != null && mc.gameRenderer != null) {
            var cam = mc.gameRenderer.getMainCamera();
            mixer.advanceTo((long) h.exactTime(), cam.position(), cam.yRot());
        }
        RenderTarget target = mc.getMainRenderTarget();
        if ((target.width != width || target.height != height) && !pngMode) {
            chat(Component.translatable("cinereplay.render.resized"));
            cancel();
            return;
        }
        // Ограничиваем очередь кадров в памяти (ждём только поток записи, не видеокарту)
        long waitStart = System.currentTimeMillis();
        while (queued.get() > 12 && !failed && System.currentTimeMillis() - waitStart < 30_000) {
            try {
                Thread.sleep(2);
            } catch (InterruptedException ignored) {
            }
        }
        if (failed) return;
        if (renderStartNanos == 0) renderStartNanos = System.nanoTime();
        final int frameIndex = framesRequested++;
        if (frameIndex % 10 == 0) updateTitle(mc);
        Screenshot.takeScreenshot(target, image -> deliver(frameIndex, image));
        if (framesRequested >= totalFrames) {
            finishing = true;
        }
    }

    private void deliver(int index, NativeImage image) {
        if (closed || failed) {
            image.close();
            return;
        }
        Object payload;
        try {
            if (pngMode) {
                payload = image;
            } else {
                int[] abgr = image.getPixelsABGR();
                image.close();
                payload = abgr;
            }
            queued.incrementAndGet();
            reorder.put(index, payload);
            writer.execute(this::drain);
        } catch (RejectedExecutionException e) {
            queued.decrementAndGet();
            Object p = reorder.remove(index);
            if (p instanceof NativeImage img) img.close();
        } catch (Throwable t) {
            failed = true;
            failReason = t.toString();
            try {
                image.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Пишет кадры строго по порядку. */
    private void drain() {
        while (true) {
            Object p = reorder.remove(nextToWrite);
            if (p == null) return;
            int idx = nextToWrite++;
            try {
                if (!failed) {
                    if (p instanceof NativeImage img) {
                        img.writeToFile(pngDir().resolve(String.format("frame_%06d.png", idx)));
                    } else if (p instanceof int[] abgr && ffmpegIn != null) {
                        if (frameBuf == null || frameBuf.capacity() != abgr.length * 4) {
                            frameBuf = ByteBuffer.allocate(abgr.length * 4).order(ByteOrder.LITTLE_ENDIAN);
                        }
                        frameBuf.clear();
                        frameBuf.asIntBuffer().put(abgr); // ABGR little-endian = байты R,G,B,A
                        ffmpegIn.write(frameBuf.array());
                    }
                }
            } catch (Throwable e) {
                failed = true;
                failReason = ffmpeg != null && !ffmpeg.isAlive()
                        ? "ffmpeg завершился с кодом " + ffmpeg.exitValue()
                        : String.valueOf(e.getMessage());
            } finally {
                if (p instanceof NativeImage img) {
                    try {
                        img.close();
                    } catch (Throwable ignored) {
                    }
                }
                queued.decrementAndGet();
                framesDelivered.incrementAndGet();
            }
        }
    }

    /** Прогресс в заголовке окна (интерфейс скрыт, а в видео надписи не нужны). */
    private void updateTitle(Minecraft mc) {
        double sec = (System.nanoTime() - renderStartNanos) / 1e9;
        int done = framesDelivered.get();
        double fps = sec > 0.5 ? done / sec : 0;
        long etaSec = fps > 0 ? (long) ((totalFrames - done) / fps) : -1;
        String enc = settings.ffmpeg != null && settings.ffmpeg.ok() ? settings.ffmpeg.encoder() : "PNG";
        mc.getWindow().setTitle(String.format("CineReplay: рендер %d%%  (%d/%d)  %.0f к/с  осталось %s  [%s]  Esc - отмена",
                totalFrames > 0 ? done * 100 / totalFrames : 0, done, totalFrames, fps,
                etaSec < 0 ? "?" : ru.pechenkanow.cinereplay.util.TimeFmt.format(etaSec * 1000), enc));
    }

    public void cancel() {
        cancelled = true;
        finish();
    }

    private void shutdownQuietly() {
        closed = true;
        writer.shutdownNow();
        try {
            if (ffmpegIn != null) ffmpegIn.close();
        } catch (Throwable ignored) {
        }
        if (ffmpeg != null) ffmpeg.destroy();
    }

    private void finish() {
        if (INSTANCE != this) return;
        INSTANCE = null;
        closed = true;
        Minecraft mc = Minecraft.getInstance();
        mc.options.hideGui = oldHideGui;
        mc.options.pauseOnLostFocus = oldPauseOnLostFocus;
        mc.getWindow().updateVsync(mc.options.enableVsync().get());
        mc.updateTitle();
        ReplayHandler h = ReplayHandler.get();
        if (h != null) {
            h.setPaused(true);
            h.setSpeed(1.0f);
        }
        final VoiceMixer mix = mixer;
        final long durMs = (long) (framesRequested * 1000.0 / settings.fps);
        final boolean wasCancelled = cancelled;
        final boolean wasFailed = failed;
        final String ffPath = settings.ffmpeg != null ? settings.ffmpeg.path() : "ffmpeg";
        Thread t = new Thread(() -> {
            try {
                writer.shutdown();
                writer.awaitTermination(10, TimeUnit.MINUTES);
                try {
                    if (ffmpegIn != null) ffmpegIn.close();
                } catch (IOException ignored) {
                }
                if (ffmpeg != null && !ffmpeg.waitFor(10, TimeUnit.MINUTES)) ffmpeg.destroy();
                Path result = pngMode ? pngDir() : videoFile;
                if (mix != null && !mix.isEmpty() && !wasCancelled && !wasFailed) {
                    Path wav = outDir.resolve(videoFile.getFileName().toString().replace(".mp4", "_voice.wav"));
                    mix.writeWav(wav, durMs);
                    if (!pngMode) {
                        Path muxed = outDir.resolve(videoFile.getFileName().toString().replace(".mp4", "_voice.mp4"));
                        Process p = new ProcessBuilder(ffPath, "-y", "-hide_banner", "-loglevel", "error",
                                "-i", videoFile.toString(), "-i", wav.toString(),
                                "-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-shortest", muxed.toString())
                                .redirectErrorStream(true)
                                .redirectOutput(outDir.resolve("ffmpeg_mux_log.txt").toFile())
                                .start();
                        if (p.waitFor(10, TimeUnit.MINUTES) && p.exitValue() == 0) {
                            Files.deleteIfExists(videoFile);
                            Files.move(muxed, videoFile);
                        }
                    }
                }
                final Path res = result;
                if (!wasCancelled && !wasFailed) {
                    mc.execute(() -> {
                        if (!QUEUE.isEmpty()) {
                            chat(Component.literal("Очередь рендера: следующий отрезок (осталось " + QUEUE.size() + ")"));
                            startQueue();
                        }
                    });
                } else {
                    mc.execute(QUEUE::clear);
                }
                if (!wasFailed) {
                    mc.execute(() -> chat(Component.translatable(wasCancelled ? "cinereplay.render.cancelled" : "cinereplay.render.done",
                            res.getFileName().toString())));
                }
            } catch (Throwable e) {
                CineReplay.LOGGER.error("Ошибка завершения рендера", e);
                mc.execute(() -> chat(Component.translatable("cinereplay.render.failed", String.valueOf(e.getMessage()))));
            }
        }, "CineReplay-RenderFinish");
        t.setDaemon(true);
        t.start();
    }

    private static void chat(Component c) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[CineReplay] ").append(c), false);
        mc.gui.setOverlayMessage(c, false);
        CineReplay.LOGGER.info(c.getString());
    }
}
