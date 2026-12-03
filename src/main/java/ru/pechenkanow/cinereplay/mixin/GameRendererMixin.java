package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.render.VideoRenderer;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    /** Каждый кадр перед рендером: двигаем камеру реплея. */
    @Inject(method = "render", at = @At("HEAD"))
    private void cinereplay$beforeRender(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        ReplayHandler h = ReplayHandler.get();
        if (h != null) h.onFrame();
    }

    /** После рендера кадра: снимаем кадр для видео. */
    @Inject(method = "render", at = @At("TAIL"))
    private void cinereplay$afterRender(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        VideoRenderer r = VideoRenderer.get();
        if (r != null) r.onFrameRendered();
    }

    /** FOV камеры реплея (зум из клавиш или ключевых кадров). */
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void cinereplay$fov(Camera camera, float partialTick, boolean useFovSetting, CallbackInfoReturnable<Float> cir) {
        ReplayHandler h = ReplayHandler.get();
        if (h != null && useFovSetting && h.camera().fov() > 0) {
            cir.setReturnValue(h.camera().fov());
        }
    }
}
