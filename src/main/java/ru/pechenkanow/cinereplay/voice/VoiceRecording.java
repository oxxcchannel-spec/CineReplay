package ru.pechenkanow.cinereplay.voice;

import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.VoiceFrame;
import ru.pechenkanow.cinereplay.record.Recorder;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

import java.util.UUID;

/**
 * Принимает голос от плагина SVC и отправляет его в запись.
 */
public final class VoiceRecording {
    private static boolean warned;

    private VoiceRecording() {
    }

    public static boolean shouldRecordOthers() {
        return CineConfig.get().recordVoice && Recorder.get().state() == Recorder.State.RECORDING
                && !Recorder.get().isPaused() && !ReplayHandler.isActive();
    }

    public static boolean shouldRecordOwn() {
        return CineConfig.get().recordOwnVoice && Recorder.get().state() == Recorder.State.RECORDING
                && !Recorder.get().isPaused() && !ReplayHandler.isActive();
    }

    public static void record(byte type, UUID channel, UUID entity, double x, double y, double z, float distance, boolean whisper, short[] pcm) {
        VoiceBridge.Opus opus = VoiceBridge.opus;
        if (opus == null) return;
        try {
            byte[] encoded = opus.encode(channel, pcm);
            if (encoded == null || encoded.length == 0) return;
            Recorder.get().writeVoice(new VoiceFrame(0, type, channel, entity, x, y, z, distance, whisper, encoded));
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                CineReplay.LOGGER.error("Ошибка записи голоса", t);
            }
        }
    }
}
