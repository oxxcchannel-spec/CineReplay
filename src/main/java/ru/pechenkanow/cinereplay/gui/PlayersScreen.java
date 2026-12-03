package ru.pechenkanow.cinereplay.gui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.camera.ReplayCamera;
import ru.pechenkanow.cinereplay.replay.ReplayEnvironment;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.util.*;

/**
 * Список игроков в реплее (как "Player Overview"): смотреть глазами, перелететь к игроку,
 * сделать целью камеры, скрыть / показать по одному.
 */
public class PlayersScreen extends Screen {
    private static final int ROW_H = 22;
    private final Screen parent;
    private EditBox search;
    private double scroll;
    private final List<Row> rows = new ArrayList<>();

    private record Row(UUID id, String name, PlayerInfo info, Player entity, double dist, boolean recorded) {
    }

    /** Кнопки строки: подпись, подсказка. */
    private static final String[] ACTIONS = {"Глаза", "К нему", "Облёт", "Следить"};

    public PlayersScreen(Screen parent) {
        super(Component.literal("Игроки в реплее"));
        this.parent = parent;
    }

    private int panelW() {
        return Math.min(460, width - 20);
    }

    private int x1() {
        return (width - panelW()) / 2;
    }

    private int top() {
        return 54;
    }

    private int bottom() {
        return height - 34;
    }

