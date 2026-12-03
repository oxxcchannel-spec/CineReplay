package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.pechenkanow.cinereplay.CineConfig;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Настройки мода (без зависимостей вроде Cloth Config).
 */
public class CineConfigScreen extends Screen {
    private final Screen parent;
    private EditBox ffmpegBox, templateBox;
    private int page;
    private static final String[] PAGES = {"Запись", "Просмотр", "Камера", "Рендер"};

    public CineConfigScreen(Screen parent) {
        super(Component.translatable("cinereplay.config.title"));
        this.parent = parent;
    }

    private interface Row {
        Button create(int x, int y, int w);
    }

    private Row toggle(String label, String tip, Supplier<Boolean> get, Consumer<Boolean> set) {
        return (x, y, w) -> {
            Button b = Button.builder(Component.literal(label + ": " + (get.get() ? "§aВКЛ" : "§cВЫКЛ")), btn -> {
                set.accept(!get.get());
                btn.setMessage(Component.literal(label + ": " + (get.get() ? "§aВКЛ" : "§cВЫКЛ")));
            }).bounds(x, y, w, 20).build();
            if (tip != null) b.setTooltip(Tooltip.create(Component.literal(tip)));
            return b;
        };
    }

    private Row number(String label, String fmt, float step, float min, float max, Supplier<Float> get, Consumer<Float> set) {
        return (x, y, w) -> {
            Button b = Button.builder(Component.literal(label + ": " + String.format(fmt, get.get())), btn -> {
                float v = get.get() + step;
                if (v > max + 1e-4) v = min;
                set.accept(v);
                btn.setMessage(Component.literal(label + ": " + String.format(fmt, get.get())));
            }).bounds(x, y, w, 20).build();
            b.setTooltip(Tooltip.create(Component.literal("Нажимай, чтобы менять (по кругу)")));
            return b;
        };
    }

