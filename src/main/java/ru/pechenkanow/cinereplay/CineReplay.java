package ru.pechenkanow.cinereplay;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.pechenkanow.cinereplay.camera.CameraKeyframe;
import ru.pechenkanow.cinereplay.gui.ReplayEditorScreen;
import ru.pechenkanow.cinereplay.gui.ReplayHud;
import ru.pechenkanow.cinereplay.gui.ReplayListScreen;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.record.RecordingWriter;
import ru.pechenkanow.cinereplay.render.VideoRenderer;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * CineReplay - запись и просмотр реплеев для Fabric 1.21.11.
 */
public class CineReplay implements ClientModInitializer {
    public static final String MOD_ID = "cinereplay";
    public static final Logger LOGGER = LoggerFactory.getLogger("CineReplay");
    public static String VERSION = "1.0.0";

    @Override
    public void onInitializeClient() {
        FabricLoader.getInstance().getModContainer(MOD_ID).ifPresent(c -> VERSION = c.getMetadata().getVersion().getFriendlyString());
        CineConfig.load();
        CineKeys.register();

        Thread recover = new Thread(RecordingWriter::recoverUnfinished, "CineReplay-Recover");
        recover.setDaemon(true);
        recover.start();

        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            ReplayHandler h = ReplayHandler.get();
            if (h != null) h.tick();
            VideoRenderer r = VideoRenderer.get();
            if (r != null && mc.screen != null) {
                // Любой открытый экран (Esc) во время рендера - отмена
                r.cancel();
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            Recorder.get().tick(mc);
            handleKeys(mc);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            if (ReplayHandler.isActive()) {
                ReplayHandler.onDisconnectEvent();
            } else if (Recorder.get().isRecording()) {
                Recorder.get().stop();
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            if (Recorder.get().isRecording()) Recorder.get().stopBlocking();
            Recorder.awaitPendingSaves();
        });

        // HUD
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "hud"), ReplayHud::render);
        Identifier[] hideInReplay = {VanillaHudElements.CROSSHAIR, VanillaHudElements.HOTBAR, VanillaHudElements.SPECTATOR_MENU,
                VanillaHudElements.SPECTATOR_TOOLTIP, VanillaHudElements.HELD_ITEM_TOOLTIP, VanillaHudElements.STATUS_EFFECTS,
                VanillaHudElements.EXPERIENCE_LEVEL, VanillaHudElements.INFO_BAR};
        for (Identifier id : hideInReplay) {
            HudElementRegistry.replaceElement(id, original -> (HudElement) (g, delta) -> {
                if (!ReplayHandler.isActive()) original.render(g, delta);
            });
        }

        // Кнопки в меню
        ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
            if (screen instanceof TitleScreen) {
                Screens.getButtons(screen).add(Button.builder(Component.translatable("cinereplay.button.replays"),
                        b -> mc.setScreen(new ReplayListScreen(screen))).bounds(4, 4, 130, 20).build());
            } else if (screen instanceof PauseScreen) {
                if (ReplayHandler.isActive()) {
                    Screens.getButtons(screen).add(Button.builder(Component.translatable("cinereplay.button.editor"),
                            b -> mc.setScreen(new ReplayEditorScreen())).bounds(4, 4, 120, 20).build());
                    Screens.getButtons(screen).add(Button.builder(Component.translatable("cinereplay.button.exit_replay"),
                            b -> {
                                ReplayHandler r = ReplayHandler.get();
                                if (r != null) r.exit();
                            }).bounds(4, 28, 120, 20).build());
                } else {
                    Recorder rec = Recorder.get();
                    Screens.getButtons(screen).add(Button.builder(Component.translatable(rec.isRecording()
                            ? "cinereplay.button.stop_record" : "cinereplay.button.start_record"), b -> {
                        mc.setScreen(null);
                        rec.toggle();
                    }).bounds(4, 4, 120, 20).build());
                }
            }
        });
        LOGGER.info("CineReplay {} загружен", VERSION);
    }

    private static boolean pressed(KeyMapping k) {
        boolean any = false;
        while (k.consumeClick()) any = true;
        return any;
    }

    private static void handleKeys(Minecraft mc) {
        ReplayHandler h = ReplayHandler.get();
        if (mc.screen != null) return;
        if (h != null) {
            // На всякий случай сбрасываем клавиши записи в реплее
            pressed(CineKeys.TOGGLE_RECORD);
            pressed(CineKeys.PAUSE_RECORD);
            pressed(CineKeys.ADD_MARKER);
            if (VideoRenderer.isRendering()) return;
            if (pressed(CineKeys.PLAY_PAUSE)) h.togglePause();
            if (pressed(CineKeys.SPEED_UP)) h.setSpeed(ReplayEditorScreen.nextSpeed(h.speed()));
            if (pressed(CineKeys.SPEED_DOWN)) h.setSpeed(ReplayEditorScreen.prevSpeed(h.speed()));
            if (pressed(CineKeys.SEEK_BACK)) h.seek(h.time() - 5000);
            if (pressed(CineKeys.SEEK_FORWARD)) h.seek(h.time() + 5000);
            if (pressed(CineKeys.OPEN_EDITOR)) mc.setScreen(new ReplayEditorScreen());
            if (pressed(CineKeys.ADD_KEYFRAME) && mc.player != null) {
                var p = mc.player;
                CameraKeyframe nk = new CameraKeyframe(h.time(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(),
                        h.camera().roll(), h.camera().effectiveFov());
                h.path().add(nk);
                h.path().inheritAttachment(nk);
                h.path().save(h.file().path());
                mc.gui.setOverlayMessage(Component.translatable("cinereplay.msg.kf_added", h.path().size()), false);
            }
            if (pressed(CineKeys.REMOVE_KEYFRAME)) {
                var k = h.path().nearest(h.time(), 1000);
                if (k != null) {
                    h.path().remove(k);
                    h.path().save(h.file().path());
                    mc.gui.setOverlayMessage(Component.translatable("cinereplay.msg.kf_removed"), false);
                }
            }
            if (pressed(CineKeys.PLAY_PATH)) h.togglePathPlayback();
            if (pressed(CineKeys.RESET_CAMERA)) {
                h.camera().setRoll(0);
                h.camera().setFov(0);
            }
            if (pressed(CineKeys.SPECTATE_PLAYER)) h.toggleSpectateRecordedPlayer();
            if (pressed(CineKeys.SPECTATE_TARGET)) h.spectateTarget();
            if (pressed(CineKeys.TELEPORT_TO_PLAYER)) h.teleportToRecordedPlayer();
            if (pressed(CineKeys.TOGGLE_HUD)) ReplayHud.visible = !ReplayHud.visible;
            return;
        }
        // Обычная игра - управление записью
        if (pressed(CineKeys.TOGGLE_RECORD)) Recorder.get().toggle();
        if (pressed(CineKeys.PAUSE_RECORD)) Recorder.get().togglePause();
        if (pressed(CineKeys.ADD_MARKER)) Recorder.get().addMarker(null);
        if (pressed(CineKeys.OPEN_REPLAYS)) {
            if (mc.level == null) mc.setScreen(new ReplayListScreen(mc.screen));
            else mc.gui.setOverlayMessage(Component.translatable("cinereplay.msg.leave_world_first"), false);
        }
        // Клавиши реплея вне реплея не копим
        pressed(CineKeys.PLAY_PAUSE);
        pressed(CineKeys.OPEN_EDITOR);
        pressed(CineKeys.ADD_KEYFRAME);
        pressed(CineKeys.PLAY_PATH);
        pressed(CineKeys.SPECTATE_PLAYER);
        pressed(CineKeys.SPECTATE_TARGET);
        pressed(CineKeys.TELEPORT_TO_PLAYER);
        pressed(CineKeys.TOGGLE_HUD);
        pressed(CineKeys.SEEK_BACK);
        pressed(CineKeys.SEEK_FORWARD);
        pressed(CineKeys.SPEED_UP);
        pressed(CineKeys.SPEED_DOWN);
        pressed(CineKeys.REMOVE_KEYFRAME);
        pressed(CineKeys.RESET_CAMERA);
    }
}
