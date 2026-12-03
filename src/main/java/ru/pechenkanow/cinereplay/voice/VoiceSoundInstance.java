package ru.pechenkanow.cinereplay.voice;

import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;

/**
 * Звук голоса одного говорящего. Поток данных подставляется миксином в SoundBufferLibrary.getStream
 * по идентификатору вида cinereplay:voice/<номер>.
 */
public class VoiceSoundInstance extends AbstractTickableSoundInstance {
    private final VoicePlayback.Speaker speaker;
    private final Identifier soundId;

    public VoiceSoundInstance(VoicePlayback.Speaker speaker, int streamNumber) {
        super(net.minecraft.sounds.SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath(CineReplay.MOD_ID, "voice")),
                SoundSource.VOICE, RandomSource.create());
        this.speaker = speaker;
        this.soundId = Identifier.fromNamespaceAndPath(CineReplay.MOD_ID, "voice/" + streamNumber);
        this.looping = false;
        this.delay = 0;
        this.volume = Math.max(0.0f, CineConfig.get().voiceVolume);
        this.pitch = 1.0f;
        if (speaker.isStatic()) {
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.x = 0;
            this.y = 0;
            this.z = 0;
        } else {
            this.relative = false;
            this.attenuation = SoundInstance.Attenuation.LINEAR;
            updatePos();
        }
    }

    @Override
    public WeighedSoundEvents resolve(SoundManager manager) {
        int dist = Math.max(1, Math.round(speaker.distance()));
        this.sound = new Sound(soundId, ConstantFloat.of(1.0f), ConstantFloat.of(1.0f), 1, Sound.Type.FILE, true, false, dist);
        return new WeighedSoundEvents(soundId, null);
    }

    private void updatePos() {
        double[] p = speaker.position();
        if (p != null) {
            this.x = p[0];
            this.y = p[1];
            this.z = p[2];
        }
    }

    @Override
    public void tick() {
        if (speaker.stream().isClosed()) {
            stop();
            return;
        }
        this.volume = Math.max(0.0f, CineConfig.get().voiceVolume);
        if (!speaker.isStatic()) updatePos();
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }
}
