package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/** Скрытие ников в реплее (вкладка "Мир" в редакторе). */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity, S extends EntityRenderState> {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void cinereplay$hideName(T entity, S state, float partial, CallbackInfo ci) {
        ReplayHandler h = ReplayHandler.get();
        if (h != null && h.path().env.hideNametags) state.nameTag = null;
    }
}
