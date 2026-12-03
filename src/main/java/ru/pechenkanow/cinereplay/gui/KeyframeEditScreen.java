package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.util.Locale;

/**
 * Точное редактирование ключевого кадра: время, позиция, поворот, крен, FOV, переход.
 */
public class KeyframeEditScreen extends Screen {
    private final Screen parent;
    private final CameraKeyframe kf;
    private String[] labels = {"Время (сек)", "X", "Y", "Z", "Поворот (yaw)", "Наклон (pitch)", "Крен (roll)", "FOV"};
    private final EditBox[] boxes = new EditBox[labels.length];
    private CameraKeyframe.Ease ease;
    private String error = "";

    public KeyframeEditScreen(Screen parent, CameraKeyframe kf) {
        super(Component.literal("Ключевой кадр"));
        this.parent = parent;
        this.kf = kf;
        this.ease = kf.ease == null ? CameraKeyframe.Ease.SMOOTH : kf.ease;
        if (kf.attached) {
            labels[1] = "Смещение X";
            labels[2] = "Смещение Y";
            labels[3] = "Смещение Z";
        }
    }

    private static String f(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    @Override
    protected void init() {
        double[] vals = {kf.timeMs / 1000.0, kf.x, kf.y, kf.z, kf.yaw, kf.pitch, kf.roll, kf.fov};
        int cx = width / 2;
        int y = 30;
        for (int i = 0; i < labels.length; i++) {
            EditBox b = new EditBox(font, cx + 4, y + i * 22, 110, 18, Component.literal(labels[i]));
            b.setValue(f(vals[i]));
            boxes[i] = addRenderableWidget(b);
        }
        int by = y + labels.length * 22 + 4;
        addRenderableWidget(Button.builder(Component.literal("Переход: " + ease.title), b -> {
            CameraKeyframe.Ease[] all = CameraKeyframe.Ease.values();
            ease = all[(ease.ordinal() + 1) % all.length];
            b.setMessage(Component.literal("Переход: " + ease.title));
        }).bounds(cx - 110, by, 220, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Взять из текущей камеры"), b -> fromCamera()).bounds(cx - 110, by + 24, 108, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Кривая…"), b -> minecraft.setScreen(new CurveEditorScreen(this, kf))).bounds(cx + 2, by + 24, 108, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Сохранить"), b -> save()).bounds(cx - 110, by + 52, 108, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Отмена"), b -> onClose()).bounds(cx + 2, by + 52, 108, 20).build());
    }

    private void fromCamera() {
        ReplayHandler h = ReplayHandler.get();
        if (h == null || minecraft.player == null) return;
        var p = minecraft.player;
        double ox = 0, oy = 0, oz = 0;
        if (kf.attached) {
            var t = ru.pechenkanow.cinereplay.camera.CameraPath.findEntity(kf.lookAt);
            if (t != null) {
                ox = t.getX();
                oy = t.getY();
                oz = t.getZ();
            }
        }
        double[] vals = {kf.timeMs / 1000.0, p.getX() - ox, p.getY() - oy, p.getZ() - oz, p.getYRot(), p.getXRot(), h.camera().roll(), h.camera().effectiveFov()};
        for (int i = 1; i < vals.length; i++) boxes[i].setValue(f(vals[i]));
    }

    private void save() {
        double[] v = new double[labels.length];
        try {
            for (int i = 0; i < labels.length; i++) v[i] = Double.parseDouble(boxes[i].getValue().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            error = "Не число в одном из полей";
            return;
        }
        kf.timeMs = Math.max(0, Math.round(v[0] * 1000));
        kf.x = v[1];
        kf.y = v[2];
        kf.z = v[3];
        kf.yaw = (float) v[4];
        kf.pitch = (float) Math.max(-90, Math.min(90, v[5]));
        kf.roll = (float) v[6];
        kf.fov = (float) Math.max(5, Math.min(170, v[7]));
        kf.ease = ease;
        ReplayHandler h = ReplayHandler.get();
        if (h != null) {
            h.path().sort();
            h.path().save(h.file().path());
        }
        onClose();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFFFF);
        for (int i = 0; i < labels.length; i++) {
            g.drawString(font, labels[i], width / 2 - 110, 35 + i * 22, 0xFFDDDDDD, false);
        }
        if (kf.lookAt != null) {
            String info = (kf.attached ? "Едет за целью и смотрит на неё" : "Смотрит на цель") + " (поворот задаётся автоматически)";
            g.drawCenteredString(font, info, width / 2, 20, 0xFF66FF66);
        }
        if (!error.isEmpty()) g.drawCenteredString(font, error, width / 2, height - 20, 0xFFFF5555);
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
