package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineKeys;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.render.VideoRenderer;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.util.TimeFmt;

/**
 * Оверлей: индикатор записи и таймлайн реплея.
 */
public final class ReplayHud {
    public static boolean visible = true;

    private ReplayHud() {
    }

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (VideoRenderer.isRendering()) {
            renderRenderProgress(g, mc);
            return;
        }
        ReplayHandler h = ReplayHandler.get();
        if (h != null) {
            drawGuides(g, h.path().env);
            if (visible && !(mc.screen instanceof ReplayEditorScreen)) renderTimeline(g, mc, h, false);
            return;
        }
        Recorder rec = Recorder.get();
        if (rec.isRecording() && CineConfig.get().showRecordingIndicator) {
            renderRecordingIndicator(g, mc, rec);
        }
    }

    /** Направляющие кадрирования: сетка третей, центр, безопасная зона, каше (в видео не попадают). */
    public static void drawGuides(GuiGraphics g, ru.pechenkanow.cinereplay.replay.ReplayEnvironment env) {
        int w = g.guiWidth(), h = g.guiHeight();
        int top = 0, bottom = h, left = 0, right = w;
        if (env.letterbox > 0) {
            double ratio = switch (env.letterbox) {
                case 1 -> 2.39;
                case 2 -> 1.85;
                case 3 -> 4.0 / 3.0;
                case 4 -> 1.0;
                default -> 9.0 / 16.0;
            };
            double screen = w / (double) h;
            if (ratio > screen) {
                int bh = (int) Math.round((h - w / ratio) / 2);
                top = bh;
                bottom = h - bh;
                g.fill(0, 0, w, top, 0xE0000000);
                g.fill(0, bottom, w, h, 0xE0000000);
            } else {
                int bw = (int) Math.round((w - h * ratio) / 2);
                left = bw;
                right = w - bw;
                g.fill(0, 0, left, h, 0xE0000000);
                g.fill(right, 0, w, h, 0xE0000000);
            }
        }
        int fw = right - left, fh = bottom - top;
        int c = 0x70FFFFFF;
        if (env.guideThirds) {
            for (int i = 1; i <= 2; i++) {
                int x = left + fw * i / 3, y = top + fh * i / 3;
                g.fill(x, top, x + 1, bottom, c);
                g.fill(left, y, right, y + 1, c);
            }
        }
        if (env.guideCenter) {
            int cx = left + fw / 2, cy = top + fh / 2;
            g.fill(cx - 6, cy, cx + 7, cy + 1, 0xC0FFFFFF);
            g.fill(cx, cy - 6, cx + 1, cy + 7, 0xC0FFFFFF);
        }
        if (env.guideSafeArea) {
            int mx = fw / 20, my = fh / 20; // 90% "action safe"
            GuiUtil.outline(g, left + mx, top + my, right - mx, bottom - my, 0x80FFD040);
        }
    }

    private static void renderRecordingIndicator(GuiGraphics g, Minecraft mc, Recorder rec) {
        Font font = mc.font;
        String text = (rec.isPaused() ? "❚❚ " : "● ") + "REC " + TimeFmt.format(rec.time());
        int w = font.width(text) + 8;
        int h = 13;
        int corner = CineConfig.get().indicatorCorner;
        int sw = g.guiWidth(), sh = g.guiHeight();
        int x = (corner == 1 || corner == 3) ? sw - w - 4 : 4;
        int y = (corner >= 2) ? sh - h - 4 : 4;
        g.fill(x, y, x + w, y + h, 0x90000000);
        boolean blink = (System.currentTimeMillis() / 500) % 2 == 0;
        int color = rec.isPaused() ? 0xFFFFC040 : (blink ? 0xFFFF3030 : 0xFFB02020);
        g.drawString(font, text, x + 4, y + 3, color, false);
    }

    private static void renderRenderProgress(GuiGraphics g, Minecraft mc) {
        // Во время рендера HUD обычно скрыт, но если нет - показываем прогресс в углу
        VideoRenderer r = VideoRenderer.get();
        if (r == null || mc.options.hideGui) return;
        String s = "Рендер: " + r.framesDone() + " / " + r.totalFrames();
        g.drawString(mc.font, s, 4, 4, 0xFFFFFFFF, true);
    }

    /**
     * Рисует таймлайн. Используется и в HUD, и в редакторе.
     *
     * @return прямоугольник полосы {x1, y1, x2, y2}
     */
    public static int[] renderTimeline(GuiGraphics g, Minecraft mc, ReplayHandler h, boolean editor) {
        Font font = mc.font;
        int sw = g.guiWidth(), sh = g.guiHeight();
        int margin = 10;
        int barY = sh - (editor ? 46 : 22);
        int barH = editor ? 12 : 6;
        int x1 = margin, x2 = sw - margin;
        long dur = Math.max(1, h.duration());

        // Фон
        g.fill(x1 - 4, barY - 16, x2 + 4, barY + barH + 6, 0x80000000);
        g.fill(x1, barY, x2, barY + barH, 0xFF303030);
        // Пройдено
        int px = x1 + (int) ((x2 - x1) * (h.time() / (double) dur));
        g.fill(x1, barY, px, barY + barH, 0xFF3A8EE6);

        // Маркеры
        for (ReplayMeta.Marker m : h.meta().markers) {
            int mx = x1 + (int) ((x2 - x1) * (m.timeMs / (double) dur));
            g.fill(mx, barY - 3, mx + 1, barY + barH + 3, 0xFFFFD040);
        }
        // Ключевые кадры
        int prevKx = Integer.MIN_VALUE;
        for (CameraKeyframe k : h.path().keyframes()) {
            int kx = x1 + (int) ((x2 - x1) * (k.timeMs / (double) dur));
            g.fill(kx - 1, barY - 2, kx + 2, barY + barH + 2, 0xFFFF55FF);
            if (prevKx != Integer.MIN_VALUE) g.fill(prevKx, barY + barH / 2, kx, barY + barH / 2 + 1, 0xA0FF55FF);
            prevKx = kx;
        }
        // Курсор
        g.fill(px - 1, barY - 3, px + 1, barY + barH + 3, 0xFFFFFFFF);

        // Текст
        String state = h.isPaused() ? "❚❚" : "▶";
        String speed = ru.pechenkanow.cinereplay.util.TimeFmt.speed(h.speed());
        String mode;
        if (h.isPathPlayback()) mode = "камера: траектория";
        else if (mc.getCameraEntity() != mc.player) mode = "камера: глаза сущности";
        else mode = "камера: свободная";
        String left = state + " " + TimeFmt.formatPrecise(h.time()) + " / " + TimeFmt.format(h.duration()) + "   " + speed + "   " + mode;
        g.drawString(font, left, x1, barY - 12, 0xFFFFFFFF, true);
        String right = ru.pechenkanow.cinereplay.replay.ReplayLibrary.displayServer(h.file().path(), h.meta()) + (h.voice().hasVoice() ? "  [голос]" : "");
        g.drawString(font, right, x2 - font.width(right), barY - 12, 0xFFAAAAAA, true);

        if (!editor && visible) {
            String hint = Component.translatable("cinereplay.hud.hint",
                    CineKeys.PLAY_PAUSE.getTranslatedKeyMessage(), CineKeys.OPEN_EDITOR.getTranslatedKeyMessage(),
                    CineKeys.ADD_KEYFRAME.getTranslatedKeyMessage(), CineKeys.PLAY_PATH.getTranslatedKeyMessage(),
                    CineKeys.TOGGLE_HUD.getTranslatedKeyMessage()).getString();
            int hy = barY - 26;
            g.drawString(font, hint, x1, hy, 0xC0D0D0D0, true);
        }
        return new int[]{x1, barY, x2, barY + barH};
    }
}
