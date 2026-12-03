package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.render.VideoRenderer;

/**
 * Во время рендера видео время идёт строго фиксированными шагами (1/FPS),
 * независимо от того, как быстро компьютер рисует кадры.
 */
@Mixin(DeltaTracker.Timer.class)
public abstract class DeltaTrackerTimerMixin {
    @Shadow private float deltaTicks;
    @Shadow private float deltaTickResidual;
    @Shadow private float realtimeDeltaTicks;
    @Shadow private long lastMs;
    @Shadow private long lastUiMs;

    @Inject(method = "advanceTime", at = @At("HEAD"), cancellable = true)
    private void cinereplay$fixedStep(long timeMs, boolean advanceGameTime, CallbackInfoReturnable<Integer> cir) {
        VideoRenderer r = VideoRenderer.get();
        if (r == null) return;
        float[] adv = r.advance();
        this.lastMs = timeMs;
        this.lastUiMs = timeMs;
        this.realtimeDeltaTicks = adv[2];
        if (!advanceGameTime) {
            cir.setReturnValue(0);
            return;
        }
        this.deltaTicks = adv[2];
        this.deltaTickResidual = adv[1];
        cir.setReturnValue((int) adv[0]);
    }
}
