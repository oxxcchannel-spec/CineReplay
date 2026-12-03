package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * Звуки и эффекты, которые клиент проигрывает сам для своего игрока (сервер их ему не шлёт):
 * шаги, ломание блоков, трещины на блоке. Пишем их в реплей, чтобы было слышно и видно.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @org.spongepowered.asm.mixin.Unique
    private static boolean cinereplay$shouldRecord() {
        return CineConfig.get().recordLocalSounds && Recorder.get().state() == Recorder.State.RECORDING && !ReplayHandler.isActive();
    }

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V", at = @At("HEAD"))
    private void cinereplay$sound(Entity except, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source,
                                  float volume, float pitch, long seed, CallbackInfo ci) {
        if (except != null && except == Minecraft.getInstance().player && cinereplay$shouldRecord()) {
            Recorder.get().writeSynthetic(new ClientboundSoundPacket(sound, source, x, y, z, volume, pitch, seed));
        }
    }

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V", at = @At("HEAD"))
    private void cinereplay$soundEntity(Entity except, Entity target, Holder<SoundEvent> sound, SoundSource source,
                                        float volume, float pitch, long seed, CallbackInfo ci) {
        if (except != null && except == Minecraft.getInstance().player && cinereplay$shouldRecord()) {
            Recorder.get().writeSynthetic(new ClientboundSoundEntityPacket(sound, source, target, volume, pitch, seed));
        }
    }

    @Inject(method = "levelEvent", at = @At("HEAD"))
    private void cinereplay$levelEvent(Entity source, int type, BlockPos pos, int data, CallbackInfo ci) {
        if (source != null && source == Minecraft.getInstance().player && cinereplay$shouldRecord()) {
            Recorder.get().writeSynthetic(new ClientboundLevelEventPacket(type, pos, data, false));
        }
    }

    @Inject(method = "destroyBlockProgress", at = @At("HEAD"))
    private void cinereplay$destroyProgress(int breakerId, BlockPos pos, int progress, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && breakerId == mc.player.getId() && cinereplay$shouldRecord()) {
            Recorder.get().writeSynthetic(new ClientboundBlockDestructionPacket(breakerId, pos, progress));
        }
    }
}
