package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.voice.VoicePlayback;
import ru.pechenkanow.cinereplay.voice.VoiceStream;

import java.util.concurrent.CompletableFuture;

/**
 * Подставляет поток голоса SVC вместо .ogg файла для звуков cinereplay:voice/N.
 */
@Mixin(SoundBufferLibrary.class)
public abstract class SoundBufferLibraryMixin {
    @Inject(method = "getStream", at = @At("HEAD"), cancellable = true)
    private void cinereplay$voiceStream(Identifier id, boolean looping, CallbackInfoReturnable<CompletableFuture<AudioStream>> cir) {
        if (!CineReplay.MOD_ID.equals(id.getNamespace())) return;
        String path = id.getPath(); // sounds/voice/<n>.ogg
        if (!path.startsWith("sounds/voice/")) return;
        try {
            int n = Integer.parseInt(path.substring("sounds/voice/".length(), path.length() - ".ogg".length()));
            VoiceStream s = VoicePlayback.streamFor(n);
            if (s != null) {
                cir.setReturnValue(CompletableFuture.completedFuture(s));
            } else {
                cir.setReturnValue(CompletableFuture.completedFuture(new VoiceStream()));
            }
        } catch (NumberFormatException ignored) {
        }
    }
}