    @Override
    protected void init() {
        int x = x1(), w = panelW();
        search = new EditBox(font, x, 30, w - 2 * 92, 18, Component.literal("search"));
        search.setHint(Component.literal("Поиск по нику…"));
        search.setResponder(s -> scroll = 0);
        addRenderableWidget(search);
        addRenderableWidget(Button.builder(Component.literal("Показать всех"), b -> setAll(false)).bounds(x + w - 2 * 92 + 4, 29, 88, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Скрыть всех"), b -> setAll(true)).bounds(x + w - 88, 29, 88, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(width / 2 - 60, height - 26, 120, 20).build());
    }

    private void setAll(boolean hide) {
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return;
        ReplayEnvironment env = h.path().env;
        if (hide) {
            for (Row r : rows) if (!r.recorded) env.hiddenPlayers.add(r.id.toString());
        } else {
            env.hiddenPlayers.clear();
            env.hideOtherPlayers = false;
            env.hideRecordedPlayer = false;
        }
        h.path().save(h.file().path());
    }

    private void collect() {
        rows.clear();
        ReplayHandler h = ReplayHandler.get();
        if (h == null || minecraft.level == null || minecraft.getConnection() == null) return;
        Entity cam = minecraft.player;
        Entity rec = h.recordedPlayer();
        Map<UUID, Row> map = new LinkedHashMap<>();
        for (Player p : minecraft.level.players()) {
            if (p == minecraft.player) continue;
            PlayerInfo info = minecraft.getConnection().getPlayerInfo(p.getUUID());
            map.put(p.getUUID(), new Row(p.getUUID(), p.getName().getString(), info, p, cam == null ? 0 : cam.distanceTo(p), p == rec));
        }
        for (PlayerInfo info : minecraft.getConnection().getListedOnlinePlayers()) {
            UUID id = info.getProfile().id();
            if (map.containsKey(id) || (minecraft.player != null && id.equals(minecraft.player.getUUID()))) continue;
            map.put(id, new Row(id, info.getProfile().name(), info, null, Double.MAX_VALUE, false));
        }
        String q = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        for (Row r : map.values()) {
            if (!q.isEmpty() && !r.name.toLowerCase(Locale.ROOT).contains(q)) continue;
            rows.add(r);
        }
        rows.sort(Comparator.comparing((Row r) -> !r.recorded).thenComparingDouble(r -> r.dist));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        collect();
        super.render(g, mouseX, mouseY, delta);
        int x = x1(), w = panelW(), top = top(), bottom = bottom();
        g.drawCenteredString(font, "Игроки в реплее  §7(" + rows.size() + ")", width / 2, 12, 0xFFFFFFFF);
        GuiUtil.panel(g, x - 4, top - 4, x + w + 4, bottom + 4);
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return;
        ReplayEnvironment env = h.path().env;
        double max = Math.max(0, rows.size() * ROW_H - (bottom - top));
        scroll = Mth.clamp(scroll, 0, max);
        g.enableScissor(x, top, x + w, bottom);
        Entity camEntity = minecraft.getCameraEntity();
        for (int i = 0; i < rows.size(); i++) {
            int y = top + i * ROW_H - (int) scroll;
            if (y + ROW_H < top || y > bottom) continue;
            Row r = rows.get(i);
            boolean hover = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + ROW_H && mouseY >= top && mouseY < bottom;
            if (hover) g.fill(x, y, x + w, y + ROW_H - 2, 0x30FFFFFF);
            if (r.entity != null && r.entity == camEntity) g.fill(x, y, x + 2, y + ROW_H - 2, 0xFF3A8EE6);
            boolean hidden = r.entity != null && env.hides(r.entity, h.recordedPlayer());
            if (r.info != null) PlayerFaceRenderer.draw(g, r.info.getSkin(), x + 4, y + 2, 16);
            int nameColor = r.entity == null ? 0xFF808080 : hidden ? 0xFF8A8A8A : 0xFFFFFFFF;
            g.drawString(font, r.name + (r.recorded ? " §6(записывал)" : ""), x + 26, y + 3, nameColor, false);
            String sub = r.entity == null ? "далеко / не загружен" : String.format(Locale.ROOT, "%.0f м", r.dist)
                    + (hidden ? "  •  скрыт" : "");
            g.drawString(font, sub, x + 26, y + 12, 0xFF909090, false);
            if (r.entity == null) continue;
            // Кнопки-чипы справа
            int bx = x + w - 4;
            for (int a = ACTIONS.length; a >= 0; a--) {
                String label = a == ACTIONS.length ? (hidden ? "Показать" : "Скрыть") : ACTIONS[a];
                int bw = font.width(label) + 10;
                bx -= bw + 3;
                boolean bh = mouseX >= bx && mouseX < bx + bw && mouseY >= y + 3 && mouseY < y + 17 && mouseY >= top && mouseY < bottom;
                int bg = a == ACTIONS.length ? (hidden ? 0xFF2E5E2E : 0xFF5E2E2E) : 0xFF2A3340;
                g.fill(bx, y + 3, bx + bw, y + 17, bh ? (bg | 0x00202020) : bg);
                g.drawString(font, label, bx + 5, y + 6, 0xFFFFFFFF, false);
            }
        }
        g.disableScissor();
        if (rows.isEmpty()) g.drawCenteredString(font, "Игроков рядом нет", width / 2, top + 20, 0xFF909090);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        double mx = event.x(), my = event.y();
        int x = x1(), w = panelW(), top = top(), bottom = bottom();
        if (mx < x || mx >= x + w || my < top || my >= bottom) return false;
        int idx = (int) ((my - top + scroll) / ROW_H);
        if (idx < 0 || idx >= rows.size()) return false;
        Row r = rows.get(idx);
        if (r.entity == null) return true;
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return true;
        int y = top + idx * ROW_H - (int) scroll;
        if (my < y + 3 || my >= y + 17) return true;
        boolean hidden = h.path().env.hides(r.entity, h.recordedPlayer());
        int bx = x + w - 4;
        for (int a = ACTIONS.length; a >= 0; a--) {
            String label = a == ACTIONS.length ? (hidden ? "Показать" : "Скрыть") : ACTIONS[a];
            int bw = font.width(label) + 10;
            bx -= bw + 3;
            if (mx >= bx && mx < bx + bw) {
                doAction(h, r, a, hidden);
                return true;
            }
        }
        if (doubleClick) doAction(h, r, 0, hidden);
        return true;
    }

    private void doAction(ReplayHandler h, Row r, int a, boolean hidden) {
        Player e = r.entity;
        switch (a) {
            case 0 -> {
                minecraft.setCameraEntity(e);
                onClose();
            }
            case 1 -> {
                minecraft.setCameraEntity(minecraft.player);
                Vec3 look = e.getLookAngle();
                Vec3 pos = e.position().subtract(look.x * 3, -1.2, look.z * 3);
                h.camera().teleport(pos.x, pos.y, pos.z, e.getYRot(), 15f);
                onClose();
            }
            case 2 -> {
                h.camera().setMode(ReplayCamera.Mode.ORBIT, e);
                onClose();
            }
            case 3 -> {
                h.camera().setMode(ReplayCamera.Mode.FOLLOW, e);
                onClose();
            }
            default -> {
                var env = h.path().env;
                String id = e.getStringUUID();
                if (hidden) {
                    env.hiddenPlayers.remove(id);
                    if (r.recorded) env.hideRecordedPlayer = false;
                    else env.hideOtherPlayers = false;
                } else {
                    env.hiddenPlayers.add(id);
                }
                h.path().save(h.file().path());
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll -= scrollY * 22;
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
