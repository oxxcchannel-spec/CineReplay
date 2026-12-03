package ru.pechenkanow.cinereplay.replay;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * Настройки окружения реплея: время суток, погода, яркость, туман, что скрывать,
 * направляющие для кадрирования. Хранятся вместе с траекторией (отдельно для каждого реплея).
 */
public class ReplayEnvironment {
    public static final String[] WEATHER = {"как в записи", "ясно", "дождь", "гроза"};
    public static final String[] LETTERBOX = {"нет", "2.39:1 (кино)", "1.85:1", "4:3", "1:1", "9:16 (вертикаль)"};

    // --- Время ---
    public boolean timeOverride;
    /** Время суток в тиках (0 = 6:00, 6000 = полдень, 18000 = полночь). */
    public long dayTime = 6000;
    /** Сколько тиков времени суток проходит за секунду реплея (0 = время стоит). */
    public float timeSpeed = 0;

    // --- Погода ---
    public int weather = 0;

    // --- Картинка ---
    public boolean nightVision;
    public boolean noFog;

    // --- Скрытие ---
    public boolean hideNametags;
    public boolean hideRecordedPlayer;
    public boolean hideOtherPlayers;
    public boolean hideEntities;
    public boolean hideParticles;
    /** Скрытые по одному игроки (UUID). */
    public java.util.Set<String> hiddenPlayers = new java.util.HashSet<>();

    // --- Направляющие (не попадают в видео) ---
    public boolean guideThirds;
    public boolean guideCenter;
    public boolean guideSafeArea;
    public int letterbox = 0;

    private transient boolean fogState = true;

    /** Применить к миру (каждый тик и каждый кадр). */
    public void apply(Minecraft mc, double replayTimeMs) {
        ClientLevel level = mc.level;
        if (level == null) return;
        if (timeOverride) {
            long t = dayTime + (long) (timeSpeed * replayTimeMs / 1000.0);
            level.setTimeFromServer(level.getGameTime(), t, false);
        }
        if (weather != 0) {
            level.setRainLevel(weather >= 2 ? 1f : 0f);
            level.setThunderLevel(weather == 3 ? 1f : 0f);
        }
        LocalPlayer p = mc.player;
        if (p != null) {
            boolean has = p.hasEffect(MobEffects.NIGHT_VISION);
            if (nightVision && !has) {
                p.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 20 * 60 * 60 * 24, 0, false, false));
            } else if (!nightVision && has) {
                p.removeEffect(MobEffects.NIGHT_VISION);
            }
        }
        setFog(!noFog);
    }

    /** Вернуть всё как было (при выходе из реплея). */
    public void restore(Minecraft mc) {
        setFog(true);
        if (mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)) mc.player.removeEffect(MobEffects.NIGHT_VISION);
    }

    private void setFog(boolean enabled) {
        if (fogState == enabled) return;
        boolean now = FogRenderer.toggleFog();
        if (now != enabled) now = FogRenderer.toggleFog();
        fogState = now;
    }

    /** Нужно ли прятать сущность. */
    public boolean anyHidden() {
        return hideRecordedPlayer || hideOtherPlayers || hideEntities || (hiddenPlayers != null && !hiddenPlayers.isEmpty());
    }

    public boolean hides(Entity e, Entity recordedPlayer) {
        Minecraft mc = Minecraft.getInstance();
        if (e == mc.player) return false;
        if (e instanceof Player && hiddenPlayers != null && !hiddenPlayers.isEmpty() && hiddenPlayers.contains(e.getStringUUID())) return true;
        if (e == recordedPlayer) return hideRecordedPlayer;
        if (e instanceof Player) return hideOtherPlayers;
        return hideEntities;
    }

    /** Текст времени суток "чч:мм". */
    public static String clock(long ticks) {
        long t = ((ticks % 24000) + 24000) % 24000;
        int hours = (int) ((t / 1000 + 6) % 24);
        int minutes = (int) ((t % 1000) * 60 / 1000);
        return String.format("%02d:%02d", hours, minutes);
    }
}
