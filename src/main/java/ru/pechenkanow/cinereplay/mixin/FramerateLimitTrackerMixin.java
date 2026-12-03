package ru.pechenkanow.cinereplay.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.render.VideoRenderer;

/**
 * Во время рендера видео снимаем ограничение FPS (лимит, "неактивное окно", AFK) -
 * кадры рисуются так быстро, как может компьютер.
 */
@Mixin(FramerateLimitTracker.class)
public abstract class FramerateLimitTrackerMixin {
    @Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
    private void cinereplay$unlimited(CallbackInfoReturnable<Integer> cir) {
        if (VideoRenderer.isRendering()) cir.setReturnValue(260);
    }
}
