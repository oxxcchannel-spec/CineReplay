package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.render.VideoRenderer;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.util.TimeFmt;

/**
 * Настройки рендера видео: отрезок, FPS, скорость, голос.
 */
public class RenderSettingsScreen extends Screen {
    private static final int[] FPS = {24, 30, 60, 120};
    private static final float[] SPEEDS = {0.1f, 0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f, 32f, 64f};
    private final Screen parent;
    private EditBox startBox, endBox, nameBox;
    private int fps;
    private float speed = 1f;
    private boolean voice;
    private boolean hideHud;
    private String error = "";
    private volatile ru.pechenkanow.cinereplay.render.FfmpegProbe.Result probe;
    private volatile boolean probing;

    public RenderSettingsScreen(Screen parent) {
        super(Component.translatable("cinereplay.render.title"));
        this.parent = parent;
        CineConfig c = CineConfig.get();
        this.fps = c.renderFps;
        this.voice = c.renderExportVoice;
        this.hideHud = c.renderHideHud;
    }

    @Override
    protected void init() {
        ReplayHandler h = ReplayHandler.get();
        if (h == null) {
            onClose();
            return;
        }
        if (probe == null && !probing) {
            probing = true;
            Thread t = new Thread(() -> {
                probe = ru.pechenkanow.cinereplay.render.FfmpegProbe.probe();
                probing = false;
            }, "CineReplay-FfmpegProbe");
            t.setDaemon(true);
            t.start();
        }
        long start, end;
        if (h.path().hasRange()) {
            start = h.path().inPoint;
            end = h.path().outPoint;
        } else if (h.path().size() >= 2) {
            start = h.path().startTime();
            end = h.path().endTime();
        } else {
            start = h.time();
            end = Math.min(h.duration(), h.time() + 10_000);
        }
        int cx = width / 2;
        int y = 40;
        startBox = new EditBox(font, cx + 10, y, 90, 20, Component.literal("start"));
        startBox.setValue(String.format(java.util.Locale.ROOT, "%.2f", start / 1000.0));
        addRenderableWidget(startBox);
        endBox = new EditBox(font, cx + 10, y + 24, 90, 20, Component.literal("end"));
        endBox.setValue(String.format(java.util.Locale.ROOT, "%.2f", end / 1000.0));
        addRenderableWidget(endBox);
        // Быстрый выбор отрезка
        addRenderableWidget(rangeBtn("Путь", cx + 104, y, 48, "Отрезок = траектория камеры", h.path().size() >= 2,
                h.path().startTime(), h.path().endTime()));
        addRenderableWidget(rangeBtn("Весь", cx + 154, y, 48, "Весь реплей", true, 0, h.duration()));
        addRenderableWidget(rangeBtn("In–Out", cx + 104, y + 24, 98, "Отрезок, отмеченный клавишами I и O в редакторе",
                h.path().hasRange(), h.path().inPoint, h.path().outPoint));
        nameBox = new EditBox(font, cx + 10, y + 48, 150, 20, Component.literal("name"));
        nameBox.setMaxLength(60);
        String n = h.file().path().getFileName().toString();
        nameBox.setValue(n.substring(0, n.length() - ReplayFormat.EXTENSION.length()));
        addRenderableWidget(nameBox);

        addRenderableWidget(Button.builder(Component.literal("FPS: " + fps), b -> {
            int i = 0;
            for (int k = 0; k < FPS.length; k++) if (FPS[k] == fps) i = k;
            fps = FPS[(i + 1) % FPS.length];
            b.setMessage(Component.literal("FPS: " + fps));
        }).bounds(cx - 155, y + 76, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal(speedText()), b -> {
            int i = 2;
            for (int k = 0; k < SPEEDS.length; k++) if (Math.abs(SPEEDS[k] - speed) < 0.001f) i = k;
            speed = SPEEDS[(i + 1) % SPEEDS.length];
            b.setMessage(Component.literal(speedText()));
        }).bounds(cx + 5, y + 76, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal(voiceText()), b -> {
            voice = !voice;
            b.setMessage(Component.literal(voiceText()));
        }).bounds(cx - 155, y + 100, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal(hudText()), b -> {
            hideHud = !hideHud;
            b.setMessage(Component.literal(hudText()));
        }).bounds(cx + 5, y + 100, 150, 20).build());

        CineConfig c = CineConfig.get();
        Button enc = addRenderableWidget(Button.builder(Component.literal(encText()), b -> {
            c.renderEncoderMode = switch (c.renderEncoderMode) {
                case "auto" -> "gpu";
                case "gpu" -> "cpu";
                default -> "auto";
            };
            CineConfig.save();
            reprobe();
        }).bounds(cx - 155, y + 124, 150, 20).build());
        enc.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                "Авто: видеокарта (NVENC/AMF/QuickSync), если есть - в разы быстрее. Процессор: libx264, медленнее, но сжимает лучше.")));
        Button q = addRenderableWidget(Button.builder(Component.literal(qualityText()), b -> {
            c.renderQuality = switch (c.renderQuality) {
                case "fast" -> "balanced";
                case "balanced" -> "quality";
                default -> "fast";
            };
            CineConfig.save();
            reprobe();
        }).bounds(cx + 5, y + 124, 150, 20).build());
        q.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                "Быстро - максимальная скорость. Баланс - хорошо и быстро. Качество - лучше картинка, медленнее.")));

        addRenderableWidget(Button.builder(Component.literal("§lНачать рендер"), b -> startRender()).bounds(cx - 155, y + 152, 150, 20).build());
        // Очередь: несколько отрезков подряд, без присмотра
        Button addQ = addRenderableWidget(Button.builder(Component.literal("+ В очередь"), b -> addToQueue()).bounds(cx - 155, y + 200, 72, 20).build());
        addQ.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                "Добавить этот отрезок в очередь. Потом выбери другой отрезок и добавь снова - всё отрендерится подряд")));
        Button runQ = addRenderableWidget(Button.builder(Component.literal("▶ Очередь (" + VideoRenderer.QUEUE.size() + ")"), b -> {
            minecraft.setScreen(null);
            VideoRenderer.startQueue();
        }).bounds(cx - 81, y + 200, 76, 20).build());
        runQ.active = !VideoRenderer.QUEUE.isEmpty();
        Button clrQ = addRenderableWidget(Button.builder(Component.literal("Очистить очередь"), b -> {
            VideoRenderer.QUEUE.clear();
            rebuildWidgets();
        }).bounds(cx + 5, y + 200, 150, 20).build());
        clrQ.active = !VideoRenderer.QUEUE.isEmpty();
        addRenderableWidget(Button.builder(Component.literal("Папка с видео"), b -> Util.getPlatform().openPath(ReplayFormat.rendersDir())).bounds(cx + 5, y + 152, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose()).bounds(cx - 155, y + 176, 150, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Проверить ffmpeg снова"), b -> reprobe()).bounds(cx + 5, y + 176, 150, 20).build());
    }

    private void reprobe() {
        ru.pechenkanow.cinereplay.render.FfmpegProbe.invalidate();
        probe = null;
        rebuildWidgets();
    }

    private Button rangeBtn(String text, int x, int y, int w, String tip, boolean active, long a, long b) {
        Button btn = Button.builder(Component.literal(text), bb -> {
            startBox.setValue(String.format(java.util.Locale.ROOT, "%.2f", a / 1000.0));
            endBox.setValue(String.format(java.util.Locale.ROOT, "%.2f", b / 1000.0));
        }).bounds(x, y, w, 20).build();
        btn.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(tip)));
        btn.active = active;
        return btn;
    }

    private static String encText() {
        return "Кодирование: " + switch (CineConfig.get().renderEncoderMode) {
            case "gpu" -> "видеокарта";
            case "cpu" -> "процессор";
            default -> "авто";
        };
    }

    private static String qualityText() {
        return "Качество: " + switch (CineConfig.get().renderQuality) {
            case "fast" -> "быстро";
            case "quality" -> "высокое";
            default -> "баланс";
        };
    }

    private String speedText() {
        return "Скорость: " + speed + "x" + (Math.abs(speed - 1) > 0.01 ? " (без голоса)" : "");
    }

    private String voiceText() {
        return "Голос SVC в видео: " + (voice ? "да" : "нет");
    }

    private String hudText() {
        return "Скрыть интерфейс: " + (hideHud ? "да" : "нет");
    }

    /** Собрать настройки из полей (null - ошибка, текст в error). */
    private VideoRenderer.Settings buildSettings() {
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return null;
        long s, e;
        try {
            s = (long) (Double.parseDouble(startBox.getValue().replace(',', '.')) * 1000);
            e = (long) (Double.parseDouble(endBox.getValue().replace(',', '.')) * 1000);
        } catch (NumberFormatException ex) {
            error = "Неверное время";
            return null;
        }
        if (e <= s) {
            error = "Конец должен быть позже начала";
            return null;
        }
        if (probing) {
            error = "Подожди, идёт проверка ffmpeg…";
            return null;
        }
        if ((probe == null || !probe.ok()) && !CineConfig.get().renderPngSequenceIfNoFfmpeg) {
            error = "ffmpeg не работает: " + (probe == null ? "?" : probe.error());
            return null;
        }
        CineConfig c = CineConfig.get();
        c.renderFps = fps;
        c.renderExportVoice = voice;
        c.renderHideHud = hideHud;
        CineConfig.save();
        VideoRenderer.Settings st = new VideoRenderer.Settings();
        st.startMs = Math.max(0, s);
        st.endMs = Math.min(h.duration(), e);
        st.fps = fps;
        st.speed = speed;
        st.exportVoice = voice;
        st.hideHud = hideHud;
        st.name = nameBox.getValue();
        st.ffmpeg = probe;
        return st;
    }

    private void startRender() {
        VideoRenderer.Settings st = buildSettings();
        if (st == null) return;
        minecraft.setScreen(null);
        VideoRenderer.start(st);
    }

    private void addToQueue() {
        VideoRenderer.Settings st = buildSettings();
        if (st == null) return;
        st.name = st.name + "_" + (VideoRenderer.QUEUE.size() + 1);
        VideoRenderer.QUEUE.add(st);
        error = "";
        rebuildWidgets();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        int cx = width / 2;
        g.drawCenteredString(font, title, cx, 15, 0xFFFFFFFF);
        g.drawString(font, "Начало (сек):", cx - 150, 46, 0xFFDDDDDD, false);
        g.drawString(font, "Конец (сек):", cx - 150, 70, 0xFFDDDDDD, false);
        g.drawString(font, "Имя файла:", cx - 150, 94, 0xFFDDDDDD, false);
        ReplayHandler h = ReplayHandler.get();
        if (h != null) {
            String info = "Длина реплея: " + TimeFmt.format(h.duration())
                    + (h.path().size() >= 2 ? "   •   по траектории (" + h.path().size() + " кадров)" : "   •   траектории нет - камера стоит на месте");
            g.drawCenteredString(font, info, cx, 28, 0xFFAAAAAA);
        }
        String ff;
        int ffColor;
        if (probing || probe == null) {
            ff = "Проверяю ffmpeg…";
            ffColor = 0xFFAAAAAA;
        } else if (probe.ok()) {
            ff = "ffmpeg работает, кодировщик: " + probe.encoder() + (probe.hardware() ? " (видеокарта - быстро)" : " (процессор)");
            ffColor = 0xFF55FF55;
        } else {
            ff = "ffmpeg: " + probe.error() + " — будут PNG-кадры";
            ffColor = 0xFFFF7755;
        }
        g.drawCenteredString(font, ff, cx, Math.min(height - 24, 266), ffColor);
        if (!error.isEmpty()) g.drawCenteredString(font, error, cx, Math.min(height - 12, 278), 0xFFFF5555);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
