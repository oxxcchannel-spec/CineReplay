package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.camera.CameraPath;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.util.TimeFmt;

import java.util.List;

/**
 * Редактор кривой перехода между двумя кадрами + график скорости камеры по всей траектории.
 * Видно, где камера разгоняется, где тормозит, и можно нарисовать свою кривую мышкой.
 */
public class CurveEditorScreen extends Screen {
    private final Screen parent;
    private CameraKeyframe kf;
    private int dragHandle = -1; // 0 - первая точка, 1 - вторая
    private static final float[][] PRESETS = {
            {0.25f, 0.1f, 0.25f, 1f},   // ease
            {0.42f, 0f, 1f, 1f},        // ease-in
            {0f, 0f, 0.58f, 1f},        // ease-out
            {0.42f, 0f, 0.58f, 1f},     // ease-in-out
            {0.34f, 1.56f, 0.64f, 1f},  // пружина (с перелётом)
            {0.7f, 0f, 0.3f, 1f},       // резкий центр
    };
    private static final String[] PRESET_NAMES = {"Мягко", "Разгон", "Торможение", "Разгон+торм.", "Пружина", "Рывок"};

    public CurveEditorScreen(Screen parent, CameraKeyframe kf) {
        super(Component.literal("Кривая движения камеры"));
        this.parent = parent;
        this.kf = kf;
    }

    private ReplayHandler h() {
        return ReplayHandler.get();
    }

    // Область графика кривой
    private int gx() {
        return 20;
    }

    private int gy() {
        return 40;
    }

    private int gs() {
        return Math.min(150, Math.max(90, height - 190));
    }

    // Область графика скорости
    private int sx() {
        return 20;
    }

    private int sy() {
        return gy() + gs() + 34;
    }

    private int sw() {
        return width - 40;
    }

    private int sh() {
        return Math.max(40, height - sy() - 34);
    }

    @Override
    protected void init() {
        ReplayHandler h = h();
        if (h == null || kf == null) {
            onClose();
            return;
        }
        h.path().pushUndo();
        int bx = gx() + gs() + 20;
        int y = gy();
        int bw = 120;
        // Типы переходов
        for (CameraKeyframe.Ease e : CameraKeyframe.Ease.values()) {
            final CameraKeyframe.Ease ee = e;
            addRenderableWidget(Button.builder(Component.literal((kf.ease == e ? "● " : "") + e.title), b -> {
                kf.ease = ee;
                save();
                rebuildWidgets();
            }).bounds(bx, y, bw, 16).build());
            y += 17;
        }
        // Заготовки своей кривой
        int px = bx + bw + 8;
        int py = gy();
        for (int i = 0; i < PRESETS.length; i++) {
            final float[] pr = PRESETS[i];
            addRenderableWidget(Button.builder(Component.literal(PRESET_NAMES[i]), b -> {
                kf.ease = CameraKeyframe.Ease.CUSTOM;
                kf.bx1 = pr[0];
                kf.by1 = pr[1];
                kf.bx2 = pr[2];
                kf.by2 = pr[3];
                save();
                rebuildWidgets();
            }).bounds(px, py, 100, 16).build());
            py += 17;
        }
        // Переключение кадров
        addRenderableWidget(Button.builder(Component.literal("◀ Пред. отрезок"), b -> switchKf(-1)).bounds(px, py + 8, 100, 16).build());
        addRenderableWidget(Button.builder(Component.literal("След. отрезок ▶"), b -> switchKf(1)).bounds(px, py + 25, 100, 16).build());
        addRenderableWidget(Button.builder(Component.literal("Готово"), b -> onClose()).bounds(width / 2 - 50, height - 24, 100, 18).build());
    }

    private void switchKf(int dir) {
        List<CameraKeyframe> kfs = h().path().keyframes();
        int i = kfs.indexOf(kf) + dir;
        if (i >= 0 && i < kfs.size() - 1) {
            kf = kfs.get(i);
            h().setSelectedKeyframe(kf);
            rebuildWidgets();
        }
    }

    private void save() {
        ReplayHandler h = h();
        if (h != null) h.path().save(h.file().path());
    }

    // Координаты на графике кривой: x 0..1 -> слева направо, y 0..1 -> снизу вверх (с запасом на перелёт)
    private int px(double x) {
        return gx() + (int) Math.round(x * gs());
    }

    private int py(double y) {
        double norm = (y + 0.25) / 1.5; // диапазон -0.25..1.25
        return gy() + gs() - (int) Math.round(norm * gs());
    }

