package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import ru.pechenkanow.cinereplay.camera.CameraPath;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.util.TimeFmt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Все метки реплея одним списком: записанные (клавиша M во время игры) и свои.
 * Клик - перейти, можно переименовать и удалить свои.
 */
public class MarkersScreen extends Screen {
    private static final int ROW_H = 18;
    private final Screen parent;
    private double scroll;
    private int selected = -1;
    private EditBox nameBox;
    private final List<Object> list = new ArrayList<>();

    public MarkersScreen(Screen parent) {
        super(Component.literal("Метки"));
        this.parent = parent;
    }

    private int x1() {
        return width / 2 - 170;
    }

    private int top() {
        return 30;
    }

    private int bottom() {
        return height - 60;
    }

    private void collect() {
        list.clear();
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return;
        list.addAll(h.meta().markers);
        list.addAll(h.path().markers());
        list.sort(Comparator.comparingLong(MarkersScreen::timeOf));
    }

    private static long timeOf(Object o) {
        return o instanceof ReplayMeta.Marker m ? m.timeMs : ((CameraPath.UserMarker) o).timeMs;
    }

    private static String nameOf(Object o) {
        return o instanceof ReplayMeta.Marker m ? m.name : ((CameraPath.UserMarker) o).name;
    }

    @Override
    protected void init() {
        collect();
        int y = height - 52;
        nameBox = new EditBox(font, width / 2 - 170, y, 200, 20, Component.literal("name"));
        nameBox.setHint(Component.literal("Название выбранной метки"));
        nameBox.setMaxLength(60);
        addRenderableWidget(nameBox);
        addRenderableWidget(Button.builder(Component.literal("Переименовать"), b -> rename()).bounds(width / 2 + 34, y, 136, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+ Метка здесь"), b -> {
            ReplayHandler h = ReplayHandler.get();
            if (h == null) return;
            h.path().markers().add(new CameraPath.UserMarker(h.time(), "Метка " + (h.path().markers().size() + 1)));
            h.path().save(h.file().path());
            collect();
        }).bounds(width / 2 - 170, height - 26, 110, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Удалить"), b -> delete()).bounds(width / 2 - 55, height - 26, 110, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(width / 2 + 60, height - 26, 110, 20).build());
    }

    private void rename() {
        ReplayHandler h = ReplayHandler.get();
        if (h == null || selected < 0 || selected >= list.size()) return;
        String n = nameBox.getValue().trim();
        if (n.isEmpty()) return;
        Object o = list.get(selected);
        if (o instanceof ReplayMeta.Marker m) m.name = n;
        else ((CameraPath.UserMarker) o).name = n;
        h.path().save(h.file().path());
    }

    private void delete() {
        ReplayHandler h = ReplayHandler.get();
        if (h == null || selected < 0 || selected >= list.size()) return;
        Object o = list.get(selected);
        if (o instanceof CameraPath.UserMarker um) {
            h.path().markers().remove(um);
            h.path().save(h.file().path());
        } else {
            h.meta().markers.remove(o); // записанные метки - только до выхода (файл реплея не переписываем)
        }
        selected = -1;
        collect();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        ReplayHandler h = ReplayHandler.get();
        g.drawCenteredString(font, "Метки  §7(" + list.size() + ")  —  клик: перейти", width / 2, 12, 0xFFFFFFFF);
        int x = x1(), top = top(), bottom = bottom();
        GuiUtil.panel(g, x - 4, top - 4, x + 344, bottom + 4);
        scroll = Mth.clamp(scroll, 0, Math.max(0, list.size() * ROW_H - (bottom - top)));
        g.enableScissor(x, top, x + 340, bottom);
        for (int i = 0; i < list.size(); i++) {
            int y = top + i * ROW_H - (int) scroll;
            if (y + ROW_H < top || y > bottom) continue;
            Object o = list.get(i);
            boolean hover = mouseX >= x && mouseX < x + 340 && mouseY >= y && mouseY < y + ROW_H;
            if (i == selected) g.fill(x, y, x + 340, y + ROW_H - 1, 0xA0306090);
            else if (hover) g.fill(x, y, x + 340, y + ROW_H - 1, 0x30FFFFFF);
            boolean rec = o instanceof ReplayMeta.Marker;
            g.fill(x + 3, y + 5, x + 8, y + 10, rec ? 0xFFFF5555 : 0xFF55AAFF);
            g.drawString(font, TimeFmt.format(timeOf(o)), x + 12, y + 5, 0xFFB0B0B0, false);
            g.drawString(font, nameOf(o), x + 62, y + 5, 0xFFFFFFFF, false);
            if (h != null && Math.abs(timeOf(o) - h.time()) < 500) g.drawString(font, "◀ сейчас", x + 290, y + 5, 0xFFFFD27A, false);
        }
        g.disableScissor();
        if (list.isEmpty()) g.drawCenteredString(font, "Меток нет. Во время записи - клавиша M, в редакторе - ПКМ по таймлайну", width / 2, top + 20, 0xFF909090);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        int x = x1(), top = top(), bottom = bottom();
        if (event.x() >= x && event.x() < x + 340 && event.y() >= top && event.y() < bottom) {
            int idx = (int) ((event.y() - top + scroll) / ROW_H);
            if (idx >= 0 && idx < list.size()) {
                selected = idx;
                nameBox.setValue(nameOf(list.get(idx)));
                ReplayHandler h = ReplayHandler.get();
                if (h != null) h.seek(Math.max(0, timeOf(list.get(idx)) - 1000));
                if (doubleClick) onClose();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll -= scrollY * 18;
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
