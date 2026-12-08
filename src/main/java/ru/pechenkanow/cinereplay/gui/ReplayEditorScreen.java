package ru.pechenkanow.cinereplay.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.camera.CameraPath;
import ru.pechenkanow.cinereplay.camera.ReplayCamera;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;
import ru.pechenkanow.cinereplay.util.TimeFmt;

import java.util.ArrayList;
import java.util.List;

/**
 * Редактор реплея (в духе Flashback): таймлайн с масштабом, перетаскиваемые кадры,
 * панель камеры с ползунками, управление камерой правой кнопкой мыши прямо в редакторе.
 */
public class ReplayEditorScreen extends Screen {
    private static final int PANEL_H = 112;
    private static final int LABEL_W = 36;
    private static final int CAM_PANEL_W = 150;
    private static boolean cameraPanelOpen = true;
    // Видимый отрезок таймлайна (сохраняется между открытиями)
    private static long viewStart = 0, viewEnd = -1;
    private static int panelScroll = 0;

    private Button playBtn, speedLabel, pathBtn, modeBtn, targetBtn, smoothMouseBtn, pathVisBtn;
    private final List<CineSlider> sliders = new ArrayList<>();

    // Перетаскивания
    private enum Drag {NONE, SCRUB, KEYFRAME, PAN, SCROLLBAR, CAMERA, SPEEDKEY}

    private Drag drag = Drag.NONE;
    private long scrubTime;
    private long lastLiveSeek;
    private long lastLiveSeekAt;
    private CameraKeyframe dragKf;
    private CameraPath.SpeedKey dragSpeed;
    private CameraPath.SpeedKey selectedSpeed;
    private long dragKfOrigTime;
    private double panAnchorX;
    private long panAnchorStart;
    private boolean cameraControl;

    // Контекстное меню
    private record MenuItem(String text, Runnable action) {
    }

    private List<MenuItem> menu;
    private int menuX, menuY;

    public ReplayEditorScreen() {
        super(Component.translatable("cinereplay.editor.title"));
    }

    /** Камера слушается клавиш, пока зажата ПКМ по миру. */
    public boolean allowsCameraInput() {
        return cameraControl;
    }

    private ReplayHandler h() {
        return ReplayHandler.get();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ раскладка

    private int panelTop() {
        return height - PANEL_H;
    }

    private int tlX1() {
        return 6 + LABEL_W;
    }

    private int tlX2() {
        return width - 6;
    }

    private int rulerY() {
        return panelTop() + 33;
    }

    private int camTrackY() {
        return rulerY() + 11;
    }

    private int speedTrackY() {
        return camTrackY() + 15;
    }

    private int marksTrackY() {
        return speedTrackY() + 15;
    }

    private int scrollbarY() {
        return marksTrackY() + 13;
    }

    private boolean inTimeline(double mx, double my) {
        return mx >= tlX1() - 3 && mx <= tlX2() + 3 && my >= rulerY() && my < scrollbarY();
    }

    private boolean inCamPanel(double mx, double my) {
        return cameraPanelOpen && mx >= width - CAM_PANEL_W - 6 && my < panelTop() - 2;
    }

    private void fixView() {
        ReplayHandler h = h();
        long dur = Math.max(1000, h.duration());
        if (viewEnd < 0 || viewEnd > dur * 2) {
            viewStart = 0;
            viewEnd = dur;
        }
        long span = Math.max(500, viewEnd - viewStart);
        span = Math.min(span, dur);
        if (viewStart < 0) viewStart = 0;
        if (viewStart + span > dur) viewStart = Math.max(0, dur - span);
        viewEnd = viewStart + span;
    }

    private int xOf(long t) {
        return tlX1() + (int) Math.round((tlX2() - tlX1()) * ((t - viewStart) / (double) (viewEnd - viewStart)));
    }

    private long timeAt(double mx) {
        double f = (mx - tlX1()) / (double) Math.max(1, tlX2() - tlX1());
        long t = viewStart + Math.round(f * (viewEnd - viewStart));
        return Math.max(0, Math.min(t, h().duration()));
    }

    // ------------------------------------------------------------------ виджеты

    @Override
    protected void init() {
        ReplayHandler h = h();
        if (h == null) {
            onClose();
            return;
        }
        fixView();
        sliders.clear();
        labelUpdaters.clear();
        modeBtn = targetBtn = smoothMouseBtn = pathVisBtn = null;
        int y = panelTop() + 13;
        int x = 6;
        addRenderableWidget(small("|◀", x, y, 18, "В начало", b -> h.seek(0)));
        addRenderableWidget(small("-5", x += 19, y, 20, "Назад 5 сек (Shift+←)", b -> h.seek(h.time() - 5000)));
        playBtn = addRenderableWidget(small("▶", x += 21, y, 22, "Пауза / воспроизведение (Пробел)", b -> h.togglePause()));
        addRenderableWidget(small("+5", x += 23, y, 20, "Вперёд 5 сек (Shift+→)", b -> h.seek(h.time() + 5000)));
        addRenderableWidget(small("▶|", x += 21, y, 18, "В конец", b -> h.seek(h.duration())));
        x += 24;
        addRenderableWidget(small("−", x, y, 14, "Медленнее", b -> h.setSpeed(prevSpeed(h.speed()))));
        speedLabel = addRenderableWidget(small("1.00x", x += 15, y, 36, "Сбросить скорость на 1x", b -> h.setSpeed(1f)));
        addRenderableWidget(small("+", x += 37, y, 14, "Быстрее", b -> h.setSpeed(nextSpeed(h.speed()))));
        x += 20;
        if (width >= 470) {
            addRenderableWidget(small("◀◆", x, y, 22, "К предыдущей метке (,)", b -> jumpMarker(-1)));
            addRenderableWidget(small("◆▶", x += 23, y, 22, "К следующей метке (.)", b -> jumpMarker(1)));
        }
        if (width >= 620) {
            addRenderableWidget(small("Метки", x += 24, y, 36, "Список всех меток", b -> minecraft.setScreen(new MarkersScreen(this))));
            addRenderableWidget(small("Игроки", x += 37, y, 40, "Список игроков: смотреть глазами, следить, скрыть (G)",
                    b -> minecraft.setScreen(new PlayersScreen(this))));
        }

        int rx = width - 6;
        addRenderableWidget(small("Выход", rx -= 38, y, 38, "Выйти из реплея", b -> h.exit()));
        addRenderableWidget(small("Панель", rx -= 46, y, 44, "Показать/скрыть правую панель (камера, мир, вид)", b -> {
            cameraPanelOpen = !cameraPanelOpen;
            rebuildWidgets();
        }));
        addRenderableWidget(small("Рендер", rx -= 44, y, 42, "Записать видео", b -> minecraft.setScreen(new RenderSettingsScreen(this))));
        pathBtn = addRenderableWidget(small("▶ Путь", rx -= 46, y, 44, "Проиграть траекторию камеры (L)", b -> {
            h.togglePathPlayback();
        }));
        addRenderableWidget(small("◆−", rx -= 24, y, 22, "Удалить выбранный кадр (Delete)", b -> removeSelected()));
        addRenderableWidget(small("◆+", rx -= 24, y, 22, "Добавить кадр камеры в текущий момент (K)", b -> addKeyframeAt(h.time())));

        if (cameraPanelOpen) buildCameraPanel(h);
        updateLabels();
    }

    private Button small(String text, int x, int y, int w, String tip, Button.OnPress press) {
        Button b = Button.builder(Component.literal(text), press).bounds(x, y, w, 16).build();
        if (tip != null) b.setTooltip(Tooltip.create(Component.literal(tip)));
        return b;
    }

    private static int panelTab = 0;
    private static final String[] TABS = {"Камера", "Мир", "Вид"};
    private final List<Runnable> labelUpdaters = new ArrayList<>();

    private void buildCameraPanel(ReplayHandler h) {
        int px = width - CAM_PANEL_W - 2;
        int w = CAM_PANEL_W - 8;
        int tw = (w - 4) / 3;
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            Button b = addRenderableWidget(small(TABS[i], px + i * (tw + 2), 7, tw, null, bb -> {
                panelTab = idx;
                panelScroll = 0;
                rebuildWidgets();
            }));
            b.active = panelTab != i;
        }
        int firstChild = children().size();
        int y = 28 - panelScroll;
        int step = 16;
        y = switch (panelTab) {
            case 1 -> buildWorldTab(h, px, w, y, step);
            case 2 -> buildViewTab(h, px, w, y, step);
            default -> buildCameraTab(h, px, w, y, step);
        };
        // Прокрутка панели, если не влезает
        int bottom = panelTop() - 6;
        var kids = children();
        for (int i = firstChild; i < kids.size(); i++) {
            if (kids.get(i) instanceof net.minecraft.client.gui.components.AbstractWidget aw) {
                if (aw.getY() < 26 || aw.getY() + aw.getHeight() > bottom) aw.visible = false;
            }
        }
        panelMaxScroll = Math.max(0, y - bottom + panelScroll);
    }

