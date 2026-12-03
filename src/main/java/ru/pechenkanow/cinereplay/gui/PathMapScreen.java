package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.camera.CameraPath;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.util.List;

/**
 * Карта траектории: вид сверху (X/Z) или сбоку (X/Y).
 * Кадры можно таскать мышкой, колесо над кадром - высота, колесо по пустому месту - масштаб, ПКМ - сдвиг.
 */
public class PathMapScreen extends Screen {
    private final Screen parent;
    private boolean side;
    private double cx, cy; // центр вида в мировых координатах (x и z/y)
    private double scale = 4; // пикселей на блок
    private CameraKeyframe drag;
    private boolean panning;
    private double lastMx, lastMy;
    private boolean undoPushed;

    public PathMapScreen(Screen parent) {
        super(Component.literal("Карта траектории"));
        this.parent = parent;
    }

    private ReplayHandler h() {
        return ReplayHandler.get();
    }

    @Override
    protected void init() {
        if (h() == null) {
            onClose();
            return;
        }
        if (cx == 0 && cy == 0) center();
        addRenderableWidget(Button.builder(Component.literal(side ? "Вид: сбоку (X/Y)" : "Вид: сверху (X/Z)"), b -> {
            side = !side;
            center();
            rebuildWidgets();
        }).bounds(6, 6, 110, 16).build());
        addRenderableWidget(Button.builder(Component.literal("По центру"), b -> center()).bounds(120, 6, 70, 16).build());
        addRenderableWidget(Button.builder(Component.literal("Отменить"), b -> {
            h().path().undo();
            h().path().save(h().file().path());
        }).bounds(194, 6, 60, 16).build());
        addRenderableWidget(Button.builder(Component.literal("Готово"), b -> onClose()).bounds(width - 66, 6, 60, 16).build());
    }

    private void center() {
        ReplayHandler h = h();
        List<CameraKeyframe> kfs = h.path().keyframes();
        double minA = Double.MAX_VALUE, maxA = -Double.MAX_VALUE, minB = Double.MAX_VALUE, maxB = -Double.MAX_VALUE;
        float partial = 1f;
        for (CameraKeyframe k : kfs) {
            Vec3 p = CameraPath.worldPos(k, partial);
            double a = p.x, b = side ? p.y : p.z;
            minA = Math.min(minA, a);
            maxA = Math.max(maxA, a);
            minB = Math.min(minB, b);
            maxB = Math.max(maxB, b);
        }
        if (minecraft.player != null) {
            Vec3 p = minecraft.player.position();
            double a = p.x, b = side ? p.y : p.z;
            minA = Math.min(minA, a);
            maxA = Math.max(maxA, a);
            minB = Math.min(minB, b);
            maxB = Math.max(maxB, b);
        }
        if (minA == Double.MAX_VALUE) return;
        cx = (minA + maxA) / 2;
        cy = (minB + maxB) / 2;
        double span = Math.max(maxA - minA, maxB - minB) + 10;
        scale = Mth.clamp(Math.min(width, height - 40) / span, 0.2, 60);
    }

    private int sxOf(double a) {
        return width / 2 + (int) Math.round((a - cx) * scale);
    }

    private int syOf(double b) {
        // сверху: Z вниз; сбоку: Y вверх
        return (height + 20) / 2 + (int) Math.round((side ? -(b - cy) : (b - cy)) * scale);
    }

    private double aOf(double sx) {
        return cx + (sx - width / 2.0) / scale;
    }

    private double bOf(double sy) {
        double d = (sy - (height + 20) / 2.0) / scale;
        return side ? cy - d : cy + d;
    }

    private int sxPos(Vec3 p) {
        return sxOf(p.x);
    }

