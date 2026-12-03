package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * Крен камеры (roll) в реплее.
 */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow @Final private Quaternionf rotation;
    @Shadow @Final private Vector3f forwards;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;
    @Shadow private float xRot;
    @Shadow private float yRot;

    @Inject(method = "setup", at = @At("TAIL"))
    private void cinereplay$roll(Level level, Entity entity, boolean detached, boolean mirror, float partialTick, CallbackInfo ci) {
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return;
        float roll = h.camera().roll();
        if (roll == 0f || detached) return;
        float deg = (float) (Math.PI / 180.0);
        this.rotation.rotationYXZ((float) Math.PI - this.yRot * deg, -this.xRot * deg, roll * deg);
        new Vector3f(0.0F, 0.0F, -1.0F).rotate(this.rotation, this.forwards);
        new Vector3f(0.0F, 1.0F, 0.0F).rotate(this.rotation, this.up);
        new Vector3f(-1.0F, 0.0F, 0.0F).rotate(this.rotation, this.left);
    }
}
