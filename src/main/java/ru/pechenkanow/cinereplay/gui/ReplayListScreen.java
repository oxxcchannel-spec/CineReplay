package ru.pechenkanow.cinereplay.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.replay.ReplayLibrary;
import ru.pechenkanow.cinereplay.util.TimeFmt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;

/**
 * Библиотека реплеев: обложки, понятные названия (сервер + дата), группировка по дням,
 * поиск, сортировка, фильтр по серверу, избранное, заметки, переименование.
 */
public class ReplayListScreen extends Screen {
    private static final int ROW_H = 42;
    private static final int HEADER_H = 16;
    private static final String[] SORTS = {"Сначала новые", "Сначала старые", "Самые длинные", "Самые большие", "По названию"};
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy, EEEE", Locale.of("ru"));
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    /** Один реплей. */
    private static final class Item {
        Path path;
        ReplayMeta meta;
        ReplayLibrary.Info info;
        long size;
        String error;
        String server;
        String title;
        LocalDate day;
        long when;
    }

    /** Строка списка: заголовок дня или реплей. */
    private record Row(String header, Item item) {
    }

    private static int sortMode = 0;
    private static String serverFilter = null;
    private static boolean favOnly = false;
    private static String lastSearch = "";

    private final Screen parent;
    private final List<Item> all = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final List<String> servers = new ArrayList<>();
    private Item selected;
    private double scroll;
    private long totalSize;

    private EditBox search, noteBox, renameBox;
    private Button sortBtn, serverBtn, favBtn;
    private Button playBtn, renameBtn, starBtn, deleteBtn, resumeBtn;
    private long resumeAt;
    private boolean renaming;

    public ReplayListScreen(Screen parent) {
        super(Component.literal("Мои реплеи"));
        this.parent = parent;
    }

    // ------------------------------------------------------------------ данные