    private double unPy(double sy) {
        double norm = (gy() + gs() - sy) / gs();
        return norm * 1.5 - 0.25;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        ReplayHandler h = h();
        if (h == null) return;
        CameraPath path = h.path();
        List<CameraKeyframe> kfs = path.keyframes();
        int idx = kfs.indexOf(kf);
        CameraKeyframe next = path.next(kf);
        g.drawCenteredString(font, title, width / 2, 8, 0xFFFFFFFF);
        String seg = "Отрезок " + (idx + 1) + " → " + (idx + 2) + (next != null
                ? "   " + TimeFmt.formatPrecise(kf.timeMs) + " — " + TimeFmt.formatPrecise(next.timeMs)
                + "   (" + String.format("%.2f", (next.timeMs - kf.timeMs) / 1000.0) + " сек)" : "   (последний кадр)");
        g.drawString(font, seg, gx(), 24, 0xFFDDDDDD, false);

        // --- График кривой
        int x0 = gx(), y0 = gy(), s = gs();
        g.fill(x0, y0, x0 + s, y0 + s, 0xFF15151C);
        for (int i = 0; i <= 4; i++) {
            int lx = x0 + s * i / 4;
            g.vLine(lx, y0, y0 + s, 0xFF2A2A36);
            int ly = py(i / 4.0);
            g.hLine(x0, x0 + s, ly, 0xFF2A2A36);
        }
        g.hLine(x0, x0 + s, py(0), 0xFF50506A);
        g.hLine(x0, x0 + s, py(1), 0xFF50506A);
        GuiUtil.line(g, px(0), py(0), px(1), py(1), 0xFF404058); // линейная для сравнения
        int prevX = px(0), prevY = py(kf.easeProgress(0));
        for (int i = 1; i <= 100; i++) {
            double u = i / 100.0;
            int cx = px(u), cy = py(kf.easeProgress(u));
            GuiUtil.thickLine(g, prevX, prevY, cx, cy, (kf.ease == null ? CameraKeyframe.Ease.SMOOTH : kf.ease).color());
            prevX = cx;
            prevY = cy;
        }
        g.drawString(font, "время →", x0 + s - font.width("время →"), y0 + s + 3, 0xFF8888AA, false);
        g.drawString(font, "путь ↑", x0, y0 - 10, 0xFF8888AA, false);
        if (kf.ease == CameraKeyframe.Ease.CUSTOM) {
            int h1x = px(kf.bx1), h1y = py(kf.by1), h2x = px(kf.bx2), h2y = py(kf.by2);
            GuiUtil.line(g, px(0), py(0), h1x, h1y, 0xFFAAAAAA);
            GuiUtil.line(g, px(1), py(1), h2x, h2y, 0xFFAAAAAA);
            GuiUtil.box(g, h1x, h1y, 3, dragHandle == 0 ? 0xFFFFFF55 : 0xFFFFFFFF);
            GuiUtil.box(g, h2x, h2y, 3, dragHandle == 1 ? 0xFFFFFF55 : 0xFFFFFFFF);
            g.drawString(font, String.format("cubic-bezier(%.2f, %.2f, %.2f, %.2f)", kf.bx1, kf.by1, kf.bx2, kf.by2),
                    x0, y0 + s + 14, 0xFF66FF66, false);
        } else {
            g.drawString(font, "Выбери «Своя кривая» или заготовку, чтобы тянуть точки", x0, y0 + s + 14, 0xFF8888AA, false);
        }

        // --- График скорости камеры по всей траектории
        int sx = sx(), sy = sy(), sw = sw(), sh = sh();
        g.fill(sx, sy, sx + sw, sy + sh, 0xFF15151C);
        if (kfs.size() >= 2) {
            long start = path.startTime(), end = path.endTime();
            int n = Math.max(20, sw / 2);
            double[] speeds = new double[n + 1];
            double max = 0.5;
            for (int i = 0; i <= n; i++) {
                double t = start + (end - start) * (double) i / n;
                speeds[i] = path.cameraSpeedAt(t);
                max = Math.max(max, speeds[i]);
            }
            // Выделяем текущий отрезок
            if (next != null) {
                int ax = sx + (int) ((kf.timeMs - start) / (double) (end - start) * sw);
                int bx = sx + (int) ((next.timeMs - start) / (double) (end - start) * sw);
                g.fill(ax, sy, bx, sy + sh, 0x30FFFF55);
            }
            int lastX = sx, lastY = sy + sh;
            for (int i = 0; i <= n; i++) {
                int x = sx + (int) ((double) i / n * sw);
                int y = sy + sh - (int) (speeds[i] / max * (sh - 4));
                if (i > 0) GuiUtil.thickLine(g, lastX, lastY, x, y, 0xFF55CCFF);
                lastX = x;
                lastY = y;
            }
            for (CameraKeyframe k : kfs) {
                int x = sx + (int) ((k.timeMs - start) / (double) (end - start) * sw);
                g.vLine(x, sy, sy + sh, 0x80FF55FF);
            }
            // Текущий момент реплея
            long now = h.time();
            if (now >= start && now <= end) {
                int x = sx + (int) ((now - start) / (double) (end - start) * sw);
                g.vLine(x, sy, sy + sh, 0xFFFF4040);
            }
            g.drawString(font, String.format("Скорость камеры по траектории (макс. %.1f бл/с)", max), sx, sy - 11, 0xFF55CCFF, false);
        } else {
            g.drawString(font, "Нужно хотя бы 2 кадра", sx + 6, sy + 6, 0xFF8888AA, false);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        if (kf.ease != CameraKeyframe.Ease.CUSTOM) return false;
        double mx = event.x(), my = event.y();
        if (Math.abs(mx - px(kf.bx1)) <= 5 && Math.abs(my - py(kf.by1)) <= 5) dragHandle = 0;
        else if (Math.abs(mx - px(kf.bx2)) <= 5 && Math.abs(my - py(kf.by2)) <= 5) dragHandle = 1;
        return dragHandle >= 0;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragHandle < 0) return super.mouseDragged(event, dx, dy);
        float x = (float) Math.max(0, Math.min(1, (event.x() - gx()) / gs()));
        float y = (float) Math.max(-0.25, Math.min(1.25, unPy(event.y())));
        if (dragHandle == 0) {
            kf.bx1 = x;
            kf.by1 = y;
        } else {
            kf.bx2 = x;
            kf.by2 = y;
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragHandle >= 0) {
            dragHandle = -1;
            save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        save();
        minecraft.setScreen(parent);
    }
}
