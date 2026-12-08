package ru.pechenkanow.cinereplay.camera;

/**
 * Ключевой кадр камеры на таймлайне реплея.
 */
public class CameraKeyframe {
    /** Время реплея, мс. */
    public long timeMs;
    /** Позиция (или смещение от цели, если attached). */
    public double x, y, z;
    public float yaw, pitch, roll;
    /** Угол обзора. */
    public float fov;
    /** Тип перехода от этого кадра к следующему. */
    public Ease ease = Ease.SMOOTH;
    /** Своя кривая (cubic-bezier, как в CSS): контрольные точки (x1,y1) и (x2,y2). */
    public float bx1 = 0.42f, by1 = 0f, bx2 = 0.58f, by2 = 1f;
    /** UUID сущности, на которую камера наводится в этом кадре (null - свой поворот). */
    public String lookAt;
    /** Позиция задана относительно цели lookAt (камера "едет" вместе с целью). */
    public boolean attached;
    /** Измерение, в котором поставлен кадр (overworld / the_nether / ...). null - старые кадры, любое. */
    public String dimension;
    /** Где была цель, когда кадр привязали (на случай, если цель потом не найдётся). */
    public double anchorX, anchorY, anchorZ;
    public boolean hasAnchor;

    public enum Ease {
        SMOOTH("Плавно"),
        LINEAR("Линейно"),
        EASE_IN("Разгон"),
        EASE_OUT("Торможение"),
        EASE_IN_OUT("Разгон+торможение"),
        CUSTOM("Своя кривая"),
        HOLD("Резко (стоп-кадр)");

        public final String title;

        Ease(String title) {
            this.title = title;
        }

        public int color() {
            return switch (this) {
                case SMOOTH -> 0xFFFF55FF;
                case LINEAR -> 0xFF55FFFF;
                case EASE_IN, EASE_OUT, EASE_IN_OUT -> 0xFFFFAA33;
                case CUSTOM -> 0xFF66FF66;
                case HOLD -> 0xFFAAAAAA;
            };
        }
    }

    /** Прогресс сегмента (0..1 по времени) -> прогресс движения (0..1). */
    public double easeProgress(double u) {
        u = Math.max(0, Math.min(1, u));
        Ease e = ease == null ? Ease.SMOOTH : ease;
        return switch (e) {
            case EASE_IN -> u * u * u;
            case EASE_OUT -> 1 - Math.pow(1 - u, 3);
            case EASE_IN_OUT -> u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2;
            case HOLD -> 0;
            case CUSTOM -> cubicBezier(u, bx1, by1, bx2, by2);
            default -> u;
        };
    }

    /** cubic-bezier(x1,y1,x2,y2): находим параметр s, при котором X(s)=u, и возвращаем Y(s). */
    public static double cubicBezier(double u, double x1, double y1, double x2, double y2) {
        double lo = 0, hi = 1, s = u;
        for (int i = 0; i < 30; i++) {
            s = (lo + hi) / 2;
            double x = bez(s, x1, x2);
            if (x < u) lo = s;
            else hi = s;
        }
        return bez(s, y1, y2);
    }

    private static double bez(double s, double p1, double p2) {
        double inv = 1 - s;
        return 3 * inv * inv * s * p1 + 3 * inv * s * s * p2 + s * s * s;
    }

    public CameraKeyframe() {
    }

    public CameraKeyframe(long timeMs, double x, double y, double z, float yaw, float pitch, float roll, float fov) {
        this.timeMs = timeMs;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.roll = roll;
        this.fov = fov;
    }

    public CameraKeyframe copy() {
        CameraKeyframe k = new CameraKeyframe(timeMs, x, y, z, yaw, pitch, roll, fov);
        k.ease = ease;
        k.bx1 = bx1;
        k.by1 = by1;
        k.bx2 = bx2;
        k.by2 = by2;
        k.lookAt = lookAt;
        k.attached = attached;
        k.dimension = dimension;
        k.anchorX = anchorX;
        k.anchorY = anchorY;
        k.anchorZ = anchorZ;
        k.hasAnchor = hasAnchor;
        return k;
    }
}
