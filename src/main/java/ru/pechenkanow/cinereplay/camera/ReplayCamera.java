package ru.pechenkanow.cinereplay.camera;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineKeys;

/**
 * Камера реплея. Двигается каждый кадр (а не каждый тик), поэтому плавная
 * при любой скорости, на паузе и в замедлении.
 * Режимы: свободная, облёт вокруг цели, следование за целью. Плюс крен, FOV и траектория из кадров.
 */
public class ReplayCamera {
    public enum Mode {
        FREE("Свободная"),
        ORBIT("Облёт цели"),
        FOLLOW("Следовать за целью");

        public final String title;

        Mode(String title) {
            this.title = title;
        }
    }

    private double x, y, z;
    private float roll;
    /** 0 = FOV из настроек. */
    private float fov;
    private Vec3 velocity = Vec3.ZERO;
    private long lastNanos;
    private boolean initialized;
    private boolean followingPath;
    private float pathYaw, pathPitch;

    private Mode mode = Mode.FREE;
    private int targetId = Integer.MIN_VALUE;
    private double orbitDistance = 6.0;
    private Vec3 followOffset = new Vec3(0, 2, -4);
    /** Внешний флаг: в редакторе зажата ПКМ - клавиши управляют камерой. */
    private boolean editorControl;

    public void reset() {
        initialized = false;
        roll = 0;
        fov = 0;
        velocity = Vec3.ZERO;
        followingPath = false;
        mode = Mode.FREE;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public float roll() {
        return roll;
    }

    public float fov() {
        return fov;
    }

    public void setRoll(float roll) {
        this.roll = roll;
    }

    public void setFov(float fov) {
        this.fov = fov;
    }

    public boolean isFollowingPath() {
        return followingPath;
    }

    public Mode mode() {
        return mode;
    }

    public double orbitDistance() {
        return orbitDistance;
    }

    public void setOrbitDistance(double d) {
        this.orbitDistance = Mth.clamp(d, 1.0, 200.0);
    }

    public void setEditorControl(boolean b) {
        this.editorControl = b;
    }

    /** Включить режим; для облёта/следования нужна цель. */
    public void setMode(Mode m, Entity target) {
        Minecraft mc = Minecraft.getInstance();
        if (m != Mode.FREE && target == null) m = Mode.FREE;
        this.mode = m;
        if (target != null) this.targetId = target.getId();
        if (mc.player != null && mc.getCameraEntity() != mc.player) mc.setCameraEntity(mc.player);
        if (target != null) {
            Vec3 tp = target.position();
            if (m == Mode.FOLLOW) {
                followOffset = new Vec3(x - tp.x, y - tp.y, z - tp.z);
                if (followOffset.lengthSqr() > 400) followOffset = new Vec3(0, 2, -4);
            } else if (m == Mode.ORBIT) {
                double d = Math.sqrt((x - tp.x) * (x - tp.x) + (y - tp.y) * (y - tp.y) + (z - tp.z) * (z - tp.z));
                orbitDistance = Mth.clamp(d, 2, 30);
            }
        }
        velocity = Vec3.ZERO;
    }

    public Entity target() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null || targetId == Integer.MIN_VALUE ? null : mc.level.getEntity(targetId);
    }

    /** Эффективный FOV (для ключевых кадров). */
    public float effectiveFov() {
        return fov > 0 ? fov : Minecraft.getInstance().options.fov().get();
    }

