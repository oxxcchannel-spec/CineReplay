package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * На паузе реплея замораживаем вообще всех, включая записанных игроков (кроме камеры).
 */
@Mixin(TickRateManager.class)
public abstract class TickRateManagerMixin {
    @Inject(method = "isEntityFrozen", at = @At("HEAD"), cancellable = true)
    private void cinereplay$freezeAll(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (!ReplayHandler.isActive()) return;
        TickRateManager self = (TickRateManager) (Object) this;
        if (!self.runsNormally() && entity != Minecraft.getInstance().player) {
            cir.setReturnValue(true);
        }
    }
}
