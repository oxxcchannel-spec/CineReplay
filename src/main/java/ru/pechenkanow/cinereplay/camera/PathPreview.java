package ru.pechenkanow.cinereplay.camera;

import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Рисует траекторию камеры прямо в мире: линия пути, точки кадров, направление взгляда, номера кадров.
 */
public final class PathPreview {
    private PathPreview() {
    }

    private static Vec3[] cachePts;
    private static int[] cacheCols;
    private static long cacheFp;
    private static CameraPath cachePath;

    public static void draw(CameraPath path, CameraKeyframe selected, double currentTime) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || path.isEmpty()) return;
        double eye = mc.player.getEyeHeight();
        List<CameraKeyframe> kfs = path.keyframesHere();
        try {
            // Линия пути
            if (kfs.size() >= 2) {
                long start = path.startTime(), end = path.endTime();
                // Точки линии считаем один раз и берём из кэша, пока траектория не изменилась
                boolean dynamic = path.hasAttached();
                long fp = path.fingerprint() ^ Double.doubleToLongBits(eye) ^ (31L * java.util.Objects.hashCode(CameraPath.currentDimension()));
                if (dynamic || cachePts == null || fp != cacheFp || cachePath != path) {
                    int steps = (int) Mth.clamp((end - start) / 50, 16, 600);
                    Vec3[] pts = new Vec3[steps + 1];
                    int[] cols = new int[steps + 1];
                    double[] s0 = path.sample(start);
                    pts[0] = new Vec3(s0[0], s0[1] + eye, s0[2]);
                    for (int i = 1; i <= steps; i++) {
                        double t = start + (end - start) * (double) i / steps;
                        double[] cur = path.sample(t);
                        CameraKeyframe seg = segmentAt(kfs, t);
                        cols[i] = (seg.ease == null ? CameraKeyframe.Ease.SMOOTH : seg.ease).color();
                        pts[i] = new Vec3(cur[0], cur[1] + eye, cur[2]);
                    }
                    cachePts = pts;
                    cacheCols = cols;
                    cacheFp = fp;
                    cachePath = path;
                }
                Vec3[] pts = cachePts;
                for (int i = 1; i < pts.length; i++) Gizmos.line(pts[i - 1], pts[i], cacheCols[i], 2.0f);
                // Где камера будет в текущий момент реплея
                if (currentTime >= start && currentTime <= end) {
                    double[] now = path.sample(currentTime);
                    Gizmos.point(new Vec3(now[0], now[1] + eye, now[2]), 0xFFFFFF55, 8.0f);
                }
            }
            // Кадры
            float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            for (int i = 0; i < kfs.size(); i++) {
                CameraKeyframe k = kfs.get(i);
                Vec3 base = CameraPath.worldPos(k, partial);
                Vec3 p = base.add(0, eye, 0);
                float[] rot = CameraPath.worldRot(k, base, partial);
                boolean sel = k == selected;
                Gizmos.point(p, sel ? 0xFFFFFF00 : 0xFFFFFFFF, sel ? 10.0f : 6.0f);
                if (k.lookAt != null) {
                    var target = CameraPath.findEntity(k.lookAt);
                    if (target != null) Gizmos.line(p, target.getEyePosition(partial), 0x8055FF55, 1.0f);
                }
                float yr = rot[0] * Mth.DEG_TO_RAD, pr = rot[1] * Mth.DEG_TO_RAD;
                Vec3 look = new Vec3(-Mth.sin(yr) * Mth.cos(pr), -Mth.sin(pr), Mth.cos(yr) * Mth.cos(pr));
                Gizmos.arrow(p, p.add(look.scale(1.5)), sel ? 0xFFFFFF00 : 0xFF66CCFF);
                Gizmos.billboardText((i + 1) + (k.attached ? " ⚓" : "") + (k.lookAt != null ? " ◎" : ""), p.add(0, 0.35, 0), TextGizmo.Style.forColorAndCentered(0xFFFFFFFF).withScale(0.6f));
            }
        } catch (IllegalStateException ignored) {
            // Нет активного сборщика гизмо (например, в момент загрузки мира)
        }
    }

    private static CameraKeyframe segmentAt(List<CameraKeyframe> kfs, double t) {
        CameraKeyframe seg = kfs.get(0);
        for (CameraKeyframe k : kfs) {
            if (k.timeMs <= t) seg = k;
            else break;
        }
        return seg;
    }
}