    public void teleport(double x, double y, double z, float yaw, float pitch) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.initialized = true;
        this.velocity = Vec3.ZERO;
        if (mode != Mode.FREE) mode = Mode.FREE;
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            setRot(p, yaw, pitch);
            apply(p);
        }
    }

    private static void setRot(LocalPlayer p, float yaw, float pitch) {
        p.setYRot(yaw);
        p.setXRot(pitch);
        p.yRotO = yaw;
        p.xRotO = pitch;
        p.setYHeadRot(yaw);
    }

    /** Применить состояние траектории (из CameraPath.sample). */
    public void applyPathSample(double[] s) {
        followingPath = true;
        this.x = s[0];
        this.y = s[1];
        this.z = s[2];
        this.pathYaw = (float) s[3];
        this.pathPitch = (float) s[4];
        this.roll = (float) s[5];
        this.fov = (float) s[6];
        this.initialized = true;
        LocalPlayer p = Minecraft.getInstance().player;
        if (p != null) {
            setRot(p, pathYaw, pathPitch);
            apply(p);
        }
    }

    public void stopFollowingPath() {
        followingPath = false;
    }

    /** Поворот мышью из редактора (ПКМ + движение мыши). */
    public void mouseLook(double dxPixels, double dyPixels) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null) return;
        double s = mc.options.sensitivity().get() * 0.6 + 0.2;
        double f = s * s * s * 8.0;
        p.turn(dxPixels * f, dyPixels * f);
    }

    /** Колёсико в редакторе с зажатой ПКМ - скорость полёта / дистанция облёта. */
    public void scroll(double amount) {
        if (mode == Mode.ORBIT) {
            setOrbitDistance(orbitDistance * (amount > 0 ? 0.9 : 1.1));
            return;
        }
        CineConfig cfg = CineConfig.get();
        cfg.cameraSpeed = Mth.clamp(cfg.cameraSpeed * (amount > 0 ? 1.15f : 1 / 1.15f), 0.5f, 200f);
    }

    /** Нажата ли клавиша: обычный способ или напрямую с клавиатуры, когда открыт редактор. */
    private boolean down(KeyMapping km, boolean allowInput) {
        if (!allowInput) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen == null) return km.isDown();
        if (!editorControl) return false;
        InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(km);
        if (key.getType() != InputConstants.Type.KEYSYM || key.getValue() < 0) return false;
        return InputConstants.isKeyDown(mc.getWindow(), key.getValue());
    }

    /**
     * Вызывается каждый кадр перед рендером.
     *
     * @param allowInput можно ли читать клавиши
     */
    public void onFrame(boolean allowInput) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        long now = System.nanoTime();
        float dt = lastNanos == 0 ? 0 : Math.min(0.1f, (now - lastNanos) / 1.0E9f);
        lastNanos = now;
        if (p == null) return;
        if (!initialized) {
            x = p.getX();
            y = p.getY();
            z = p.getZ();
            initialized = true;
        }

        Entity camEntity = mc.getCameraEntity();
        if (camEntity != null && camEntity != p) {
            // Смотрим глазами другой сущности - держимся рядом
            x = camEntity.getX();
            y = camEntity.getY();
            z = camEntity.getZ();
            apply(p);
            return;
        }
        if (followingPath) {
            apply(p);
            return;
        }

        CineConfig cfg = CineConfig.get();
        if (down(CineKeys.ROLL_LEFT, allowInput)) roll -= cfg.rollStep * dt;
        if (down(CineKeys.ROLL_RIGHT, allowInput)) roll += cfg.rollStep * dt;
        if (down(CineKeys.FOV_IN, allowInput)) fov = Mth.clamp(effectiveFov() - cfg.fovStep * dt, 5f, 170f);
        if (down(CineKeys.FOV_OUT, allowInput)) fov = Mth.clamp(effectiveFov() + cfg.fovStep * dt, 5f, 170f);

        double fwd = 0, strafe = 0, up = 0;
        if (down(mc.options.keyUp, allowInput)) fwd += 1;
        if (down(mc.options.keyDown, allowInput)) fwd -= 1;
        if (down(mc.options.keyLeft, allowInput)) strafe += 1;
        if (down(mc.options.keyRight, allowInput)) strafe -= 1;
        if (down(mc.options.keyJump, allowInput)) up += 1;
        if (down(mc.options.keyShift, allowInput)) up -= 1;
        boolean fast = down(mc.options.keySprint, allowInput);

        float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Entity target = target();
        if (mode != Mode.FREE && (target == null || target.isRemoved())) {
            mode = Mode.FREE;
            target = null;
        }

        if (mode == Mode.ORBIT && target != null) {
            double speedMul = fast ? cfg.cameraSpeedMultiplierFast : 1.0;
            orbitDistance = Mth.clamp(orbitDistance - fwd * dt * Math.max(2.0, orbitDistance) * speedMul, 1.0, 200.0);
            // A/D - вращение вокруг цели
            p.setYRot(p.getYRot() + (float) (-strafe * 60.0 * dt * speedMul));
            p.yRotO = p.getYRot();
            Vec3 eye = target.getEyePosition(partial);
            float yawRad = p.getYRot() * Mth.DEG_TO_RAD, pitchRad = p.getXRot() * Mth.DEG_TO_RAD;
            Vec3 look = new Vec3(-Mth.sin(yawRad) * Mth.cos(pitchRad), -Mth.sin(pitchRad), Mth.cos(yawRad) * Mth.cos(pitchRad));
            Vec3 camEye = eye.subtract(look.scale(orbitDistance));
            x = camEye.x;
            y = camEye.y - p.getEyeHeight();
            z = camEye.z;
            apply(p);
            return;
        }

        if (mode == Mode.FOLLOW && target != null) {
            double speed = cfg.cameraSpeed * 0.5 * (fast ? cfg.cameraSpeedMultiplierFast : 1.0);
            float yawRad = p.getYRot() * Mth.DEG_TO_RAD;
            Vec3 fwdV = new Vec3(-Mth.sin(yawRad), 0, Mth.cos(yawRad));
            Vec3 left = new Vec3(Mth.cos(yawRad), 0, Mth.sin(yawRad));
            followOffset = followOffset.add(fwdV.scale(fwd * speed * dt)).add(left.scale(strafe * speed * dt)).add(0, up * speed * dt, 0);
            Vec3 tp = target.getPosition(partial);
            x = tp.x + followOffset.x;
            y = tp.y + followOffset.y;
            z = tp.z + followOffset.z;
            apply(p);
            return;
        }

        // Свободный полёт
        float speedFactor = Math.max(0.05f, p.getAbilities().getFlyingSpeed() / 0.05f); // колесо мыши в спектаторе
        double speed = cfg.cameraSpeed * speedFactor * (fast ? cfg.cameraSpeedMultiplierFast : 1.0);
        float yawRad = p.getYRot() * Mth.DEG_TO_RAD;
        float pitchRad = p.getXRot() * Mth.DEG_TO_RAD;
        Vec3 forward = new Vec3(-Mth.sin(yawRad) * Mth.cos(pitchRad), -Mth.sin(pitchRad), Mth.cos(yawRad) * Mth.cos(pitchRad));
        Vec3 left = new Vec3(Mth.cos(yawRad), 0, Mth.sin(yawRad));
        Vec3 wish = forward.scale(fwd).add(left.scale(strafe)).add(0, up, 0);
        if (wish.lengthSqr() > 1) wish = wish.normalize();
        Vec3 targetVel = wish.scale(speed);
        if (cfg.cameraSmoothing) {
            double s = Mth.clamp(cfg.cameraSmoothness, 0.0, 0.97);
            double k = 1.0 - Math.pow(s, dt * 60.0);
            velocity = velocity.add(targetVel.subtract(velocity).scale(k));
        } else {
            velocity = targetVel;
        }
        x += velocity.x * dt;
        y += velocity.y * dt;
        z += velocity.z * dt;
        apply(p);
    }

    /** Ставит игрока-камеру ровно в нашу позицию (и "старую" тоже, чтобы не было интерполяции). */
    private void apply(LocalPlayer p) {
        p.setPos(x, y, z);
        p.xo = x;
        p.yo = y;
        p.zo = z;
        p.xOld = x;
        p.yOld = y;
        p.zOld = z;
        p.setDeltaMovement(Vec3.ZERO);
        if (followingPath) {
            p.setYRot(pathYaw);
            p.setXRot(pathPitch);
            p.yRotO = pathYaw;
            p.xRotO = pathPitch;
        }
    }
}
