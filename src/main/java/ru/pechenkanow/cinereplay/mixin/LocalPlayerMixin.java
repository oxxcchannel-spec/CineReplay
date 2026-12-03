package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    /** Взмах рукой своего игрока - в запись. */
    @Inject(method = "swing", at = @At("HEAD"))
    private void cinereplay$swing(InteractionHand hand, CallbackInfo ci) {
        Recorder rec = Recorder.get();
        if (rec.state() == Recorder.State.RECORDING && !ReplayHandler.isActive()) {
            rec.self().onSwing((LocalPlayer) (Object) this, hand, rec);
        }
    }

    /** В реплее локальный игрок - это камера, её двигаем мы сами каждый кадр. */
    @Inject(method = "aiStep", at = @At("HEAD"), cancellable = true)
    private void cinereplay$aiStep(CallbackInfo ci) {
        if (ReplayHandler.isActive() && (Object) this == Minecraft.getInstance().player) {
            ci.cancel();
        }
    }
}
