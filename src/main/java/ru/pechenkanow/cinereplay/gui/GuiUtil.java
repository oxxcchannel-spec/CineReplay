package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;

/**
 * Мелкие помощники рисования (линии для графиков и карты).
 */
public final class GuiUtil {
    private GuiUtil() {
    }

    /** Линия толщиной 1 (алгоритм Брезенхэма). */
    public static void line(GuiGraphics g, int x0, int y0, int x1, int y1, int color) {
        int dx = Math.abs(x1 - x0), dy = -Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1;
        int err = dx + dy;
        int guard = 0;
        while (guard++ < 4000) {
            g.fill(x0, y0, x0 + 1, y0 + 1, color);
            if (x0 == x1 && y0 == y1) break;
            int e2 = 2 * err;
            if (e2 >= dy) {
                err += dy;
                x0 += sx;
            }
            if (e2 <= dx) {
                err += dx;
                y0 += sy;
            }
        }
    }

    /** Линия толщиной 2. */
    public static void thickLine(GuiGraphics g, int x0, int y0, int x1, int y1, int color) {
        line(g, x0, y0, x1, y1, color);
        if (Math.abs(x1 - x0) > Math.abs(y1 - y0)) line(g, x0, y0 + 1, x1, y1 + 1, color);
        else line(g, x0 + 1, y0, x1 + 1, y1, color);
    }

    public static void box(GuiGraphics g, int cx, int cy, int r, int color) {
        g.fill(cx - r, cy - r, cx + r + 1, cy + r + 1, color);
    }

    /** Рамка-прямоугольник толщиной 1. */
    public static void outline(GuiGraphics g, int x1, int y1, int x2, int y2, int color) {
        g.fill(x1, y1, x2, y1 + 1, color);
        g.fill(x1, y2 - 1, x2, y2, color);
        g.fill(x1, y1, x1 + 1, y2, color);
        g.fill(x2 - 1, y1, x2, y2, color);
    }

    /** Панель в едином стиле: тёмный фон, светлая кромка сверху, тень снизу. */
    public static void panel(GuiGraphics g, int x1, int y1, int x2, int y2) {
        g.fill(x1, y1, x2, y2, 0xE0141820);
        g.fill(x1, y1, x2, y1 + 1, 0x40FFFFFF);
        g.fill(x1, y2 - 1, x2, y2, 0x80000000);
    }

    /** Заголовок секции с акцентной полосой. */
    public static void header(GuiGraphics g, net.minecraft.client.gui.Font font, String text, int x, int y, int w) {
        g.fill(x, y, x + 2, y + 9, 0xFF3A8EE6);
        g.drawString(font, text, x + 5, y + 1, 0xFFE8EEF8, false);
        int tx = x + 9 + font.width(text);
        if (tx < x + w) g.fill(tx, y + 5, x + w, y + 6, 0x30FFFFFF);
    }

    public static void diamond(GuiGraphics g, int cx, int cy, int r, int color) {
        for (int i = -r; i <= r; i++) {
            int w = r - Math.abs(i);
            g.fill(cx - w, cy + i, cx + w + 1, cy + i + 1, color);
        }
    }
}