    private void reload() {
        all.clear();
        totalSize = 0;
        Set<String> srv = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        try (Stream<Path> s = Files.list(ReplayFormat.replaysDir())) {
            for (Path p : s.filter(f -> f.getFileName().toString().endsWith(ReplayFormat.EXTENSION)).toList()) {
                Item it = new Item();
                it.path = p;
                try {
                    it.size = Files.size(p);
                } catch (Exception ignored) {
                }
                totalSize += it.size;
                String[] err = new String[1];
                it.meta = ReplayLibrary.meta(p, err);
                it.error = err[0];
                it.info = ReplayLibrary.info(p);
                it.server = it.meta == null ? "?" : Recorder.serverLabel(it.meta);
                if (it.meta != null && "сервер".equals(it.server)) it.server = "неизвестный сервер";
                it.when = it.meta != null && it.meta.startedAt > 0 ? it.meta.startedAt : lastModified(p);
                it.day = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).toLocalDate();
                it.title = !it.info.title.isEmpty() ? it.info.title : autoTitle(it);
                srv.add(it.server);
                all.add(it);
            }
        } catch (Exception ignored) {
        }
        servers.clear();
        servers.addAll(srv);
        if (serverFilter != null && !servers.contains(serverFilter)) serverFilter = null;
        if (selected != null) {
            Path sp = selected.path;
            selected = all.stream().filter(i -> i.path.equals(sp)).findFirst().orElse(null);
        }
        rebuildRows();
    }

    private static long lastModified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Название по умолчанию: "Сервер — 21:05". */
    private static String autoTitle(Item it) {
        String time = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).format(HM);
        return it.server + " — " + time;
    }

    private void rebuildRows() {
        rows.clear();
        String q = search == null ? lastSearch : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<Item> list = new ArrayList<>();
        for (Item it : all) {
            if (favOnly && !it.info.favorite) continue;
            if (serverFilter != null && !serverFilter.equalsIgnoreCase(it.server)) continue;
            if (!q.isEmpty()) {
                String hay = (it.title + " " + it.server + " " + it.path.getFileName() + " " + it.info.note + " "
                        + (it.meta == null ? "" : it.meta.playerName + " " + it.meta.serverAddress)).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            list.add(it);
        }
        Comparator<Item> c = switch (sortMode) {
            case 1 -> Comparator.comparingLong(i -> i.when);
            case 2 -> Comparator.comparingLong((Item i) -> i.meta == null ? 0 : i.meta.durationMs).reversed();
            case 3 -> Comparator.comparingLong((Item i) -> i.size).reversed();
            case 4 -> Comparator.comparing((Item i) -> i.title, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparingLong((Item i) -> i.when).reversed();
        };
        list.sort(Comparator.comparing((Item i) -> !i.info.favorite || sortMode > 1 ? 1 : 0).thenComparing(c));
        boolean groupByDay = sortMode <= 1;
        LocalDate lastDay = null;
        boolean favHeader = false;
        for (Item it : list) {
            if (groupByDay) {
                if (it.info.favorite && !favOnly) {
                    if (!favHeader) {
                        rows.add(new Row("★ Избранное", null));
                        favHeader = true;
                    }
                } else if (!it.day.equals(lastDay)) {
                    rows.add(new Row(dayTitle(it.day), null));
                    lastDay = it.day;
                }
            }
            rows.add(new Row(null, it));
        }
    }

    private static String dayTitle(LocalDate d) {
        LocalDate today = LocalDate.now();
        if (d.equals(today)) return "Сегодня";
        if (d.equals(today.minusDays(1))) return "Вчера";
        return d.format(DAY);
    }

    // ------------------------------------------------------------------ разметка

    private boolean details() {
        return width >= 520;
    }

    private int listX1() {
        return 8;
    }

    private int listX2() {
        return details() ? width - 236 : width - 8;
    }

    private int listTop() {
        return 52;
    }

    private int listBottom() {
        return height - 30;
    }

    private int detX() {
        return width - 228;
    }

    @Override
    protected void init() {
        int x1 = listX1(), x2 = listX2();
        int fw = x2 - x1;
        int btnW = Math.min(110, (fw - 160) / 3);
        search = new EditBox(font, x1, 28, fw - btnW * 3 - 12, 18, Component.literal("search"));
        search.setHint(Component.literal("Поиск: сервер, название, игрок, заметка…"));
        search.setValue(lastSearch);
        search.setResponder(s -> {
            lastSearch = s;
            scroll = 0;
            rebuildRows();
        });
        addRenderableWidget(search);
        int bx = x2 - btnW * 3 - 8;
        sortBtn = addRenderableWidget(Button.builder(Component.literal(SORTS[sortMode]), b -> {
            sortMode = (sortMode + 1) % SORTS.length;
            b.setMessage(Component.literal(SORTS[sortMode]));
            rebuildRows();
        }).bounds(bx, 27, btnW, 20).build());
        serverBtn = addRenderableWidget(Button.builder(Component.literal(serverText()), b -> {
            if (servers.isEmpty()) return;
            int i = serverFilter == null ? -1 : servers.indexOf(serverFilter);
            serverFilter = i + 1 >= servers.size() ? null : servers.get(i + 1);
            b.setMessage(Component.literal(serverText()));
            scroll = 0;
            rebuildRows();
        }).bounds(bx + btnW + 4, 27, btnW, 20).build());
        serverBtn.setTooltip(Tooltip.create(Component.literal("Показать реплеи только с одного сервера (по кругу)")));
        favBtn = addRenderableWidget(Button.builder(Component.literal(favText()), b -> {
            favOnly = !favOnly;
            b.setMessage(Component.literal(favText()));
            scroll = 0;
            rebuildRows();
        }).bounds(bx + (btnW + 4) * 2, 27, btnW, 20).build());

        // Нижняя панель
        int by = height - 24;
        addRenderableWidget(Button.builder(Component.literal("Открыть папку"), b -> Util.getPlatform().openPath(ReplayFormat.replaysDir()))
                .bounds(8, by, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Настройки"), b -> minecraft.setScreen(new CineConfigScreen(this)))
                .bounds(112, by, 90, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose()).bounds(width - 98, by, 90, 20).build());

        if (details()) {
            int dx = detX(), dw = 220;
            int y = listTop() + 132 + 104;
            noteBox = new EditBox(font, dx, y, dw, 18, Component.literal("note"));
            noteBox.setMaxLength(200);
            noteBox.setHint(Component.literal("Заметка (Enter - сохранить)"));
            addRenderableWidget(noteBox);
            y += 24;
            playBtn = addRenderableWidget(Button.builder(Component.literal("▶  Смотреть"), b -> play()).bounds(dx, y, dw - 84, 20).build());
            resumeBtn = addRenderableWidget(Button.builder(Component.literal("Продолжить"), b -> {
                if (selected != null && selected.meta != null) ReplayHandler.start(selected.path, resumeAt);
            }).bounds(dx + dw - 80, y, 80, 20).build());
            y += 24;
            int hw = (dw - 4) / 2;
            renameBtn = addRenderableWidget(Button.builder(Component.literal("Переименовать"), b -> startRename()).bounds(dx, y, hw, 20).build());
            renameBtn.setTooltip(Tooltip.create(Component.literal("Название в списке и имя файла (F2)")));
            starBtn = addRenderableWidget(Button.builder(Component.literal("☆ В избранное"), b -> toggleFav()).bounds(dx + hw + 4, y, hw, 20).build());
            y += 24;
            deleteBtn = addRenderableWidget(Button.builder(Component.literal("Удалить"), b -> delete()).bounds(dx, y, hw, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Убрать обложку"), b -> {
                if (selected == null) return;
                try {
                    Files.deleteIfExists(ReplayLibrary.thumbPath(selected.path));
                } catch (Exception ignored) {
                }
                ReplayLibrary.releaseThumb(selected.path);
            }).bounds(dx + hw + 4, y, hw, 20).build()).setTooltip(Tooltip.create(Component.literal(
                    "Вернуть обложку из записи. Свою обложку можно сделать в реплее клавишей N")));
            renameBox = new EditBox(font, dx, listTop() + 132 + 104 - 24, dw, 18, Component.literal("rename"));
            renameBox.setMaxLength(90);
            renameBox.visible = false;
            addRenderableWidget(renameBox);
        } else {
            int bw = 90;
            int x = width / 2 - (bw * 3 + 8) / 2;
            playBtn = addRenderableWidget(Button.builder(Component.literal("▶ Смотреть"), b -> play()).bounds(x, by, bw, 20).build());
            starBtn = addRenderableWidget(Button.builder(Component.literal("☆"), b -> toggleFav()).bounds(x + bw + 4, by, bw, 20).build());
            deleteBtn = addRenderableWidget(Button.builder(Component.literal("Удалить"), b -> delete()).bounds(x + (bw + 4) * 2, by, bw, 20).build());
        }
        reload();
        updateButtons();
    }

    private String serverText() {
        String s = serverFilter == null ? "Все серверы" : serverFilter;
        return font == null ? s : font.plainSubstrByWidth(s, 100);
    }

    private static String favText() {
        return favOnly ? "★ Только избранные" : "☆ Все реплеи";
    }

    private void updateButtons() {
        boolean has = selected != null;
        if (playBtn != null) playBtn.active = has && selected.meta != null && !ReplayHandler.isActive();
        if (renameBtn != null) renameBtn.active = has;
        if (deleteBtn != null) deleteBtn.active = has;
        if (starBtn != null) {
            starBtn.active = has;
            boolean fav = has && selected.info.favorite;
            starBtn.setMessage(Component.literal(details() ? (fav ? "★ Избранное" : "☆ В избранное") : (fav ? "★" : "☆")));
        }
        if (resumeBtn != null) {
            resumeAt = 0;
            if (has) {
                try {
                    resumeAt = ru.pechenkanow.cinereplay.camera.CameraPath.load(selected.path).lastViewMs;
                } catch (Throwable ignored) {
                }
            }
            resumeBtn.active = has && selected.meta != null && resumeAt > 5000 && !ReplayHandler.isActive();
            resumeBtn.setTooltip(Tooltip.create(Component.literal(resumeAt > 5000
                    ? "Открыть с места, где остановился: " + TimeFmt.format(resumeAt) : "Ещё не смотрел")));
        }
        if (noteBox != null) {
            noteBox.active = has;
            noteBox.setValue(has ? selected.info.note : "");
        }
        if (renameBox != null && !has) {
            renaming = false;
            renameBox.visible = false;
        }
    }

    // ------------------------------------------------------------------ действия

    private void play() {
        if (selected == null || selected.meta == null) return;
        ReplayHandler.start(selected.path);
    }

    private void toggleFav() {
        if (selected == null) return;
        selected.info.favorite = !selected.info.favorite;
        ReplayLibrary.saveInfo(selected.path, selected.info);
        rebuildRows();
        updateButtons();
    }

    private void saveNote() {
        if (selected == null || noteBox == null) return;
        selected.info.note = noteBox.getValue().trim();
        ReplayLibrary.saveInfo(selected.path, selected.info);
    }

    private void startRename() {
        if (selected == null || renameBox == null) return;
        renaming = true;
        renameBox.visible = true;
        renameBox.setValue(selected.title);
        setFocused(renameBox);
        renameBox.setFocused(true);
    }

    private void applyRename() {
        if (selected == null || !renaming) return;
        String t = renameBox.getValue().trim();
        renaming = false;
        renameBox.visible = false;
        if (t.isEmpty() || t.equals(selected.title)) return;
        ReplayLibrary.Info info = selected.info;
        info.title = t;
        Path p = selected.path;
        // Файл тоже переименовываем: дата в начале - чтобы в папке они шли по порядку
        String date = Instant.ofEpochMilli(selected.when).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm"));
        try {
            p = ReplayLibrary.renameFile(selected.path, date + "_" + t);
        } catch (Exception e) {
            // имя занято или файл открыт - оставим только название в списке
        }
        ReplayLibrary.saveInfo(p, info);
        selected.path = p;
        reload();
        updateButtons();
    }

    private void delete() {
        if (selected == null) return;
        Item it = selected;
        minecraft.setScreen(new ConfirmScreen(ok -> {
            if (ok) {
                try {
                    ReplayLibrary.delete(it.path);
                } catch (Exception ignored) {
                }
                selected = null;
            }
            minecraft.setScreen(this);
        }, Component.literal("Удалить реплей навсегда?"), Component.literal(it.title + "  (" + TimeFmt.size(it.size) + ")")));
    }

    // ------------------------------------------------------------------ отрисовка

    private int contentHeight() {
        int h = 0;
        for (Row r : rows) h += r.header != null ? HEADER_H : ROW_H;
        return h;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        g.drawString(font, "§lМои реплеи", 8, 10, 0xFFFFFFFF, true);
        String stats = all.size() + " реплеев  •  " + TimeFmt.size(totalSize) + (rows.size() != all.size() ? "" : "");
        g.drawString(font, stats, 8 + font.width("§lМои реплеи") + 10, 10, 0xFF9AA4B0, false);

        int x1 = listX1(), x2 = listX2(), top = listTop(), bottom = listBottom();
        GuiUtil.panel(g, x1 - 2, top - 2, x2 + 2, bottom + 2);
        double max = Math.max(0, contentHeight() - (bottom - top));
        scroll = Mth.clamp(scroll, 0, max);
        g.enableScissor(x1, top, x2, bottom);
        int y = top - (int) scroll;
        for (Row r : rows) {
            int h = r.header != null ? HEADER_H : ROW_H;
            if (y + h >= top && y <= bottom) {
                if (r.header != null) drawHeader(g, r.header, x1, y, x2);
                else drawItem(g, r.item, x1, y, x2, mouseX, mouseY, top, bottom);
            }
            y += h;
        }
        g.disableScissor();
        if (max > 0) {
            int trackH = bottom - top;
            int barH = Math.max(16, (int) (trackH * trackH / (double) (trackH + max)));
            int barY = top + (int) ((trackH - barH) * (scroll / max));
            g.fill(x2 - 3, barY, x2 - 1, barY + barH, 0x90FFFFFF);
        }
        if (rows.isEmpty()) {
            g.drawCenteredString(font, all.isEmpty() ? "Реплеев пока нет. Зайди на сервер - запись начнётся сама (или F9)."
                    : "Ничего не найдено", (x1 + x2) / 2, top + 24, 0xFF909090);
        }
        if (details()) drawDetails(g);
    }

    private void drawHeader(GuiGraphics g, String text, int x1, int y, int x2) {
        g.drawString(font, text, x1 + 6, y + 5, 0xFFFFD27A, false);
        int tx = x1 + 12 + font.width(text);
        g.fill(tx, y + 9, x2 - 6, y + 10, 0x30FFFFFF);
    }

    private void drawItem(GuiGraphics g, Item it, int x1, int y, int x2, int mx, int my, int top, int bottom) {
        boolean hover = mx >= x1 && mx < x2 && my >= y && my < y + ROW_H && my >= top && my < bottom;
        if (it == selected) g.fill(x1, y, x2, y + ROW_H - 2, 0xA0234A78);
        else if (hover) g.fill(x1, y, x2, y + ROW_H - 2, 0x28FFFFFF);
        // Обложка
        int tw = 64, th = 36;
        int tx = x1 + 3, ty = y + 2;
        drawThumb(g, it, tx, ty, tw, th);
        // Тексты
        int textX = tx + tw + 8;
        int starW = 14;
        int maxW = x2 - textX - starW - 8;
        String title = it.title;
        g.drawString(font, font.plainSubstrByWidth(title, maxW), textX, y + 4, it.meta == null ? 0xFFFF7070 : 0xFFFFFFFF, false);
        String line2;
        if (it.meta == null) {
            line2 = "§cфайл повреждён: " + it.error;
        } else {
            String t = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).format(sortMode <= 1 ? HM : FULL);
            line2 = "§b" + it.server + "§7  •  " + t + "  •  " + TimeFmt.format(it.meta.durationMs);
        }
        g.drawString(font, font.plainSubstrByWidth(line2, maxW), textX, y + 15, 0xFFB8C0CC, false);
        StringBuilder l3 = new StringBuilder(TimeFmt.size(it.size));
        if (it.meta != null) {
            if (it.meta.playerName != null && !it.meta.playerName.isEmpty()) l3.append("  •  ").append(it.meta.playerName);
            if (it.meta.hasVoice) l3.append("  •  §aголос§7");
            if (!it.meta.markers.isEmpty()) l3.append("  •  меток: ").append(it.meta.markers.size());
        }
        if (it.path.getFileName().toString().contains("_recovered")) l3.append("  •  §6восстановлен после вылета§7");
        if (!it.info.note.isEmpty()) l3.append("  •  ✎ ").append(it.info.note);
        g.drawString(font, font.plainSubstrByWidth(l3.toString(), maxW), textX, y + 26, 0xFF7E8894, false);
        // Звёздочка
        int sx = x2 - starW - 4;
        boolean sh = mx >= sx && mx < sx + starW && my >= y + 2 && my < y + 16;
        g.drawString(font, it.info.favorite ? "★" : "☆", sx + 3, y + 5, it.info.favorite ? 0xFFFFD04A : (sh ? 0xFFFFFFFF : 0x60FFFFFF), false);
    }

    private void drawThumb(GuiGraphics g, Item it, int x, int y, int w, int h) {
        Identifier tex = ReplayLibrary.thumbTexture(it.path);
        if (tex != null) {
            g.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0, 0, w, h, ReplayLibrary.THUMB_W, ReplayLibrary.THUMB_H,
                    ReplayLibrary.THUMB_W, ReplayLibrary.THUMB_H);
        } else {
            // Заглушка: цвет от названия сервера, первая буква
            int hash = it.server.hashCode();
            int c = 0xFF000000 | ((0x30 + (hash & 0x3F)) << 16) | ((0x30 + ((hash >> 6) & 0x3F)) << 8) | (0x40 + ((hash >> 12) & 0x3F));
            g.fill(x, y, x + w, y + h, c);
            String letter = it.server.isEmpty() ? "?" : it.server.substring(0, 1).toUpperCase(Locale.ROOT);
            g.drawCenteredString(font, letter, x + w / 2, y + h / 2 - 4, 0xC0FFFFFF);
        }
        GuiUtil.outline(g, x, y, x + w, y + h, 0x40FFFFFF);
    }

    private void drawDetails(GuiGraphics g) {
        int dx = detX(), dw = 220, top = listTop();
        GuiUtil.panel(g, dx - 4, top - 2, width - 4, listBottom() + 2);
        if (selected == null) {
            g.drawCenteredString(font, "Выбери реплей", dx + dw / 2, top + 60, 0xFF808890);
            g.drawCenteredString(font, "Двойной клик - смотреть", dx + dw / 2, top + 74, 0xFF606870);
            return;
        }
        Item it = selected;
        int th = dw * 9 / 16;
        drawThumb(g, it, dx, top + 4, dw, th);
        int y = top + th + 10;
        if (!renaming) {
            g.drawString(font, font.plainSubstrByWidth("§l" + it.title, dw), dx, y, 0xFFFFFFFF, false);
        }
        y += 14;
        if (it.meta != null) {
            ReplayMeta m = it.meta;
            y = field(g, "Сервер", it.server, dx, y, dw);
            if (m.serverAddress != null && !m.serverAddress.isEmpty() && !m.serverAddress.equals(it.server)) y = field(g, "Адрес", m.serverAddress, dx, y, dw);
            y = field(g, "Дата", Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).format(FULL), dx, y, dw);
            y = field(g, "Длина", TimeFmt.format(m.durationMs) + "   •   " + TimeFmt.size(it.size), dx, y, dw);
            y = field(g, "Игрок", m.playerName + (m.dimension == null || m.dimension.isEmpty() ? "" : "   •   " + Recorder.dimName(m.dimension)), dx, y, dw);
            y = field(g, "Голос", m.hasVoice ? "есть (" + m.voicePacketCount + " пакетов)" : "нет", dx, y, dw);
            y = field(g, "Файл", it.path.getFileName().toString(), dx, y, dw);
            field(g, "Версия", "MC " + m.mcVersion + "  •  мод " + m.modVersion, dx, y, dw);
        } else {
            g.drawString(font, "§cНе открывается: " + it.error, dx, y, 0xFFFF7070, false);
        }
    }

    private int field(GuiGraphics g, String k, String v, int x, int y, int w) {
        g.drawString(font, k, x, y, 0xFF7E8894, false);
        g.drawString(font, font.plainSubstrByWidth(v == null ? "" : v, w - 48), x + 48, y, 0xFFD8DEE6, false);
        return y + 11;
    }

    // ------------------------------------------------------------------ ввод

    private Row rowAt(double my) {
        int y = listTop() - (int) scroll;
        for (Row r : rows) {
            int h = r.header != null ? HEADER_H : ROW_H;
            if (my >= y && my < y + h) return r;
            y += h;
        }
        return null;
    }

    private int rowY(Item it) {
        int y = listTop() - (int) scroll;
        for (Row r : rows) {
            if (r.item == it) return y;
            y += r.header != null ? HEADER_H : ROW_H;
        }
        return y;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        double mx = event.x(), my = event.y();
        if (mx >= listX1() && mx < listX2() && my >= listTop() && my < listBottom()) {
            Row r = rowAt(my);
            if (r != null && r.item != null) {
                Item it = r.item;
                int y = rowY(it);
                int sx = listX2() - 18;
                if (mx >= sx && my < y + 16) {
                    selected = it;
                    toggleFav();
                    return true;
                }
                if (doubleClick && it == selected) {
                    play();
                    return true;
                }
                if (selected != it && noteBox != null) saveNote();
                selected = it;
                renaming = false;
                if (renameBox != null) renameBox.visible = false;
                updateButtons();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (renaming && renameBox != null && renameBox.isFocused()) {
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
                applyRename();
                return true;
            }
            if (key == InputConstants.KEY_ESCAPE) {
                renaming = false;
                renameBox.visible = false;
                return true;
            }
        }
        if (noteBox != null && noteBox.isFocused() && (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)) {
            saveNote();
            rebuildRows();
            noteBox.setFocused(false);
            setFocused(null);
            return true;
        }
        boolean typing = getFocused() instanceof EditBox eb && eb.isFocused();
        if (!typing) {
            switch (key) {
                case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> {
                    play();
                    return true;
                }
                case InputConstants.KEY_DELETE -> {
                    delete();
                    return true;
                }
                case InputConstants.KEY_F2 -> {
                    startRename();
                    return true;
                }
                case InputConstants.KEY_F -> {
                    if (event.hasControlDown()) {
                        setFocused(search);
                        search.setFocused(true);
                        return true;
                    }
                }
                case InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
                    moveSelection(key == InputConstants.KEY_DOWN ? 1 : -1);
                    return true;
                }
                default -> {
                }
            }
        }
        return super.keyPressed(event);
    }

    private void moveSelection(int dir) {
        List<Item> items = rows.stream().filter(r -> r.item != null).map(Row::item).toList();
        if (items.isEmpty()) return;
        int i = selected == null ? -1 : items.indexOf(selected);
        i = Mth.clamp(i + dir, 0, items.size() - 1);
        selected = items.get(i);
        updateButtons();
        int y = rowY(selected);
        if (y < listTop()) scroll -= listTop() - y;
        else if (y + ROW_H > listBottom()) scroll += y + ROW_H - listBottom();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX < listX2()) {
            scroll -= scrollY * ROW_H;
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void removed() {
        saveNote();
        ReplayLibrary.releaseAllThumbs();
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
