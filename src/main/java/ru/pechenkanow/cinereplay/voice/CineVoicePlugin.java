package ru.pechenkanow.cinereplay.voice;

import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.ClientSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import net.minecraft.client.Minecraft;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.VoiceFrame;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Плагин для Simple Voice Chat. Загружается самим SVC через entrypoint "voicechat".
 * Перехватывает уже декодированный звук других игроков и свой микрофон.
 */
public class CineVoicePlugin implements VoicechatPlugin {
    private static final UUID ZERO = new UUID(0, 0);
    private VoicechatApi api;
    private final Map<UUID, OpusEncoder> encoders = new ConcurrentHashMap<>();
    private final Map<UUID, OpusDecoder> decoders = new ConcurrentHashMap<>();

    @Override
    public String getPluginId() {
        return CineReplay.MOD_ID;
    }

    @Override
    public void initialize(VoicechatApi api) {
        this.api = api;
        VoiceBridge.opus = new VoiceBridge.Opus() {
            @Override
            public byte[] encode(UUID channel, short[] pcm) {
                OpusEncoder enc = encoders.computeIfAbsent(channel, c -> CineVoicePlugin.this.api.createEncoder());
                synchronized (enc) {
                    return enc.encode(pcm);
                }
            }

            @Override
            public short[] decode(UUID channel, byte[] data) {
                OpusDecoder dec = decoders.computeIfAbsent(channel, c -> CineVoicePlugin.this.api.createDecoder());
                synchronized (dec) {
                    return dec.decode(data);
                }
            }

            @Override
            public void resetDecoders() {
                for (OpusDecoder d : decoders.values()) {
                    try {
                        d.close();
                    } catch (Throwable ignored) {
                    }
                }
                decoders.clear();
            }

            @Override
            public void closeEncoders() {
                for (OpusEncoder e : encoders.values()) {
                    try {
                        e.close();
                    } catch (Throwable ignored) {
                    }
                }
                encoders.clear();
            }
        };
        CineReplay.LOGGER.info("Simple Voice Chat найден - запись голоса включена");
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, this::onEntitySound);
        registration.registerEvent(ClientReceiveSoundEvent.LocationalSound.class, this::onLocationalSound);
        registration.registerEvent(ClientReceiveSoundEvent.StaticSound.class, this::onStaticSound);
        registration.registerEvent(ClientSoundEvent.class, this::onOwnSound);
    }

    private void onEntitySound(ClientReceiveSoundEvent.EntitySound e) {
        short[] pcm = e.getRawAudio();
        if (pcm == null || pcm.length == 0 || !VoiceRecording.shouldRecordOthers()) return;
        VoiceRecording.record(VoiceFrame.TYPE_ENTITY, e.getId(), e.getEntityId(), 0, 0, 0, e.getDistance(), e.isWhispering(), pcm);
    }

    private void onLocationalSound(ClientReceiveSoundEvent.LocationalSound e) {
        short[] pcm = e.getRawAudio();
        if (pcm == null || pcm.length == 0 || !VoiceRecording.shouldRecordOthers()) return;
        Position p = e.getPosition();
        VoiceRecording.record(VoiceFrame.TYPE_LOCATIONAL, e.getId(), ZERO, p.getX(), p.getY(), p.getZ(), e.getDistance(), false, pcm);
    }

    private void onStaticSound(ClientReceiveSoundEvent.StaticSound e) {
        short[] pcm = e.getRawAudio();
        if (pcm == null || pcm.length == 0 || !VoiceRecording.shouldRecordOthers()) return;
        VoiceRecording.record(VoiceFrame.TYPE_STATIC, e.getId(), ZERO, 0, 0, 0, 0, false, pcm);
    }

    private void onOwnSound(ClientSoundEvent e) {
        short[] pcm = e.getRawAudio();
        if (pcm == null || pcm.length == 0 || !VoiceRecording.shouldRecordOwn()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID self = mc.player.getUUID();
        VoiceRecording.record(VoiceFrame.TYPE_ENTITY, self, self, 0, 0, 0, (float) api.getVoiceChatDistance(), false, pcm);
    }
}
