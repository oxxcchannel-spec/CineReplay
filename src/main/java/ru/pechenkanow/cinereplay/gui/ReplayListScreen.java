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
import ru.pechenkanow.cinereplay.camera.CameraPath;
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
 * Библиотека реплеев: обложки, понятные названия (сервер + время), группировка по дням или серверам,
 * поиск, сортировка, фильтр, избранное, заметки, переименование, мультивыбор, корзина, очистка мусора.
 */
public class ReplayListScreen extends Screen {
    private static final int ROW_H = 42;
    private static final int HEADER_H = 16;
    private static final String[] SORTS = {"Сначала новые", "Сначала старые", "По серверу", "Самые длинные", "Самые большие", "По названию"};
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy, EEEE", Locale.of("ru"));
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    /** Реплеи короче этого считаются мусором при очистке. */
    private static final long SHORT_MS = 15_000;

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

    private record Row(String header, Item item) {
    }

    private static int sortMode = 0;
    private static String serverFilter = null;
    private static boolean favOnly = false;
    private static boolean trashView = false;
    private static String lastSearch = "";

    private final Screen parent;
    private final List<Item> all = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final List<String> servers = new ArrayList<>();
    /** Отмеченные (Ctrl/Shift + клик). */
    private final Set<Path> marked = new LinkedHashSet<>();
    private Item selected;
    private double scroll;
    private long totalSize;
    private int trashCount;
    private long trashSize;

    private EditBox search, noteBox, renameBox;
    private Button playBtn, resumeBtn, renameBtn, starBtn, deleteBtn;
    private boolean renaming;
    private long resumeAt;

    /** Строка состояния внизу (ошибка / подсказка). */
    private String status = "";
    private int statusColor = 0xFFFFFFFF;
    private long statusUntil;
    private List<Path> undoTrash = List.of();

    public ReplayListScreen(Screen parent) {
        super(Component.literal("Мои реплеи"));
        this.parent = parent;
    }

    // ------------------------------------------------------------------ данные

    private Path dir() {
        return trashView ? ReplayLibrary.trashDir() : ReplayFormat.replaysDir();
    }

