package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * Скорость реплея = скорость клиентских тиков (в обе стороны: и быстрее, и медленнее 20 TPS).
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "getTickTargetMillis", at = @At("HEAD"), cancellable = true)
    private void cinereplay$tickTarget(float defaultMs, CallbackInfoReturnable<Float> cir) {
        ReplayHandler h = ReplayHandler.get();
        if (h != null && ((Minecraft) (Object) this).level != null) {
            cir.setReturnValue(h.tickTargetMillis());
        }
    }
}
