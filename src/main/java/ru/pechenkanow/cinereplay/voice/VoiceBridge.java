package ru.pechenkanow.cinereplay.voice;

import java.util.UUID;

/**
 * Прослойка между модом и Simple Voice Chat.
 * Если SVC не установлен, {@link #opus} остаётся null и всё голосовое просто отключается.
 */
public final class VoiceBridge {
    public interface Opus {
        byte[] encode(UUID channel, short[] pcm);

        short[] decode(UUID channel, byte[] data);

        void resetDecoders();

        void closeEncoders();
    }

    public static volatile Opus opus;

    private VoiceBridge() {
    }

    public static boolean available() {
        return opus != null;
    }
}