    private static List<Path> listCrp(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(ReplayFormat.EXTENSION)).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private void reload() {
        all.clear();
        totalSize = 0;
        Set<String> srv = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Path p : listCrp(dir())) {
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
            it.server = it.meta == null ? "?" : ReplayLibrary.displayServer(p, it.meta);
            it.when = it.meta != null && it.meta.startedAt > 0 ? it.meta.startedAt : lastModified(p);
            it.day = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).toLocalDate();
            it.title = !it.info.title.isEmpty() ? it.info.title : autoTitle(it);
            srv.add(it.server);
            all.add(it);
        }
        if (!trashView) {
            List<Path> trash = listCrp(ReplayLibrary.trashDir());
            trashCount = trash.size();
            trashSize = 0;
            for (Path p : trash) {
                try {
                    trashSize += Files.size(p);
                } catch (Exception ignored) {
                }
            }
        }
        servers.clear();
        servers.addAll(srv);
        if (serverFilter != null && !servers.contains(serverFilter)) serverFilter = null;
        Set<Path> exist = new HashSet<>();
        for (Item it : all) exist.add(it.path);
        marked.retainAll(exist);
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

    private static String autoTitle(Item it) {
        String time = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).format(HM);
        return it.server + " — " + time;
    }

    private void rebuildRows() {
        rows.clear();
        String q = search == null ? lastSearch : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<Item> list = new ArrayList<>();
        for (Item it : all) {
            if (!trashView && favOnly && !it.info.favorite) continue;
            if (serverFilter != null && !serverFilter.equalsIgnoreCase(it.server)) continue;
            if (!q.isEmpty()) {
                String hay = (it.title + " " + it.server + " " + it.path.getFileName() + " " + it.info.note + " "
                        + (it.meta == null ? "" : it.meta.playerName + " " + it.meta.serverAddress)).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            list.add(it);
        }
        Comparator<Item> newest = Comparator.comparingLong((Item i) -> i.when).reversed();
        Comparator<Item> c = switch (sortMode) {
            case 1 -> Comparator.comparingLong(i -> i.when);
            case 2 -> Comparator.comparing((Item i) -> i.server, String.CASE_INSENSITIVE_ORDER).thenComparing(newest);
            case 3 -> Comparator.comparingLong((Item i) -> i.meta == null ? 0 : i.meta.durationMs).reversed();
            case 4 -> Comparator.comparingLong((Item i) -> i.size).reversed();
            case 5 -> Comparator.comparing((Item i) -> i.title, String.CASE_INSENSITIVE_ORDER);
            default -> newest;
        };
        boolean favFirst = !trashView && sortMode <= 1;
        list.sort(Comparator.comparing((Item i) -> favFirst && i.info.favorite ? 0 : 1).thenComparing(c));
        LocalDate lastDay = null;
        String lastServer = null;
        boolean favHeader = false;
        for (Item it : list) {
            if (sortMode <= 1) {
                if (favFirst && it.info.favorite && !favOnly) {
                    if (!favHeader) {
                        rows.add(new Row("★ Избранное", null));
                        favHeader = true;
                    }
                } else if (!it.day.equals(lastDay)) {
                    rows.add(new Row(dayTitle(it.day), null));
                    lastDay = it.day;
                }
            } else if (sortMode == 2 && !it.server.equalsIgnoreCase(lastServer)) {
                long n = list.stream().filter(o -> o.server.equalsIgnoreCase(it.server)).count();
                rows.add(new Row(it.server + "  §7(" + n + ")", null));
                lastServer = it.server;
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

    private List<Item> targets() {
        if (!marked.isEmpty()) return all.stream().filter(i -> marked.contains(i.path)).toList();
        return selected == null ? List.of() : List.of(selected);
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
        return height - 44;
    }

    private int detX() {
        return width - 228;
    }

    private Button btn(String text, int x, int y, int w, String tip, Button.OnPress press) {
        Button b = Button.builder(Component.literal(text), press).bounds(x, y, w, 20).build();
        if (tip != null) b.setTooltip(Tooltip.create(Component.literal(tip)));
        return addRenderableWidget(b);
    }

    @Override
    protected void init() {
        int x1 = listX1(), x2 = listX2();
        int fw = x2 - x1;
        int btnW = Math.max(60, Math.min(104, (fw - 150) / 3));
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
        btn(SORTS[sortMode], bx, 27, btnW, "Сортировка и группировка", b -> {
            sortMode = (sortMode + 1) % SORTS.length;
            b.setMessage(Component.literal(SORTS[sortMode]));
            rebuildRows();
        });
        btn(serverText(), bx + btnW + 4, 27, btnW, "Показать реплеи только с одного сервера (по кругу)", b -> {
            if (servers.isEmpty()) return;
            int i = serverFilter == null ? -1 : servers.indexOf(serverFilter);
            serverFilter = i + 1 >= servers.size() ? null : servers.get(i + 1);
            b.setMessage(Component.literal(serverText()));
            scroll = 0;
            rebuildRows();
        });
        if (trashView) {
            btn("← К реплеям", bx + (btnW + 4) * 2, 27, btnW, null, b -> switchTrash(false));
        } else {
            btn(favText(), bx + (btnW + 4) * 2, 27, btnW, "Только избранные", b -> {
                favOnly = !favOnly;
                b.setMessage(Component.literal(favText()));
                scroll = 0;
                rebuildRows();
            });
        }

        // Нижняя панель
        int by = height - 24;
        int x = 8;
        btn("Папка", x, by, 56, "Открыть папку с реплеями", b -> Util.getPlatform().openPath(dir()));
        x += 60;
        if (!trashView) {
            btn("🗑 Корзина", x, by, 78, "Удалённые реплеи. Можно вернуть; старше 30 дней удаляются сами", b -> switchTrash(true));
            x += 82;
            btn("🧹 Очистка", x, by, 74, "Найти короткие (меньше 15 с) и повреждённые реплеи и убрать их в корзину", b -> cleanup());
            x += 78;
        } else {
            btn("Очистить корзину", x, by, 110, "Удалить всё из корзины навсегда", b -> emptyTrash());
            x += 114;
        }
        btn("Настройки", x, by, 70, null, b -> minecraft.setScreen(new CineConfigScreen(this)));
        btn(Component.translatable("gui.back").getString(), width - 78, by, 70, null, b -> onClose());

        if (details()) {
            int dx = detX(), dw = 220;
            int y = listTop() + 132 + 104;
            noteBox = new EditBox(font, dx, y, dw, 18, Component.literal("note"));
            noteBox.setMaxLength(200);
            noteBox.setHint(Component.literal("Заметка (Enter - сохранить)"));
            addRenderableWidget(noteBox);
            y += 24;
            int hw = (dw - 4) / 2;
            if (trashView) {
                playBtn = btn("↩ Вернуть из корзины", dx, y, dw, null, b -> restore());
                y += 24;
                deleteBtn = btn("Удалить навсегда", dx, y, dw, "Delete", b -> deleteForever());
            } else {
                playBtn = btn("▶  Смотреть", dx, y, dw - 84, "Enter или двойной клик", b -> play());
                resumeBtn = btn("Продолжить", dx + dw - 80, y, 80, null, b -> {
                    if (selected != null && selected.meta != null) ReplayHandler.start(selected.path, resumeAt);
                });
                y += 24;
                renameBtn = btn("Переименовать", dx, y, hw, "Название в списке и имя файла (F2)", b -> startRename());
                starBtn = btn("☆ В избранное", dx + hw + 4, y, hw, null, b -> toggleFav());
                y += 24;
                deleteBtn = btn("В корзину", dx, y, hw, "Delete. Навсегда - Shift+Delete", b -> trashSelected());
                btn("Убрать обложку", dx + hw + 4, y, hw, "Вернуть обложку из записи. Свою обложку можно сделать в реплее клавишей N", b -> {
                    if (selected == null) return;
                    try {
                        Files.deleteIfExists(ReplayLibrary.thumbPath(selected.path));
                    } catch (Exception ignored) {
                    }
                    ReplayLibrary.releaseThumb(selected.path);
                });
            }
            renameBox = new EditBox(font, dx, listTop() + 132 + 104 - 24, dw, 18, Component.literal("rename"));
            renameBox.setMaxLength(90);
            renameBox.visible = false;
            addRenderableWidget(renameBox);
        } else {
            int bw = 80;
            int cx = width / 2 - (bw * 2 + 4) / 2;
            int y = height - 46;
            if (trashView) {
                playBtn = btn("↩ Вернуть", cx, y, bw, null, b -> restore());
                deleteBtn = btn("Удалить", cx + bw + 4, y, bw, null, b -> deleteForever());
            } else {
                playBtn = btn("▶ Смотреть", cx, y, bw, null, b -> play());
                deleteBtn = btn("В корзину", cx + bw + 4, y, bw, null, b -> trashSelected());
            }
        }
        reload();
        updateButtons();
        if (!trashView) {
            ReplayLibrary.purgeTrash(30);
            ReplayLibrary.startScan(all.stream().map(i -> i.path).toList());
        }
    }

    private void switchTrash(boolean on) {
        trashView = on;
        selected = null;
        marked.clear();
        scroll = 0;
        serverFilter = null;
        rebuildWidgets();
    }

    private String serverText() {
        String s = serverFilter == null ? "Все серверы" : serverFilter;
        return font == null ? s : font.plainSubstrByWidth(s, 92);
    }

    private static String favText() {
        return favOnly ? "★ Избранные" : "☆ Все";
    }

    private void updateButtons() {
        boolean has = selected != null || !marked.isEmpty();
        boolean one = selected != null && marked.size() <= 1;
        if (playBtn != null) playBtn.active = trashView ? has : one && selected.meta != null && !ReplayHandler.isActive();
        if (renameBtn != null) renameBtn.active = one;
        if (deleteBtn != null) {
            deleteBtn.active = has;
            if (!trashView) deleteBtn.setMessage(Component.literal(marked.size() > 1 ? "В корзину (" + marked.size() + ")" : "В корзину"));
        }
        if (starBtn != null) {
            starBtn.active = has;
            boolean fav = selected != null && selected.info.favorite;
            starBtn.setMessage(Component.literal(fav ? "★ Избранное" : "☆ В избранное"));
        }
        if (resumeBtn != null) {
            resumeAt = 0;
            if (one) {
                try {
                    resumeAt = CameraPath.load(selected.path).lastViewMs;
                } catch (Throwable ignored) {
                }
            }
            resumeBtn.active = one && selected.meta != null && resumeAt > 5000 && !ReplayHandler.isActive();
            resumeBtn.setTooltip(Tooltip.create(Component.literal(resumeAt > 5000
                    ? "Открыть с места, где остановился: " + TimeFmt.format(resumeAt) : "Ещё не смотрел")));
        }
        if (noteBox != null) {
            noteBox.active = one;
            noteBox.setValue(one ? selected.info.note : "");
        }
        if (renameBox != null && !one) {
            renaming = false;
            renameBox.visible = false;
        }
    }

    private void setStatus(String text, int color) {
        status = text;
        statusColor = color;
        statusUntil = System.currentTimeMillis() + 7000;
    }

    // ------------------------------------------------------------------ действия

    private void play() {
        if (trashView) {
            restore();
            return;
        }
        if (selected == null || selected.meta == null || marked.size() > 1) return;
        ReplayHandler.start(selected.path);
    }

    private void toggleFav() {
        List<Item> t = targets();
        if (t.isEmpty()) return;
        boolean to = !t.get(0).info.favorite;
        for (Item it : t) {
            it.info.favorite = to;
            ReplayLibrary.saveInfo(it.path, it.info);
        }
        rebuildRows();
        updateButtons();
    }

    private void saveNote() {
        if (selected == null || noteBox == null || !noteBox.active) return;
        String n = noteBox.getValue().trim();
        if (n.equals(selected.info.note)) return;
        selected.info.note = n;
        ReplayLibrary.saveInfo(selected.path, selected.info);
    }

    private void startRename() {
        if (selected == null || renameBox == null || trashView) return;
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
        String date = Instant.ofEpochMilli(selected.when).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm"));
        try {
            p = ReplayLibrary.renameFile(selected.path, date + "_" + t);
        } catch (Exception e) {
            setStatus("Имя файла не изменено: " + e.getMessage() + " (название в списке сохранено)", 0xFFFFC060);
        }
        ReplayLibrary.saveInfo(p, info);
        selected.path = p;
        reload();
        updateButtons();
    }

    /** В корзину (без подтверждения - можно отменить Ctrl+Z или вернуть из корзины). */
    private void trashSelected() {
        List<Item> t = targets();
        if (t.isEmpty()) return;
        List<Path> moved = new ArrayList<>();
        String fail = null;
        for (Item it : t) {
            try {
                moved.add(ReplayLibrary.moveToTrash(it.path));
            } catch (Exception e) {
                fail = it.title + ": " + e.getMessage();
            }
        }
        selected = null;
        marked.clear();
        reload();
        updateButtons();
        undoTrash = moved;
        if (fail != null) setStatus("Не удалось удалить " + fail, 0xFFFF6060);
        else setStatus("Перемещено в корзину: " + moved.size() + ".  Ctrl+Z - вернуть", 0xFF9FE79F);
    }

    private void undo() {
        if (undoTrash.isEmpty()) return;
        int n = 0;
        for (Path p : undoTrash) {
            try {
                ReplayLibrary.restoreFromTrash(p);
                n++;
            } catch (Exception ignored) {
            }
        }
        undoTrash = List.of();
        reload();
        setStatus("Возвращено: " + n, 0xFF9FE79F);
    }

    private void restore() {
        List<Item> t = targets();
        int n = 0;
        for (Item it : t) {
            try {
                ReplayLibrary.restoreFromTrash(it.path);
                n++;
            } catch (Exception e) {
                setStatus("Не удалось вернуть: " + e.getMessage(), 0xFFFF6060);
            }
        }
        selected = null;
        marked.clear();
        reload();
        updateButtons();
        if (n > 0) setStatus("Возвращено реплеев: " + n, 0xFF9FE79F);
    }

    private void deleteForever() {
        List<Item> t = targets();
        if (t.isEmpty()) return;
        long size = t.stream().mapToLong(i -> i.size).sum();
        minecraft.setScreen(new ConfirmScreen(ok -> {
            if (ok) {
                String fail = null;
                for (Item it : t) {
                    try {
                        ReplayLibrary.delete(it.path);
                    } catch (Exception e) {
                        fail = e.getMessage();
                    }
                }
                selected = null;
                marked.clear();
                if (fail != null) setStatus("Не удалось удалить: " + fail, 0xFFFF6060);
                else setStatus("Удалено навсегда: " + t.size() + " (" + TimeFmt.size(size) + ")", 0xFF9FE79F);
            }
            minecraft.setScreen(this);
        }, Component.literal("Удалить навсегда?"),
                Component.literal(t.size() == 1 ? t.get(0).title + "  (" + TimeFmt.size(size) + ")" : t.size() + " реплеев, " + TimeFmt.size(size))));
    }

    private void emptyTrash() {
        if (all.isEmpty()) return;
        long size = totalSize;
        int count = all.size();
        minecraft.setScreen(new ConfirmScreen(ok -> {
            if (ok) {
                int n = ReplayLibrary.purgeTrash(0);
                setStatus("Корзина очищена: " + n + " (" + TimeFmt.size(size) + ")", 0xFF9FE79F);
            }
            minecraft.setScreen(this);
        }, Component.literal("Очистить корзину?"), Component.literal(count + " реплеев, " + TimeFmt.size(size) + " - навсегда")));
    }

    /** Очистка: короткие и повреждённые реплеи - в корзину. */
    private void cleanup() {
        List<Item> junk = all.stream().filter(i -> !i.info.favorite
                && (i.meta == null || i.meta.durationMs < SHORT_MS)).toList();
        if (junk.isEmpty()) {
            setStatus("Мусора нет: коротких и повреждённых реплеев не найдено", 0xFF9FE79F);
            return;
        }
        long size = junk.stream().mapToLong(i -> i.size).sum();
        minecraft.setScreen(new ConfirmScreen(ok -> {
            if (ok) {
                marked.clear();
                for (Item it : junk) marked.add(it.path);
                selected = null;
            }
            minecraft.setScreen(this);
            if (ok) trashSelected();
        }, Component.literal("Убрать в корзину " + junk.size() + " реплеев?"),
                Component.literal("Короче 15 секунд или повреждённые, всего " + TimeFmt.size(size) + ". Избранные не трогаются. Вернуть можно из корзины.")));
    }

    // ------------------------------------------------------------------ отрисовка

    private int contentHeight() {
        int h = 0;
        for (Row r : rows) h += r.header != null ? HEADER_H : ROW_H;
        return h;
    }

    @Override
    public void tick() {
        if (ReplayLibrary.consumeChanged()) {
            reload();
            updateButtons();
            setStatus("Серверы старых реплеев распознаны, файлы переименованы", 0xFF9FE79F);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        String head = trashView ? "§l🗑 Корзина" : "§lМои реплеи";
        g.drawString(font, head, 8, 10, 0xFFFFFFFF, true);
        String stats = all.size() + " шт.  •  " + TimeFmt.size(totalSize);
        if (!trashView && trashCount > 0) stats += "   §8(в корзине " + trashCount + ", " + TimeFmt.size(trashSize) + ")";
        if (!marked.isEmpty()) stats += "   §bвыбрано: " + marked.size();
        if (ReplayLibrary.isScanning()) stats += "   §eраспознаю серверы старых реплеев " + ReplayLibrary.scanProgress() + "…";
        g.drawString(font, stats, 8 + font.width(head) + 10, 10, 0xFF9AA4B0, false);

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
            String msg = trashView ? "Корзина пуста" : all.isEmpty() ? "Реплеев пока нет. Зайди на сервер - запись начнётся сама (или F9)." : "Ничего не найдено";
            g.drawCenteredString(font, msg, (x1 + x2) / 2, top + 24, 0xFF909090);
        }
        if (details()) drawDetails(g);
        if (!status.isEmpty() && System.currentTimeMillis() < statusUntil) {
            g.drawString(font, font.plainSubstrByWidth(status, width - 20), 10, height - 38, statusColor, true);
        } else if (!trashView) {
            g.drawString(font, "Ctrl+клик - выбрать несколько, Shift+клик - диапазон, Ctrl+A - все, Delete - в корзину",
                    10, height - 38, 0xFF5A6068, false);
        }
    }

    private void drawHeader(GuiGraphics g, String text, int x1, int y, int x2) {
        g.drawString(font, text, x1 + 6, y + 5, 0xFFFFD27A, false);
        int tx = x1 + 12 + font.width(text);
        g.fill(tx, y + 9, x2 - 6, y + 10, 0x30FFFFFF);
    }

    private void drawItem(GuiGraphics g, Item it, int x1, int y, int x2, int mx, int my, int top, int bottom) {
        boolean hover = mx >= x1 && mx < x2 && my >= y && my < y + ROW_H && my >= top && my < bottom;
        boolean isMarked = marked.contains(it.path);
        if (it == selected && !isMarked) g.fill(x1, y, x2, y + ROW_H - 2, 0xA0234A78);
        else if (isMarked) g.fill(x1, y, x2, y + ROW_H - 2, 0x803A5A3A);
        else if (hover) g.fill(x1, y, x2, y + ROW_H - 2, 0x28FFFFFF);
        if (isMarked) g.fill(x1, y, x1 + 2, y + ROW_H - 2, 0xFF7FD07F);
        int tw = 64, th = 36;
        int tx = x1 + 4, ty = y + 2;
        drawThumb(g, it, tx, ty, tw, th);
        if (it.meta != null) {
            String dur = TimeFmt.format(it.meta.durationMs);
            int dw = font.width(dur);
            g.fill(tx + tw - dw - 3, ty + th - 10, tx + tw, ty + th, 0xC0000000);
            g.drawString(font, dur, tx + tw - dw - 1, ty + th - 9, 0xFFFFFFFF, false);
        }
        int textX = tx + tw + 8;
        int starW = 14;
        int maxW = x2 - textX - starW - 8;
        g.drawString(font, font.plainSubstrByWidth(it.title, maxW), textX, y + 4, it.meta == null ? 0xFFFF7070 : 0xFFFFFFFF, false);
        String line2;
        if (it.meta == null) {
            line2 = "§cфайл повреждён: " + it.error;
        } else {
            String t = Instant.ofEpochMilli(it.when).atZone(ZoneId.systemDefault()).format(sortMode <= 1 ? HM : FULL);
            String srvColor = it.server.equals("неизвестный сервер") || it.server.equals("сервер…") ? "§8" : "§b";
            line2 = srvColor + it.server + "§7  •  " + t + "  •  " + TimeFmt.size(it.size);
        }
        g.drawString(font, font.plainSubstrByWidth(line2, maxW), textX, y + 15, 0xFFB8C0CC, false);
        StringBuilder l3 = new StringBuilder();
        if (it.meta != null) {
            if (it.meta.playerName != null && !it.meta.playerName.isEmpty()) l3.append(it.meta.playerName);
            if (it.meta.hasVoice) l3.append("  •  §aголос§7");
            if (!it.meta.markers.isEmpty()) l3.append("  •  меток: ").append(it.meta.markers.size());
            if (it.meta.durationMs < SHORT_MS) l3.append("  •  §6очень короткий§7");
        }
        if (it.path.getFileName().toString().contains("_recovered")) l3.append("  •  §6восстановлен после вылета§7");
        if (trashView && it.info.trashedAt > 0) {
            long days = 30 - (System.currentTimeMillis() - it.info.trashedAt) / 86_400_000L;
            l3.append("  •  §cудалится через ").append(Math.max(0, days)).append(" дн.§7");
        }
        if (!it.info.note.isEmpty()) l3.append("  •  ✎ ").append(it.info.note);
        g.drawString(font, font.plainSubstrByWidth(l3.toString(), maxW), textX, y + 26, 0xFF7E8894, false);
        if (!trashView) {
            int sx = x2 - starW - 4;
            boolean sh = mx >= sx && mx < sx + starW && my >= y + 2 && my < y + 16;
            g.drawString(font, it.info.favorite ? "★" : "☆", sx + 3, y + 5, it.info.favorite ? 0xFFFFD04A : (sh ? 0xFFFFFFFF : 0x60FFFFFF), false);
        }
    }

    private void drawThumb(GuiGraphics g, Item it, int x, int y, int w, int h) {
        Identifier tex = ReplayLibrary.thumbTexture(it.path);
        if (tex != null) {
            g.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0, 0, w, h, ReplayLibrary.THUMB_W, ReplayLibrary.THUMB_H,
                    ReplayLibrary.THUMB_W, ReplayLibrary.THUMB_H);
        } else {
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
        if (marked.size() > 1) {
            List<Item> t = targets();
            long size = t.stream().mapToLong(i -> i.size).sum();
            long dur = t.stream().mapToLong(i -> i.meta == null ? 0 : i.meta.durationMs).sum();
            g.drawCenteredString(font, "§lВыбрано: " + marked.size(), dx + dw / 2, top + 40, 0xFFFFFFFF);
            g.drawCenteredString(font, TimeFmt.size(size) + "  •  " + TimeFmt.format(dur), dx + dw / 2, top + 54, 0xFFB0B8C0);
            g.drawCenteredString(font, "Кнопки ниже - для всех выбранных", dx + dw / 2, top + 72, 0xFF707880);
            return;
        }
        if (selected == null) {
            g.drawCenteredString(font, "Выбери реплей", dx + dw / 2, top + 60, 0xFF808890);
            g.drawCenteredString(font, "Двойной клик - смотреть", dx + dw / 2, top + 74, 0xFF606870);
            return;
        }
        Item it = selected;
        int th = dw * 9 / 16;
        drawThumb(g, it, dx, top + 4, dw, th);
        int y = top + th + 10;
        if (!renaming) g.drawString(font, font.plainSubstrByWidth("§l" + it.title, dw), dx, y, 0xFFFFFFFF, false);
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

    private List<Item> visibleItems() {
        return rows.stream().filter(r -> r.item != null).map(Row::item).toList();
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
                if (!trashView && mx >= sx && my < y + 16) {
                    it.info.favorite = !it.info.favorite;
                    ReplayLibrary.saveInfo(it.path, it.info);
                    rebuildRows();
                    updateButtons();
                    return true;
                }
                if (event.hasControlDown()) {
                    if (selected != null && marked.isEmpty()) marked.add(selected.path);
                    if (!marked.remove(it.path)) marked.add(it.path);
                    selected = it;
                    updateButtons();
                    return true;
                }
                if (event.hasShiftDown() && selected != null) {
                    List<Item> vis = visibleItems();
                    int a = vis.indexOf(selected), b = vis.indexOf(it);
                    if (a >= 0 && b >= 0) {
                        marked.clear();
                        for (int i = Math.min(a, b); i <= Math.max(a, b); i++) marked.add(vis.get(i).path);
                        updateButtons();
                        return true;
                    }
                }
                if (doubleClick && it == selected && marked.isEmpty()) {
                    play();
                    return true;
                }
                if (selected != it) saveNote();
                marked.clear();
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
                    if (trashView || event.hasShiftDown()) deleteForever();
                    else trashSelected();
                    return true;
                }
                case InputConstants.KEY_F2 -> {
                    startRename();
                    return true;
                }
                case InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
                    moveSelection(key == InputConstants.KEY_DOWN ? 1 : -1);
                    return true;
                }
                default -> {
                }
            }
            if (event.hasControlDown()) {
                if (key == InputConstants.KEY_F) {
                    setFocused(search);
                    search.setFocused(true);
                    return true;
                }
                if (key == InputConstants.KEY_A) {
                    marked.clear();
                    for (Item it : visibleItems()) marked.add(it.path);
                    updateButtons();
                    return true;
                }
                if (key == InputConstants.KEY_Z) {
                    undo();
                    return true;
                }
            }
        }
        return super.keyPressed(event);
    }

    private void moveSelection(int dir) {
        List<Item> items = visibleItems();
        if (items.isEmpty()) return;
        int i = selected == null ? -1 : items.indexOf(selected);
        i = Mth.clamp(i + dir, 0, items.size() - 1);
        saveNote();
        marked.clear();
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
        trashView = false;
        minecraft.setScreen(parent);
    }
}