    @Override
    protected void init() {
        CineConfig c = CineConfig.get();
        int tabW = 80;
        int tx = width / 2 - (tabW * PAGES.length + 4 * (PAGES.length - 1)) / 2;
        for (int i = 0; i < PAGES.length; i++) {
            final int p = i;
            Button tab = Button.builder(Component.literal((i == page ? "§e" : "") + PAGES[i]), b -> {
                page = p;
                rebuildWidgets();
            }).bounds(tx + i * (tabW + 4), 28, tabW, 20).build();
            addRenderableWidget(tab);
        }

        Row[] rows;
        switch (page) {
            case 0 -> rows = new Row[]{
                    toggle("Автозапись на серверах", "Запись начнётся сама при входе на сервер", () -> c.autoRecordMultiplayer, v -> c.autoRecordMultiplayer = v),
                    toggle("Автозапись в одиночной игре", null, () -> c.autoRecordSingleplayer, v -> c.autoRecordSingleplayer = v),
                    toggle("Записывать голос SVC", "Голоса других игроков из Simple Voice Chat", () -> c.recordVoice, v -> c.recordVoice = v),
                    toggle("Записывать свой микрофон", null, () -> c.recordOwnVoice, v -> c.recordOwnVoice = v),
                    toggle("Свои звуки (шаги, блоки)", "Звуки, которые сервер тебе не присылает, но ты их слышишь", () -> c.recordLocalSounds, v -> c.recordLocalSounds = v),
                    toggle("Индикатор записи", null, () -> c.showRecordingIndicator, v -> c.showRecordingIndicator = v),
                    number("Угол индикатора", "%.0f", 1, 0, 3, () -> (float) c.indicatorCorner, v -> c.indicatorCorner = Math.round(v)),
                    toggle("Сообщения в чат", null, () -> c.notifyInChat, v -> c.notifyInChat = v),
                    number("Сжатие файла", "%.0f", 1f, 1f, 9f, () -> (float) c.recordingCompression, v -> c.recordingCompression = Math.round(v)),
            };
            case 1 -> rows = new Row[]{
                    toggle("Чат в реплее", null, () -> c.replayShowChat, v -> c.replayShowChat = v),
                    toggle("Ресурспаки сервера", "Применять серверные ресурспаки при просмотре. ВНИМАНИЕ: вход и выход из реплея станут долгими (перезагрузка ресурсов)", () -> c.replayServerResourcePacks, v -> c.replayServerResourcePacks = v),
                    toggle("Без эффектов при перемотке", "Быстрее перемотка: пропуск частиц и звуков", () -> c.skipEffectsWhileSeeking, v -> c.skipEffectsWhileSeeking = v),
                    number("Громкость голоса", "%.1f", 0.1f, 0f, 2f, () -> c.voiceVolume, v -> c.voiceVolume = v),
                    number("Скорость по умолчанию", "%.2fx", 0.25f, 0.25f, 4f, () -> c.defaultReplaySpeed, v -> c.defaultReplaySpeed = v),
                    number("Снимок мира каждые", "%.0f сек", 10f, 10f, 120f, () -> (float) c.snapshotIntervalSec, v -> c.snapshotIntervalSec = Math.round(v)),
                    number("Память под снимки", "%.0f МБ", 128f, 128f, 1536f, () -> (float) c.snapshotMemoryMb, v -> c.snapshotMemoryMb = Math.round(v)),
                    toggle("Траектория камеры в мире", null, () -> c.showPathInWorld, v -> c.showPathInWorld = v),
            };
            case 2 -> rows = new Row[]{
                    number("Скорость камеры", "%.0f бл/с", 2f, 2f, 60f, () -> c.cameraSpeed, v -> c.cameraSpeed = v),
                    number("Ускорение (бег)", "%.0fx", 1f, 1f, 10f, () -> c.cameraSpeedMultiplierFast, v -> c.cameraSpeedMultiplierFast = v),
                    toggle("Инерция камеры", "Плавный разгон и торможение", () -> c.cameraSmoothing, v -> c.cameraSmoothing = v),
                    number("Плавность", "%.2f", 0.05f, 0.5f, 0.95f, () -> c.cameraSmoothness, v -> c.cameraSmoothness = v),
                    number("Скорость крена", "%.0f°/с", 15f, 15f, 180f, () -> c.rollStep, v -> c.rollStep = v),
                    number("Скорость зума", "%.0f°/с", 10f, 10f, 120f, () -> c.fovStep, v -> c.fovStep = v),
            };
            default -> rows = new Row[]{
                    number("FPS видео", "%.0f", 30f, 30f, 120f, () -> (float) c.renderFps, v -> c.renderFps = Math.round(v)),
                    number("Качество (CRF, меньше=лучше)", "%.0f", 2f, 12f, 30f, () -> (float) c.renderCrf, v -> c.renderCrf = Math.round(v)),
                    toggle("Скрывать интерфейс", null, () -> c.renderHideHud, v -> c.renderHideHud = v),
                    toggle("Голос SVC в видео", null, () -> c.renderExportVoice, v -> c.renderExportVoice = v),
                    toggle("PNG, если нет ffmpeg", null, () -> c.renderPngSequenceIfNoFfmpeg, v -> c.renderPngSequenceIfNoFfmpeg = v),
            };
        }
        int y = 56;
        int w = 300;
        for (Row r : rows) {
            addRenderableWidget(r.create(width / 2 - w / 2, y, w));
            y += 23;
        }
        if (page == 0) {
            templateBox = new EditBox(font, width / 2 - w / 2 + 120, y + 4, w - 120, 18, Component.literal("template"));
            templateBox.setMaxLength(120);
            templateBox.setValue(c.fileNameTemplate);
            templateBox.setResponder(s -> c.fileNameTemplate = s);
            addRenderableWidget(templateBox);
        }
        if (page == 3) {
            ffmpegBox = new EditBox(font, width / 2 - w / 2 + 120, y + 4, w - 120, 18, Component.literal("ffmpeg"));
            ffmpegBox.setMaxLength(400);
            ffmpegBox.setValue(c.ffmpegPath);
            ffmpegBox.setResponder(s -> c.ffmpegPath = s);
            addRenderableWidget(ffmpegBox);
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(width / 2 - 100, height - 28, 200, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFFFF);
        if (page == 0 && templateBox != null) {
            g.drawString(font, "Имя файла:", templateBox.getX() - 116, templateBox.getY() + 5, 0xFFDDDDDD, false);
            g.drawString(font, "%server% %ip% %player% %world% %date% %time% %hm%", templateBox.getX(), templateBox.getY() + 22, 0xFF888888, false);
        }
        if (page == 3 && ffmpegBox != null) {
            g.drawString(font, "Путь к ffmpeg:", ffmpegBox.getX() - 116, ffmpegBox.getY() + 5, 0xFFDDDDDD, false);
            g.drawString(font, "например C:\\ffmpeg\\bin\\ffmpeg.exe", ffmpegBox.getX(), ffmpegBox.getY() + 22, 0xFF888888, false);
        }
    }

    @Override
    public void removed() {
        CineConfig.save();
    }

    @Override
    public void onClose() {
        CineConfig.save();
        minecraft.setScreen(parent);
    }
}
