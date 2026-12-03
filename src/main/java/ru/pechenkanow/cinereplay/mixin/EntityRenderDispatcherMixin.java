package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/** Скрытие игроков и сущностей в реплее: общая точка для всех видов сущностей. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void cinereplay$hide(E entity, Frustum frustum, double x, double y, double z, CallbackInfoReturnable<Boolean> cir) {
        ReplayHandler h = ReplayHandler.get();
        if (h == null) return;
        var env = h.path().env;
        if (!env.anyHidden()) return;
        if (env.hides(entity, h.recordedPlayer())) cir.setReturnValue(false);
    }
}