    private int syPos(Vec3 p) {
        return syOf(side ? p.y : p.z);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        g.fill(0, 0, width, height, 0xF0101016);
        ReplayHandler h = h();
        if (h == null) return;
        // Сетка
        double[] steps = {1, 2, 5, 10, 20, 50, 100, 200, 500, 1000};
        double step = 1000;
        for (double s : steps) {
            if (s * scale >= 24) {
                step = s;
                break;
            }
        }
        double a0 = Math.floor(aOf(0) / step) * step;
        for (double a = a0; sxOf(a) < width; a += step) {
            int x = sxOf(a);
            g.vLine(x, 26, height, Math.abs(a) < 1e-6 ? 0xFF404060 : 0xFF22222E);
            g.drawString(font, String.valueOf((int) a), x + 2, height - 10, 0xFF555570, false);
        }
        double bTop = bOf(26), bBot = bOf(height);
        double bMin = Math.min(bTop, bBot), bMax = Math.max(bTop, bBot);
        for (double b = Math.floor(bMin / step) * step; b <= bMax; b += step) {
            int y = syOf(b);
            g.hLine(0, width, y, Math.abs(b) < 1e-6 ? 0xFF404060 : 0xFF22222E);
            g.drawString(font, String.valueOf((int) b), 2, y + 2, 0xFF555570, false);
        }

        CameraPath path = h.path();
        List<CameraKeyframe> kfs = path.keyframes();
        // Путь
        if (kfs.size() >= 2) {
            long start = path.startTime(), end = path.endTime();
            int n = 300;
            double[] prev = path.sample(start);
            for (int i = 1; i <= n; i++) {
                double t = start + (end - start) * (double) i / n;
                double[] cur = path.sample(t);
                CameraKeyframe seg = kfs.get(0);
                for (CameraKeyframe k : kfs) if (k.timeMs <= t) seg = k;
                int col = (seg.ease == null ? CameraKeyframe.Ease.SMOOTH : seg.ease).color();
                GuiUtil.thickLine(g, sxOf(prev[0]), syOf(side ? prev[1] : prev[2]), sxOf(cur[0]), syOf(side ? cur[1] : cur[2]), col);
                prev = cur;
            }
        }
        // Игроки
        if (minecraft.level != null) {
            Entity rec = h.recordedPlayer();
            for (Player p : minecraft.level.players()) {
                if (p == minecraft.player) continue;
                int x = sxPos(p.position()), y = syPos(p.position());
                boolean isRec = p == rec;
                GuiUtil.box(g, x, y, isRec ? 3 : 2, isRec ? 0xFFFF4040 : 0xFFAAAAAA);
                g.drawString(font, p.getName().getString(), x + 5, y - 4, isRec ? 0xFFFF8080 : 0xFF888888, false);
            }
        }
        // Камера
        if (minecraft.player != null) {
            Vec3 cp = minecraft.player.position();
            int x = sxPos(cp), y = syPos(cp);
            GuiUtil.diamond(g, x, y, 4, 0xFFFFFFFF);
            float yr = minecraft.player.getYRot() * Mth.DEG_TO_RAD;
            if (!side) GuiUtil.line(g, x, y, x + (int) (-Mth.sin(yr) * 14), y + (int) (Mth.cos(yr) * 14), 0xFFFFFFFF);
            g.drawString(font, "камера", x + 6, y + 2, 0xFFFFFFFF, false);
        }
        // Кадры
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        for (int i = 0; i < kfs.size(); i++) {
            CameraKeyframe k = kfs.get(i);
            Vec3 p = CameraPath.worldPos(k, partial);
            int x = sxPos(p), y = syPos(p);
            boolean sel = k == h.selectedKeyframe() || k == drag;
            GuiUtil.box(g, x, y, sel ? 4 : 3, sel ? 0xFFFFFF40 : 0xFFFF55FF);
            float[] rot = CameraPath.worldRot(k, p, partial);
            float yr = rot[0] * Mth.DEG_TO_RAD;
            if (!side) GuiUtil.line(g, x, y, x + (int) (-Mth.sin(yr) * 10), y + (int) (Mth.cos(yr) * 10), 0xFF66CCFF);
            String lbl = String.valueOf(i + 1) + (side ? "" : String.format("  y=%.1f", p.y)) + (k.attached ? " ⚓" : "");
            g.drawString(font, lbl, x + 6, y - 4, 0xFFFFFFFF, true);
        }
        g.drawString(font, "ЛКМ — тащить кадр • колесо над кадром — " + (side ? "X" : "высота") + " (Shift ×10) • колесо — масштаб • ПКМ — сдвиг • 2×клик — изменить",
                6, 26, 0xFF9A9AB0, false);
        super.render(g, mouseX, mouseY, delta);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
    }

    private CameraKeyframe kfAt(double mx, double my) {
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        for (CameraKeyframe k : h().path().keyframes()) {
            Vec3 p = CameraPath.worldPos(k, partial);
            if (Math.abs(sxPos(p) - mx) <= 5 && Math.abs(syPos(p) - my) <= 5) return k;
        }
        return null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        double mx = event.x(), my = event.y();
        if (event.button() == 1) {
            panning = true;
            lastMx = mx;
            lastMy = my;
            return true;
        }
        CameraKeyframe k = kfAt(mx, my);
        if (k != null) {
            h().setSelectedKeyframe(k);
            if (doubleClick) {
                minecraft.setScreen(new KeyframeEditScreen(this, k));
                return true;
            }
            drag = k;
            undoPushed = false;
            lastMx = mx;
            lastMy = my;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        double mx = event.x(), my = event.y();
        if (panning) {
            cx -= (mx - lastMx) / scale;
            cy -= (side ? -(my - lastMy) : (my - lastMy)) / scale;
            lastMx = mx;
            lastMy = my;
            return true;
        }
        if (drag != null) {
            if (!undoPushed) {
                h().path().pushUndo();
                undoPushed = true;
            }
            double da = (mx - lastMx) / scale;
            double db = (my - lastMy) / scale;
            drag.x += da;
            if (side) drag.y -= db;
            else drag.z += db;
            lastMx = mx;
            lastMy = my;
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (drag != null) {
            drag = null;
            h().path().save(h().file().path());
            return true;
        }
        if (panning) {
            panning = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        CameraKeyframe k = kfAt(mouseX, mouseY);
        boolean shift = com.mojang.blaze3d.platform.InputConstants.isKeyDown(minecraft.getWindow(), com.mojang.blaze3d.platform.InputConstants.KEY_LSHIFT);
        if (k != null) {
            h().path().pushUndo();
            double step = (shift ? 5 : 0.5) * Math.signum(scrollY);
            if (side) k.x += step;
            else k.y += step;
            h().path().save(h().file().path());
            return true;
        }
        double a = aOf(mouseX), b = bOf(mouseY);
        scale = Mth.clamp(scale * (scrollY > 0 ? 1.2 : 1 / 1.2), 0.1, 80);
        // зум вокруг курсора
        cx = a - (mouseX - width / 2.0) / scale;
        double d = (mouseY - (height + 20) / 2.0) / scale;
        cy = side ? b + d : b - d;
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