    /** Кнопка-переключатель с живой подписью. */
    private Button toggleBtn(int x, int y, int w, String tip, java.util.function.Supplier<String> label, Runnable action) {
        Button b = addRenderableWidget(small(label.get(), x, y, w, tip, bb -> {
            action.run();
            ReplayHandler hh = h();
            if (hh != null) hh.path().save(hh.file().path());
        }));
        labelUpdaters.add(() -> b.setMessage(Component.literal(label.get())));
        return b;
    }

    private static String on(boolean v) {
        return v ? "§aвкл" : "§7выкл";
    }

    /** Вкладка "Мир": время суток, погода, яркость, скрытие. */
    private int buildWorldTab(ReplayHandler h, int px, int w, int y, int step) {
        var env = h.path().env;
        int half = (w - 2) / 2;
        int q = (w - 6) / 4;
        addRenderableWidget(small("👥 Игроки…", px, y, w, "Список игроков: глазами, облёт, слежка, скрыть по одному (G)",
                b -> minecraft.setScreen(new PlayersScreen(this))));
        y += step + 4;
        toggleBtn(px, y, w, "Своё время суток вместо записанного",
                () -> "Время: " + (env.timeOverride ? "§eсвоё" : "как в записи"), () -> {
                    if (!env.timeOverride && minecraft.level != null) env.dayTime = minecraft.level.getDayTime() % 24000;
                    env.timeOverride = !env.timeOverride;
                });
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 0, 23999, false,
                () -> env.dayTime, v -> {
            env.dayTime = (long) v;
            env.timeOverride = true;
        }, v -> "Время суток: " + ru.pechenkanow.cinereplay.replay.ReplayEnvironment.clock((long) v))));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, -1200, 1200, false,
                () -> env.timeSpeed, v -> env.timeSpeed = (float) (Math.abs(v) < 8 ? 0 : v),
                v -> Math.abs(v) < 8 ? "Ход времени: стоит" : String.format("Ход времени: %+.0f т/с (норма 20)", v))));
        y += step;
        String[] names = {"Утро", "День", "Закат", "Ночь"};
        long[] times = {0, 6000, 12500, 18000};
        for (int i = 0; i < 4; i++) {
            final long tt = times[i];
            addRenderableWidget(small(names[i], px + i * (q + 2), y, q, null, b -> {
                env.dayTime = tt;
                env.timeOverride = true;
                sliders.forEach(CineSlider::refresh);
                h.path().save(h.file().path());
            }));
        }
        toggleBtn(px, y += step, w, "Погода в реплее",
                () -> "Погода: " + ru.pechenkanow.cinereplay.replay.ReplayEnvironment.WEATHER[env.weather],
                () -> env.weather = (env.weather + 1) % ru.pechenkanow.cinereplay.replay.ReplayEnvironment.WEATHER.length);
        toggleBtn(px, y += step, w, "Видно как днём, даже в пещерах и ночью",
                () -> "Ночное зрение: " + on(env.nightVision), () -> env.nightVision = !env.nightVision);
        toggleBtn(px, y += step, w, "Убрать туман дальности (видно дальше)",
                () -> "Без тумана: " + on(env.noFog), () -> env.noFog = !env.noFog);
        toggleBtn(px, y += step, w, "Скрыть ники над головами",
                () -> "Скрыть ники: " + on(env.hideNametags), () -> env.hideNametags = !env.hideNametags);
        toggleBtn(px, y += step, w, "Скрыть игрока, который записывал",
                () -> "Скрыть себя: " + on(env.hideRecordedPlayer), () -> env.hideRecordedPlayer = !env.hideRecordedPlayer);
        toggleBtn(px, y += step, w, "Скрыть остальных игроков",
                () -> "Скрыть игроков: " + on(env.hideOtherPlayers), () -> env.hideOtherPlayers = !env.hideOtherPlayers);
        toggleBtn(px, y += step, w, "Скрыть мобов, предметы и прочие сущности",
                () -> "Скрыть сущности: " + on(env.hideEntities), () -> env.hideEntities = !env.hideEntities);
        toggleBtn(px, y += step, w, "Не показывать частицы (дым, взрывы, зелья)",
                () -> "Скрыть частицы: " + on(env.hideParticles), () -> env.hideParticles = !env.hideParticles);
        addRenderableWidget(small("Сбросить мир", px, y += step, w, "Вернуть всё как в записи", b -> {
            h.path().env.restore(minecraft);
            h.path().env = new ru.pechenkanow.cinereplay.replay.ReplayEnvironment();
            h.path().save(h.file().path());
            rebuildWidgets();
        }));
        return y + step;
    }

    /** Вкладка "Вид": направляющие, закладки, In/Out, скриншот. */
    private int buildViewTab(ReplayHandler h, int px, int w, int y, int step) {
        var env = h.path().env;
        CameraPath path = h.path();
        int half = (w - 2) / 2;
        int third = (w - 4) / 3;
        toggleBtn(px, y, half, "Сетка третей для композиции", () -> "Трети: " + on(env.guideThirds), () -> env.guideThirds = !env.guideThirds);
        toggleBtn(px + half + 2, y, half, "Перекрестие в центре кадра", () -> "Центр: " + on(env.guideCenter), () -> env.guideCenter = !env.guideCenter);
        toggleBtn(px, y += step, w, "Рамка безопасной зоны (90%) - туда не обрежут титры/края",
                () -> "Безопасная зона: " + on(env.guideSafeArea), () -> env.guideSafeArea = !env.guideSafeArea);
        toggleBtn(px, y += step, w, "Каше - как будет выглядеть кадр после обрезки (в видео не попадает)",
                () -> "Каше: " + ru.pechenkanow.cinereplay.replay.ReplayEnvironment.LETTERBOX[env.letterbox],
                () -> env.letterbox = (env.letterbox + 1) % ru.pechenkanow.cinereplay.replay.ReplayEnvironment.LETTERBOX.length);
        addRenderableWidget(small("📷 Скриншот", px, y += step, half, "Без интерфейса, в папку screenshots (клавиша P)", b -> {
            onClose();
            h.requestScreenshot();
        }));
        addRenderableWidget(small("🖼 Обложка", px + half + 2, y, half, "Сделать текущий кадр обложкой реплея в списке (клавиша N)", b -> {
            onClose();
            h.requestCover();
        }));
        addRenderableWidget(small("Метки…", px, y += step, w, "Список всех меток реплея", b -> minecraft.setScreen(new MarkersScreen(this))));
        // In / Out
        y += step + 4;
        addRenderableWidget(small("[ In", px, y, third, "Начало отрезка = сейчас (клавиша I)", b -> setIn()));
        addRenderableWidget(small("Out ]", px + third + 2, y, third, "Конец отрезка = сейчас (клавиша O)", b -> setOut()));
        addRenderableWidget(small("✕", px + 2 * (third + 2), y, third, "Убрать отрезок", b -> {
            path.inPoint = path.outPoint = -1;
            path.save(h.file().path());
        }));
        toggleBtn(px, y += step, w, "Повторять воспроизведение отрезка In-Out по кругу",
                () -> "Повтор отрезка: " + on(path.loop), () -> path.loop = !path.loop);
        // Закладки
        y += step + 4;
        addRenderableWidget(small("★ Добавить закладку", px, y, w, "Запомнить текущую позицию камеры (клавиша B в редакторе)", b -> {
            h.addBookmark();
            rebuildWidgets();
        }));
        for (int i = 0; i < path.bookmarks.size(); i++) {
            CameraPath.Bookmark bm = path.bookmarks.get(i);
            addRenderableWidget(small((i + 1) + ". " + bm.name, px, y += step, w - 16, "Перенести камеру сюда (клавиши 1-9 в редакторе)",
                    b -> h.gotoBookmark(bm)));
            addRenderableWidget(small("✕", px + w - 14, y, 14, "Удалить закладку", b -> {
                path.bookmarks.remove(bm);
                path.save(h.file().path());
                rebuildWidgets();
            }));
        }
        return y + step;
    }

    /** Перейти к предыдущей / следующей метке (записанные + свои + кадры камеры). */
    private void jumpMarker(int dir) {
        ReplayHandler h = h();
        if (h == null) return;
        long now = h.time();
        long best = -1;
        java.util.List<Long> times = new ArrayList<>();
        for (var m : h.meta().markers) times.add(m.timeMs);
        for (var m : h.path().markers()) times.add(m.timeMs);
        for (long t : times) {
            if (dir > 0 && t > now + 300 && (best < 0 || t < best)) best = t;
            if (dir < 0 && t < now - 1300 && (best < 0 || t > best)) best = t;
        }
        if (best >= 0) h.seek(Math.max(0, best - 1000));
    }

    private void setIn() {
        ReplayHandler h = h();
        CameraPath p = h.path();
        p.inPoint = h.time();
        if (p.outPoint >= 0 && p.outPoint <= p.inPoint) p.outPoint = -1;
        p.save(h.file().path());
    }

    private void setOut() {
        ReplayHandler h = h();
        CameraPath p = h.path();
        p.outPoint = h.time();
        if (p.inPoint >= 0 && p.inPoint >= p.outPoint) p.inPoint = -1;
        if (p.inPoint < 0) p.inPoint = 0;
        p.save(h.file().path());
    }

    private int buildCameraTab(ReplayHandler h, int px, int w, int y, int step) {
        CineConfig cfg = CineConfig.get();
        ReplayCamera cam = h.camera();
        modeBtn = addRenderableWidget(small("", px, y, w, "Свободная / облёт вокруг цели / следовать за целью", b -> cycleMode()));
        targetBtn = addRenderableWidget(small("", px, y += step, w, "Кого облетать или за кем следовать", b -> cycleTarget()));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 0.5, 200, true,
                () -> cfg.cameraSpeed, v -> cfg.cameraSpeed = (float) v, v -> String.format("Скорость: %.1f бл/с", v))));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 0, 0.95, false,
                () -> cfg.cameraSmoothing ? cfg.cameraSmoothness : 0, v -> {
            cfg.cameraSmoothness = (float) v;
            cfg.cameraSmoothing = v > 0.01;
        }, v -> v <= 0.01 ? "Инерция: выкл" : String.format("Инерция: %.0f%%", v * 100))));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, -180, 180, false,
                cam::roll, v -> cam.setRoll((float) (Math.abs(v) < 1.5 ? 0 : v)), v -> String.format("Крен: %.0f°", v))));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 10, 150, false,
                cam::effectiveFov, v -> cam.setFov((float) v), v -> String.format("FOV: %.0f", v))));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 1, 60, true,
                cam::orbitDistance, cam::setOrbitDistance, v -> String.format("Дистанция облёта: %.1f", v))));
        int half = (w - 2) / 2;
        addRenderableWidget(small("Глазами", px, y += step, half, "Смотреть глазами записавшего игрока (J)", b -> {
            h.toggleSpectateRecordedPlayer();
        }));
        addRenderableWidget(small("К игроку", px + half + 2, y, half, "Переместить камеру к записавшему игроку (N)", b -> h.teleportToRecordedPlayer()));
        smoothMouseBtn = addRenderableWidget(small("", px, y += step, w, "Кинематографичная (плавная) мышь, как в настройках игры", b -> {
            minecraft.options.smoothCamera = !minecraft.options.smoothCamera;
            updateLabels();
        }));
        pathVisBtn = addRenderableWidget(small("", px, y += step, w, "Рисовать линию траектории и кадры в мире", b -> {
            cfg.showPathInWorld = !cfg.showPathInWorld;
            CineConfig.save();
            updateLabels();
        }));
        addRenderableWidget(small("Сброс крена и FOV", px, y += step, w, "X", b -> {
            cam.setRoll(0);
            cam.setFov(0);
            sliders.forEach(CineSlider::refresh);
        }));
        sliders.add(addRenderableWidget(new CineSlider(px, y += step, w, 14, 0, 3, false,
                () -> cfg.cameraShake, v -> cfg.cameraShake = (float) (v < 0.03 ? 0 : v),
                v -> v < 0.03 ? "Тряска (путь): выкл" : String.format("Тряска (путь): %.1f", v))));
        addRenderableWidget(small("Кривая", px, y += step, half, "График скорости камеры и своя кривая перехода", b -> openCurve()));
        addRenderableWidget(small("Карта", px + half + 2, y, half, "Траектория сверху/сбоку - кадры можно таскать", b ->
                minecraft.setScreen(new PathMapScreen(this))));
        addRenderableWidget(small("↶ Отменить", px, y += step, half, "Ctrl+Z", b -> undo()));
        addRenderableWidget(small("↷ Повторить", px + half + 2, y, half, "Ctrl+Y", b -> redo()));
        addRenderableWidget(small("Клавиши", px, y += step, half, "Настроить горячие клавиши", b ->
                minecraft.setScreen(new KeyBindsScreen(this, minecraft.options))));
        addRenderableWidget(small("Настройки", px + half + 2, y, half, "Все настройки мода", b -> minecraft.setScreen(new CineConfigScreen(this))));
        return y + step;
    }

    private int panelMaxScroll;

    private void openCurve() {
        ReplayHandler h = h();
        CameraKeyframe k = h.selectedKeyframe();
        if (k == null || h.path().next(k) == null) {
            // Отрезок, в котором сейчас курсор
            for (CameraKeyframe kk : h.path().keyframes()) if (kk.timeMs <= h.time() && h.path().next(kk) != null) k = kk;
            if (k == null && h.path().size() >= 2) k = h.path().keyframes().get(0);
        }
        if (k != null) minecraft.setScreen(new CurveEditorScreen(this, k));
    }

    private void undo() {
        ReplayHandler h = h();
        if (h.path().undo()) {
            h.setSelectedKeyframe(null);
            h.path().save(h.file().path());
        }
    }

    private void redo() {
        ReplayHandler h = h();
        if (h.path().redo()) {
            h.setSelectedKeyframe(null);
            h.path().save(h.file().path());
        }
    }

    private Entity trackTarget() {
        ReplayHandler h = h();
        Entity t = h.camera().target();
        return t != null ? t : h.recordedPlayer();
    }

    private void cycleMode() {
        ReplayHandler h = h();
        ReplayCamera cam = h.camera();
        ReplayCamera.Mode[] all = ReplayCamera.Mode.values();
        ReplayCamera.Mode next = all[(cam.mode().ordinal() + 1) % all.length];
        Entity target = cam.target();
        if (target == null) target = h.recordedPlayer();
        cam.setMode(next, target);
        updateLabels();
    }

    private void cycleTarget() {
        ReplayHandler h = h();
        if (minecraft.level == null) return;
        List<Entity> candidates = new ArrayList<>();
        Entity rec = h.recordedPlayer();
        if (rec != null) candidates.add(rec);
        for (Player p : minecraft.level.players()) {
            if (p != minecraft.player && p != rec) candidates.add(p);
        }
        if (candidates.isEmpty()) return;
        Entity cur = h.camera().target();
        int idx = candidates.indexOf(cur);
        Entity next = candidates.get((idx + 1) % candidates.size());
        ReplayCamera.Mode m = h.camera().mode() == ReplayCamera.Mode.FREE ? ReplayCamera.Mode.ORBIT : h.camera().mode();
        h.camera().setMode(m, next);
        updateLabels();
    }

    private static final float[] SPEEDS = {0.02f, 0.05f, 0.1f, 0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f, 6f, 8f, 12f, 16f, 24f, 32f, 48f, 64f, 96f, 128f};

    public static float nextSpeed(float s) {
        for (float v : SPEEDS) if (v > s + 0.001f) return v;
        return SPEEDS[SPEEDS.length - 1];
    }

    public static float prevSpeed(float s) {
        for (int i = SPEEDS.length - 1; i >= 0; i--) if (SPEEDS[i] < s - 0.001f) return SPEEDS[i];
        return SPEEDS[0];
    }

    private void updateLabels() {
        ReplayHandler h = h();
        if (h == null) return;
        playBtn.setMessage(Component.literal(h.isPaused() ? "▶" : "❚❚"));
        speedLabel.setMessage(Component.literal(ru.pechenkanow.cinereplay.util.TimeFmt.speed(h.speed())));
        pathBtn.setMessage(Component.literal(h.isPathPlayback() ? "■ Стоп" : "▶ Путь"));
        pathBtn.active = h.path().size() >= 2;
        if (modeBtn != null) {
            modeBtn.setMessage(Component.literal("Режим: " + h.camera().mode().title));
            Entity t = h.camera().target();
            if (t == null) t = h.recordedPlayer();
            targetBtn.setMessage(Component.literal("Цель: " + (t == null ? "нет" : t.getName().getString())));
            smoothMouseBtn.setMessage(Component.literal("Плавная мышь: " + (minecraft.options.smoothCamera ? "вкл" : "выкл")));
            pathVisBtn.setMessage(Component.literal("Траектория в мире: " + (CineConfig.get().showPathInWorld ? "вкл" : "выкл")));
        }
        labelUpdaters.forEach(Runnable::run);
    }

    // ------------------------------------------------------------------ кадры

    private void addKeyframeAt(long t) {
        ReplayHandler h = h();
        if (h == null || minecraft.player == null) return;
        var p = minecraft.player;
        CameraKeyframe kf = new CameraKeyframe(t, p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(),
                h.camera().roll(), h.camera().effectiveFov());
        h.path().pushUndo();
        h.path().add(kf);
        h.path().inheritAttachment(kf);
        h.setSelectedKeyframe(kf);
        h.path().save(h.file().path());
    }

    private void removeSelected() {
        ReplayHandler h = h();
        CameraKeyframe k = h.selectedKeyframe() != null ? h.selectedKeyframe() : h.path().nearest(h.time(), 1000);
        if (k != null) {
            h.path().pushUndo();
            h.path().remove(k);
            h.setSelectedKeyframe(null);
            h.path().save(h.file().path());
        }
    }

    private void goToKeyframe(CameraKeyframe k) {
        ReplayHandler h = h();
        h.setPaused(true);
        h.seek(k.timeMs);
        h.snapNow();
        // У привязанного кадра x/y/z - смещение от цели, а не координаты
        var wp = CameraPath.worldPos(k, 1f);
        float[] rot = CameraPath.worldRot(k, wp, 1f);
        h.camera().teleport(wp.x, wp.y, wp.z, rot[0], rot[1]);
        h.camera().setRoll(k.roll);
        h.camera().setFov(k.fov);
        sliders.forEach(CineSlider::refresh);
    }

    private CameraKeyframe keyframeAt(double mx, double my) {
        if (my < camTrackY() - 2 || my > camTrackY() + 15) return null;
        CameraKeyframe best = null;
        double bestD = 5;
        for (CameraKeyframe k : h().path().keyframes()) {
            double d = Math.abs(xOf(k.timeMs) - mx);
            if (d <= bestD) {
                bestD = d;
                best = k;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ тик

    @Override
    public void tick() {
        ReplayHandler h = h();
        if (h == null) {
            onClose();
            return;
        }
        updateLabels();
        for (CineSlider s : sliders) {
            if (!s.isHoveredOrFocused()) s.refresh();
        }
        // Таймлайн сам едет за курсором воспроизведения
        if (drag == Drag.NONE && !h.isPaused()) {
            long t = h.time();
            if (t > viewEnd || t < viewStart) {
                long span = viewEnd - viewStart;
                viewStart = Math.max(0, t - span / 10);
                viewEnd = viewStart + span;
                fixView();
            }
        }
    }

    // ------------------------------------------------------------------ отрисовка

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        // Без затемнения - мир виден
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        ReplayHandler h = h();
        if (h == null) return;
        fixView();
        int pt = panelTop();
        // Нижняя панель
        GuiUtil.panel(g, 0, pt, width, height);
        g.fill(0, pt, width, pt + 1, 0xFF3A8EE6);
        // Панель камеры
        if (cameraPanelOpen) {
            int px = width - CAM_PANEL_W - 6;
            GuiUtil.panel(g, px, 4, width - 4, pt - 4);
            g.fill(px, 25, width - 4, 26, 0x40FFFFFF);
            if (panelMaxScroll > 0) {
                // Полоска прокрутки панели
                int trackH = pt - 36;
                int barH = Math.max(12, trackH * trackH / (trackH + panelMaxScroll));
                int barY = 28 + (int) ((trackH - barH) * (panelScroll / (double) panelMaxScroll));
                g.fill(width - 6, barY, width - 5, barY + barH, 0x80FFFFFF);
            }
        }
        // Подсказка
        if (!cameraControl) {
            g.drawString(font, "ПКМ по миру + мышь/WASD — управлять камерой, колесо — скорость", 6, 6, 0xC0FFFFFF, true);
            g.drawString(font, "Пробел — пауза, K — кадр, I/O — отрезок, ,/. — метки, G — игроки, B — закладка, P — скриншот, N — обложка", 6, 17, 0x90FFFFFF, true);
        } else {
            g.drawString(font, "Управление камерой: WASD, пробел/Shift, колесо — скорость", 6, 6, 0xFF80FF80, true);
        }

        // Строка времени
        String timeStr = TimeFmt.formatPrecise(scrubbing() ? scrubTime : h.time()) + " / " + TimeFmt.format(h.duration());
        g.drawString(font, timeStr, 6, pt + 3, 0xFFFFFFFF, false);
        String info = ru.pechenkanow.cinereplay.replay.ReplayLibrary.displayServer(h.file().path(), h.meta()) + (h.voice().hasVoice() ? "  •  голос" : "")
                + "  •  кадров: " + h.path().size() + "  •  " + h.camera().mode().title;
        g.drawString(font, info, Math.min(width - font.width(info) - 6, 140), pt + 3, 0xFF9A9AA8, false);

        renderTimeline(g, h, mouseX, mouseY);
        super.render(g, mouseX, mouseY, delta);
        renderMenu(g, mouseX, mouseY);
    }

    private boolean scrubbing() {
        return drag == Drag.SCRUB;
    }

    private void renderTimeline(GuiGraphics g, ReplayHandler h, int mouseX, int mouseY) {
        int x1 = tlX1(), x2 = tlX2();
        int ry = rulerY(), cy = camTrackY(), my = marksTrackY(), sy = scrollbarY();
        // Подписи дорожек
        g.drawString(font, "Время", 6, ry + 1, 0xFF8888AA, false);
        g.drawString(font, "Камера", 6, cy + 3, 0xFFFF88FF, false);
        int spy = speedTrackY();
        g.drawString(font, "Скорость", 6, spy + 3, h.path().speedTrackEnabled ? 0xFF55FF99 : 0xFF557766, false);
        g.drawString(font, "Метки", 6, my + 1, 0xFFFFD040, false);
        // Фоны
        g.fill(x1, ry, x2, ry + 10, 0xFF1C1C24);
        g.fill(x1, cy, x2, cy + 14, 0xFF22222C);
        g.fill(x1, spy, x2, spy + 14, 0xFF1E2622);
        g.fill(x1, my, x2, my + 10, 0xFF1C1C24);
        g.enableScissor(x1 - 4, ry - 2, x2 + 4, sy);
        // Отрезок In..Out
        CameraPath cp = h.path();
        if (cp.inPoint >= 0 || cp.outPoint >= 0) {
            long a = Math.max(0, cp.inPoint), b = cp.outPoint >= 0 ? cp.outPoint : h.duration();
            int ax = Math.max(x1, xOf(a)), bx = Math.min(x2, xOf(b));
            if (bx > ax) g.fill(ax, ry, bx, my + 10, cp.loop ? 0x2840D0FF : 0x20FFFFFF);
            if (cp.inPoint >= 0) {
                int ix = xOf(cp.inPoint);
                g.fill(ix, ry, ix + 1, my + 10, 0xFF40D0FF);
                g.fill(ix, ry, ix + 4, ry + 2, 0xFF40D0FF);
            }
            if (cp.outPoint >= 0) {
                int ox = xOf(cp.outPoint);
                g.fill(ox, ry, ox + 1, my + 10, 0xFF40D0FF);
                g.fill(ox - 3, ry, ox + 1, ry + 2, 0xFF40D0FF);
            }
        }

        // Деления
        long span = viewEnd - viewStart;
        long[] steps = {50, 100, 250, 500, 1000, 2000, 5000, 10000, 15000, 30000, 60000, 120000, 300000, 600000, 1800000};
        long step = steps[steps.length - 1];
        for (long s : steps) {
            if ((x2 - x1) * (s / (double) span) >= 46) {
                step = s;
                break;
            }
        }
        long first = (viewStart / step) * step;
        for (long t = first; t <= viewEnd; t += step) {
            int x = xOf(t);
            if (x < x1) continue;
            g.vLine(x, ry, ry + 10, 0xFF55556A);
            g.vLine(x, cy, my + 10, 0x30FFFFFF);
            String lbl = step < 1000 ? TimeFmt.formatPrecise(t) : TimeFmt.format(t);
            g.drawString(font, lbl, x + 2, ry + 1, 0xFFB0B0C8, false);
            // мелкие деления
            for (int i = 1; i < 5; i++) {
                int sx = xOf(t + step * i / 5);
                if (sx > x1 && sx < x2) g.vLine(sx, ry + 7, ry + 10, 0xFF44445A);
            }
        }

        // Снимки (для быстрой перемотки) - маленькие серые точки на дорожке меток
        for (long st : h.snapshotTimes()) {
            int x = xOf(st);
            g.fill(x, my + 7, x + 1, my + 10, 0xFF6A6A80);
        }
        // Маркеры
        for (ReplayMeta.Marker m : h.meta().markers) {
            int x = xOf(m.timeMs);
            g.fill(x - 1, my + 1, x + 2, my + 7, 0xFFFFD040);
        }

        // Дорожка скорости: линия (лог. шкала 0.05x..16x) + точки
        List<CameraPath.SpeedKey> sks = h.path().speedKeys();
        if (!sks.isEmpty()) {
            int lastX = -1, lastY = 0;
            int stepPx = 3;
            for (int x = x1; x <= x2; x += stepPx) {
                float sp = h.path().speedAt(timeAt(x));
                if (Float.isNaN(sp)) sp = sks.get(0).speed;
                int y = speedY(sp);
                if (lastX >= 0) GuiUtil.line(g, lastX, lastY, x, y, h.path().speedTrackEnabled ? 0xFF55FF99 : 0xFF446655);
                lastX = x;
                lastY = y;
            }
            for (CameraPath.SpeedKey k : sks) {
                int x = xOf(k.timeMs), y = speedY(k.speed);
                drawDiamond(g, x, y, k == selectedSpeed ? 4 : 3, k == selectedSpeed ? 0xFFFFFF40 : 0xFF55FF99);
            }
        }
        int oneX = speedY(1f);
        g.hLine(x1, x2, oneX, 0x2055FF99);
        // Свои маркеры
        for (CameraPath.UserMarker um : h.path().markers()) {
            int x = xOf(um.timeMs);
            g.fill(x - 1, my + 1, x + 2, my + 9, 0xFF40D0FF);
        }

        // Траектория: отрезки между кадрами + ромбы
        List<CameraKeyframe> kfs = h.path().keyframes();
        for (int i = 0; i + 1 < kfs.size(); i++) {
            CameraKeyframe a = kfs.get(i), b = kfs.get(i + 1);
            int col = (a.ease == null ? CameraKeyframe.Ease.SMOOTH : a.ease).color();
            g.fill(xOf(a.timeMs), cy + 6, xOf(b.timeMs), cy + 8, (col & 0x00FFFFFF) | 0x90000000);
        }
        CameraKeyframe sel = h.selectedKeyframe();
        for (CameraKeyframe k : kfs) {
            int x = xOf(k.timeMs);
            int col = k == sel ? 0xFFFFFF40 : (k.ease == null ? CameraKeyframe.Ease.SMOOTH : k.ease).color();
            drawDiamond(g, x, cy + 7, k == sel ? 5 : 4, col);
        }

        // Курсор воспроизведения
        int px = xOf(scrubbing() ? scrubTime : h.time());
        g.fill(px - 1, ry, px + 1, my + 10, 0xFFFF4040);
        g.fill(px - 3, ry, px + 3, ry + 3, 0xFFFF4040);
        // Курсор мыши
        if (drag == Drag.NONE && inTimeline(mouseX, mouseY) && menu == null) {
            g.vLine(mouseX, ry, my + 10, 0x60FFFFFF);
            String s = TimeFmt.formatPrecise(timeAt(mouseX));
            CameraKeyframe k = keyframeAt(mouseX, mouseY);
            if (k != null) s += "  кадр " + (kfs.indexOf(k) + 1) + " (" + (k.ease == null ? "Плавно" : k.ease.title) + ")";
            else {
                ReplayMeta.Marker mk = markerNear(mouseX, mouseY);
                if (mk != null) s += "  " + mk.name;
                CameraPath.UserMarker um = userMarkerNear(mouseX, mouseY);
                if (um != null) s += "  " + um.name;
                CameraPath.SpeedKey sk = speedKeyAt(mouseX, mouseY);
                if (sk != null) s += String.format("  скорость %.2fx", sk.speed);
                else if (mouseY >= speedTrackY() && mouseY < speedTrackY() + 14) s += String.format("  (%.2fx)", speedFromY(mouseY));
            }
            g.disableScissor();
            int tw = font.width(s);
            int tx = Math.min(mouseX + 6, width - tw - 4);
            g.fill(tx - 2, ry - 12, tx + tw + 2, ry - 1, 0xE0000000);
            g.drawString(font, s, tx, ry - 10, 0xFFFFFFA0, false);
            g.enableScissor(x1 - 4, ry - 2, x2 + 4, sy);
        }
        g.disableScissor();

        // Полоса прокрутки
        long dur = Math.max(1, h.duration());
        g.fill(x1, sy, x2, sy + 4, 0xFF15151B);
        int bx1 = x1 + (int) ((x2 - x1) * (viewStart / (double) dur));
        int bx2 = x1 + (int) ((x2 - x1) * (viewEnd / (double) dur));
        g.fill(bx1, sy, Math.max(bx1 + 6, bx2), sy + 4, 0xFF5A5A70);
    }

    private static final double SP_MIN = 0.05, SP_MAX = 64;

    private int speedY(float sp) {
        double f = Math.log(Math.max(SP_MIN, Math.min(SP_MAX, sp)) / SP_MIN) / Math.log(SP_MAX / SP_MIN);
        return speedTrackY() + 12 - (int) Math.round(f * 10);
    }

    private float speedFromY(double y) {
        double f = (speedTrackY() + 12 - y) / 10.0;
        f = Math.max(0, Math.min(1, f));
        double v = SP_MIN * Math.pow(SP_MAX / SP_MIN, f);
        // прилипание к "круглым" значениям
        float[] nice = {0.05f, 0.1f, 0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 4f, 8f, 16f, 32f, 64f};
        for (float n : nice) if (Math.abs(Math.log(v / n)) < 0.08) return n;
        return (float) v;
    }

    private CameraPath.SpeedKey speedKeyAt(double mx, double my) {
        if (my < speedTrackY() - 2 || my > speedTrackY() + 16) return null;
        for (CameraPath.SpeedKey k : h().path().speedKeys()) {
            if (Math.abs(xOf(k.timeMs) - mx) <= 4) return k;
        }
        return null;
    }

    private CameraPath.UserMarker userMarkerNear(double mx, double my) {
        if (my < marksTrackY() || my > marksTrackY() + 10) return null;
        for (CameraPath.UserMarker m : h().path().markers()) {
            if (Math.abs(xOf(m.timeMs) - mx) <= 3) return m;
        }
        return null;
    }

    private static void drawDiamond(GuiGraphics g, int cx, int cy, int r, int color) {
        for (int i = -r; i <= r; i++) {
            int w = r - Math.abs(i);
            g.fill(cx - w, cy + i, cx + w + 1, cy + i + 1, color);
        }
    }

    private ReplayMeta.Marker markerNear(double mx, double my) {
        if (my < marksTrackY() || my > marksTrackY() + 10) return null;
        for (ReplayMeta.Marker m : h().meta().markers) {
            if (Math.abs(xOf(m.timeMs) - mx) <= 3) return m;
        }
        return null;
    }

    private void renderMenu(GuiGraphics g, int mouseX, int mouseY) {
        if (menu == null) return;
        int w = 0;
        for (MenuItem it : menu) w = Math.max(w, font.width(it.text));
        w += 10;
        int hgt = menu.size() * 12 + 4;
        int x = Math.min(menuX, width - w - 2), y = Math.min(menuY, height - hgt - 2);
        menuX = x;
        menuY = y;
        g.fill(x, y, x + w, y + hgt, 0xF0181820);
        g.renderOutline(x, y, w, hgt, 0xFF6060A0);
        for (int i = 0; i < menu.size(); i++) {
            int iy = y + 2 + i * 12;
            MenuItem it = menu.get(i);
            boolean hover = mouseX >= x && mouseX < x + w && mouseY >= iy && mouseY < iy + 12;
            if (it.action == null) {
                g.drawString(font, it.text, x + 5, iy + 2, 0xFF8888AA, false);
                continue;
            }
            if (hover) g.fill(x + 1, iy, x + w - 1, iy + 12, 0xFF33335A);
            g.drawString(font, it.text, x + 5, iy + 2, 0xFFFFFFFF, false);
        }
    }

    private void openKeyframeMenu(CameraKeyframe k, int mx, int my) {
        ReplayHandler h = h();
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem("Кадр " + (h.path().keyframes().indexOf(k) + 1) + "  " + TimeFmt.formatPrecise(k.timeMs), null));
        items.add(new MenuItem("Перейти к кадру", () -> goToKeyframe(k)));
        items.add(new MenuItem("Изменить…", () -> minecraft.setScreen(new KeyframeEditScreen(this, k))));
        items.add(new MenuItem("Взять позицию из камеры", () -> {
            var p = minecraft.player;
            if (p == null) return;
            h.path().pushUndo();
            CameraPath.setWorldPos(k, p.getX(), p.getY(), p.getZ());
            k.yaw = p.getYRot();
            k.pitch = p.getXRot();
            // "как смотрю" - значит без принудительного взгляда на цель (если кадр не привязан к ней)
            if (!k.attached) k.lookAt = null;
            k.roll = h.camera().roll();
            k.fov = h.camera().effectiveFov();
            h.path().save(h.file().path());
        }));
        items.add(new MenuItem("Кривая скорости…", () -> minecraft.setScreen(new CurveEditorScreen(this, k))));
        Entity tgt = trackTarget();
        String tname = tgt == null ? "нет цели" : tgt.getName().getString();
        if (tgt != null) {
            items.add(new MenuItem((k.lookAt != null ? "● " : "○ ") + "Смотреть на: " + tname, () -> {
                h.path().pushUndo();
                if (k.lookAt != null && !k.attached) k.lookAt = null;
                else k.lookAt = tgt.getUUID().toString();
                h.path().save(h.file().path());
            }));
            items.add(new MenuItem((k.attached ? "● " : "○ ") + "Ехать за целью (привязка)", () -> {
                h.path().pushUndo();
                if (k.attached) {
                    var wp = CameraPath.worldPos(k, 1f);
                    k.attached = false;
                    k.x = wp.x;
                    k.y = wp.y;
                    k.z = wp.z;
                } else {
                    CameraPath.attach(k, tgt);
                }
                h.path().save(h.file().path());
            }));
            if (k.attached && h.path().size() > 1) {
                items.add(new MenuItem("Эту привязку - всем кадрам", () -> {
                    h.path().pushUndo();
                    h.path().applyAttachmentToAll(k);
                    h.path().save(h.file().path());
                }));
            }
        } else {
            items.add(new MenuItem("Слежка: выбери цель в панели камеры", null));
        }
        items.add(new MenuItem("Дублировать сюда (" + TimeFmt.formatPrecise(h.time()) + ")", () -> {
            h.path().pushUndo();
            CameraKeyframe c = k.copy();
            c.timeMs = h.time();
            h.path().add(c);
            h.setSelectedKeyframe(c);
            h.path().save(h.file().path());
        }));
        items.add(new MenuItem("Переход к следующему:", null));
        for (CameraKeyframe.Ease e : CameraKeyframe.Ease.values()) {
            items.add(new MenuItem((k.ease == e ? "  ● " : "  ○ ") + e.title, () -> {
                h.path().pushUndo();
                k.ease = e;
                h.path().save(h.file().path());
            }));
        }
        items.add(new MenuItem("Удалить", () -> {
            h.path().pushUndo();
            h.path().remove(k);
            if (h.selectedKeyframe() == k) h.setSelectedKeyframe(null);
            h.path().save(h.file().path());
        }));
        menu = items;
        menuX = mx;
        menuY = my;
    }

    private void openTimelineMenu(long t, int mx, int my) {
        ReplayHandler h = h();
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem(TimeFmt.formatPrecise(t), null));
        items.add(new MenuItem("Перейти сюда", () -> h.seek(t)));
        items.add(new MenuItem("Добавить кадр сюда (текущая камера)", () -> addKeyframeAt(t)));
        items.add(new MenuItem("Добавить маркер", () -> {
            h.path().pushUndo();
            h.path().markers().add(new CameraPath.UserMarker(t, "Маркер " + (h.path().markers().size() + 1)));
            h.path().sort();
            h.path().save(h.file().path());
        }));
        items.add(new MenuItem("Точка скорости сюда (" + ru.pechenkanow.cinereplay.util.TimeFmt.speed(h.speed()) + ")", () -> addSpeedKey(t, h.speed())));
        items.add(new MenuItem("Дорожка скорости: " + (h.path().speedTrackEnabled ? "вкл" : "выкл"), () -> {
            h.path().speedTrackEnabled = !h.path().speedTrackEnabled;
            if (!h.path().speedTrackEnabled) h.setSpeed(1f);
            h.path().save(h.file().path());
        }));
        items.add(new MenuItem("Показать весь реплей", () -> {
            viewStart = 0;
            viewEnd = h.duration();
        }));
        if (h.path().size() >= 2) {
            items.add(new MenuItem("Показать траекторию", () -> {
                long pad = Math.max(500, (h.path().endTime() - h.path().startTime()) / 10);
                viewStart = Math.max(0, h.path().startTime() - pad);
                viewEnd = Math.min(h.duration(), h.path().endTime() + pad);
            }));
            items.add(new MenuItem("Удалить все кадры", () -> {
                h.path().pushUndo();
                h.path().clear();
                h.setSelectedKeyframe(null);
                h.path().save(h.file().path());
            }));
        }
        menu = items;
        menuX = mx;
        menuY = my;
    }

    private void addSpeedKey(long t, float sp) {
        ReplayHandler h = h();
        h.path().pushUndo();
        h.path().speedKeys().removeIf(k -> Math.abs(k.timeMs - t) < 50);
        CameraPath.SpeedKey k = new CameraPath.SpeedKey(t, sp);
        h.path().speedKeys().add(k);
        h.path().sort();
        selectedSpeed = k;
        h.path().save(h.file().path());
    }

    private void openSpeedMenu(CameraPath.SpeedKey k, int mx, int my) {
        ReplayHandler h = h();
        List<MenuItem> items = new ArrayList<>();
        items.add(new MenuItem(String.format("Скорость %.2fx  в %s", k.speed, TimeFmt.formatPrecise(k.timeMs)), null));
        for (float v : new float[]{0.1f, 0.25f, 0.5f, 1f, 2f, 4f, 8f, 16f, 32f, 64f}) {
            items.add(new MenuItem((Math.abs(k.speed - v) < 0.001 ? "  ● " : "  ○ ") + v + "x", () -> {
                h.path().pushUndo();
                k.speed = v;
                h.path().save(h.file().path());
            }));
        }
        items.add(new MenuItem("Удалить точку", () -> {
            h.path().pushUndo();
            h.path().speedKeys().remove(k);
            if (h.path().speedKeys().isEmpty()) h.setSpeed(1f);
            h.path().save(h.file().path());
        }));
        menu = items;
        menuX = mx;
        menuY = my;
    }

    // ------------------------------------------------------------------ ввод

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        int button = event.button();
        ReplayHandler h = h();
        if (h == null) return false;

        // Контекстное меню
        if (menu != null) {
            int w = 0;
            for (MenuItem it : menu) w = Math.max(w, font.width(it.text));
            w += 10;
            int idx = (int) ((my - menuY - 2) / 12);
            if (mx >= menuX && mx < menuX + w && idx >= 0 && idx < menu.size()) {
                Runnable a = menu.get(idx).action;
                if (a == null) return true;
                menu = null;
                a.run();
                return true;
            }
            menu = null;
            return true;
        }

        if (super.mouseClicked(event, doubleClick)) return true;

        if (inTimeline(mx, my)) {
            // Полоса прокрутки обрабатывается ниже
            CameraKeyframe k = keyframeAt(mx, my);
            CameraPath.SpeedKey sk = speedKeyAt(mx, my);
            CameraPath.UserMarker um = userMarkerNear(mx, my);
            boolean onSpeedTrack = my >= speedTrackY() && my < speedTrackY() + 14;
            if (button == 1) {
                if (k != null) openKeyframeMenu(k, (int) mx, (int) my);
                else if (sk != null) openSpeedMenu(sk, (int) mx, (int) my);
                else if (um != null) {
                    List<MenuItem> items = new ArrayList<>();
                    items.add(new MenuItem(um.name + "  " + TimeFmt.formatPrecise(um.timeMs), null));
                    items.add(new MenuItem("Перейти", () -> h.seek(um.timeMs)));
                    items.add(new MenuItem("Удалить маркер", () -> {
                        h.path().pushUndo();
                        h.path().markers().remove(um);
                        h.path().save(h.file().path());
                    }));
                    menu = items;
                    menuX = (int) mx;
                    menuY = (int) my;
                } else openTimelineMenu(timeAt(mx), (int) mx, (int) my);
                return true;
            }
            if (button == 0 && sk != null) {
                selectedSpeed = sk;
                h.path().pushUndo();
                drag = Drag.SPEEDKEY;
                dragSpeed = sk;
                return true;
            }
            if (button == 0 && onSpeedTrack && doubleClick) {
                addSpeedKey(timeAt(mx), speedFromY(my));
                return true;
            }
            if (button == 2) {
                drag = Drag.PAN;
                panAnchorX = mx;
                panAnchorStart = viewStart;
                return true;
            }
            if (k != null) {
                h.setSelectedKeyframe(k);
                if (doubleClick) {
                    minecraft.setScreen(new KeyframeEditScreen(this, k));
                    return true;
                }
                h.path().pushUndo();
                drag = Drag.KEYFRAME;
                dragKf = k;
                dragKfOrigTime = k.timeMs;
                return true;
            }
            drag = Drag.SCRUB;
            scrubTime = timeAt(mx);
            lastLiveSeek = h.time();
            lastLiveSeekAt = 0;
            return true;
        }
        if (my >= scrollbarY() - 1 && my <= scrollbarY() + 6 && mx >= tlX1() && mx <= tlX2()) {
            drag = Drag.SCROLLBAR;
            panAnchorX = mx;
            panAnchorStart = viewStart;
            return true;
        }
        // ПКМ по миру - управление камерой
        if (button == 1 && my < panelTop() && !inCamPanel(mx, my)) {
            drag = Drag.CAMERA;
            cameraControl = true;
            return true;
        }
        if (button == 0 && my < panelTop() && !inCamPanel(mx, my)) {
            h.setSelectedKeyframe(null);
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        ReplayHandler h = h();
        if (h == null) return false;
        double mx = event.x();
        switch (drag) {
            case SCRUB -> {
                scrubTime = timeAt(mx);
                // "Живая" перемотка с ограничением частоты
                long now = System.currentTimeMillis();
                if (Math.abs(scrubTime - lastLiveSeek) > 200 && now - lastLiveSeekAt > 120) {
                    h.seek(scrubTime);
                    lastLiveSeek = scrubTime;
                    lastLiveSeekAt = System.currentTimeMillis();
                }
                return true;
            }
            case KEYFRAME -> {
                long t = timeAt(mx);
                int playX = xOf(h.time());
                if (Math.abs(mx - playX) <= 5) t = h.time(); // прилипание к курсору
                dragKf.timeMs = t;
                return true;
            }
            case SPEEDKEY -> {
                if (dragSpeed != null) {
                    dragSpeed.timeMs = timeAt(mx);
                    dragSpeed.speed = speedFromY(event.y());
                }
                return true;
            }
            case PAN -> {
                long span = viewEnd - viewStart;
                long shift = Math.round((panAnchorX - mx) / (tlX2() - tlX1()) * span);
                viewStart = panAnchorStart + shift;
                viewEnd = viewStart + span;
                fixView();
                return true;
            }
            case SCROLLBAR -> {
                long span = viewEnd - viewStart;
                long shift = Math.round((mx - panAnchorX) / (tlX2() - tlX1()) * h.duration());
                viewStart = panAnchorStart + shift;
                viewEnd = viewStart + span;
                fixView();
                return true;
            }
            case CAMERA -> {
                double scale = minecraft.getWindow().getGuiScale();
                h.camera().mouseLook(dx * scale, dy * scale);
                return true;
            }
            default -> {
                return super.mouseDragged(event, dx, dy);
            }
        }
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        ReplayHandler h = h();
        Drag d = drag;
        drag = Drag.NONE;
        if (h != null) {
            switch (d) {
                case SCRUB -> {
                    h.seek(scrubTime);
                    return true;
                }
                case KEYFRAME -> {
                    if (dragKf != null) {
                        // Не даём двум кадрам встать в одно время
                        for (CameraKeyframe o : h.path().keyframes()) {
                            if (o != dragKf && Math.abs(o.timeMs - dragKf.timeMs) < 50) {
                                dragKf.timeMs = dragKfOrigTime;
                                break;
                            }
                        }
                        h.path().sort();
                        h.path().save(h.file().path());
                    }
                    dragKf = null;
                    return true;
                }
                case CAMERA -> {
                    cameraControl = false;
                    return true;
                }
                case SPEEDKEY -> {
                    h.path().sort();
                    h.path().save(h.file().path());
                    dragSpeed = null;
                    return true;
                }
                case PAN, SCROLLBAR -> {
                    return true;
                }
                default -> {
                }
            }
        }
        cameraControl = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        ReplayHandler h = h();
        if (h == null) return false;
        if (cameraControl) {
            h.camera().scroll(scrollY);
            sliders.forEach(CineSlider::refresh);
            return true;
        }
        if (inCamPanel(mouseX, mouseY)) {
            int ns = Math.max(0, Math.min(panelMaxScroll, panelScroll - (int) Math.signum(scrollY) * 16));
            if (ns != panelScroll) {
                panelScroll = ns;
                rebuildWidgets();
            }
            return true;
        }
        if (inTimeline(mouseX, mouseY) || (mouseY >= panelTop() && mouseX > tlX1())) {
            long span = viewEnd - viewStart;
            if (hasShiftDownNow()) {
                long shift = (long) (-scrollY * span * 0.1);
                viewStart += shift;
                viewEnd += shift;
            } else {
                long anchor = timeAt(mouseX);
                double factor = scrollY > 0 ? 0.8 : 1.25;
                long newSpan = Math.max(500, Math.min(h.duration(), (long) (span * factor)));
                double f = (anchor - viewStart) / (double) span;
                viewStart = anchor - (long) (f * newSpan);
                viewEnd = viewStart + newSpan;
            }
            fixView();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private boolean hasShiftDownNow() {
        return InputConstants.isKeyDown(minecraft.getWindow(), InputConstants.KEY_LSHIFT)
                || InputConstants.isKeyDown(minecraft.getWindow(), InputConstants.KEY_RSHIFT);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        ReplayHandler h = h();
        if (h == null) return super.keyPressed(event);
        if (event.isEscape()) {
            if (menu != null) {
                menu = null;
                return true;
            }
            onClose();
            return true;
        }
        if (cameraControl) return true; // клавиши сейчас управляют камерой
        if (getFocused() instanceof net.minecraft.client.gui.components.EditBox) return super.keyPressed(event);
        int key = event.key();
        boolean shift = event.hasShiftDown();
        if (event.hasControlDown() && key == InputConstants.KEY_Z) {
            if (shift) redo();
            else undo();
            return true;
        }
        if (event.hasControlDown() && key == InputConstants.KEY_Y) {
            redo();
            return true;
        }
        switch (key) {
            case InputConstants.KEY_SPACE -> h.togglePause();
            case InputConstants.KEY_K -> addKeyframeAt(h.time());
            case InputConstants.KEY_DELETE -> removeSelected();
            case InputConstants.KEY_LEFT -> h.seek(h.time() - (shift ? 5000 : 50));
            case InputConstants.KEY_RIGHT -> h.seek(h.time() + (shift ? 5000 : 50));
            case InputConstants.KEY_HOME -> h.seek(0);
            case InputConstants.KEY_END -> h.seek(h.duration());
            case InputConstants.KEY_L -> h.togglePathPlayback();
            case InputConstants.KEY_I -> setIn();
            case InputConstants.KEY_O -> setOut();
            case InputConstants.KEY_B -> {
                h.addBookmark();
                rebuildWidgets();
            }
            case InputConstants.KEY_P -> {
                onClose();
                h.requestScreenshot();
            }
            case InputConstants.KEY_N -> {
                onClose();
                h.requestCover();
            }
            case InputConstants.KEY_G -> minecraft.setScreen(new PlayersScreen(this));
            case InputConstants.KEY_COMMA -> jumpMarker(-1);
            case InputConstants.KEY_PERIOD -> jumpMarker(1);
            case InputConstants.KEY_1, InputConstants.KEY_2, InputConstants.KEY_3, InputConstants.KEY_4, InputConstants.KEY_5,
                 InputConstants.KEY_6, InputConstants.KEY_7, InputConstants.KEY_8, InputConstants.KEY_9 -> {
                int idx = key - InputConstants.KEY_1;
                if (idx < h.path().bookmarks.size()) h.gotoBookmark(h.path().bookmarks.get(idx));
            }
            default -> {
                return super.keyPressed(event);
            }
        }
        return true;
    }

    @Override
    public void removed() {
        ReplayHandler h = h();
        if (h != null) h.camera().setEditorControl(false);
        cameraControl = false;
        CineConfig.save();
    }
}
