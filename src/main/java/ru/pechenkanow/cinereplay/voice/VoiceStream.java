package ru.pechenkanow.cinereplay.voice;

import net.minecraft.client.sounds.AudioStream;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/**
 * Потоковый источник голоса для OpenAL с буфером против рывков (jitter buffer).
 * <p>
 * Как это работает:
 * <ul>
 *   <li>Пока накоплено меньше {@link #PREBUFFER} - отдаём тишину (буферизация).</li>
 *   <li>Потом отдаём звук непрерывно, кадр за кадром, без вставки пауз внутри речи.</li>
 *   <li>Если данные кончились (конец фразы) - плавно гасим и снова ждём буфер.</li>
 *   <li>На стыках речь/тишина короткие фейды - никаких щелчков.</li>
 * </ul>
 */
public class VoiceStream implements AudioStream {
    public static final int SAMPLE_RATE = 48000;
    /** Размер одного буфера OpenAL - 40 мс. */
    private static final int CHUNK = SAMPLE_RATE / 25;
    /** Сколько накопить перед началом фразы - 120 мс. */
    public static final int PREBUFFER = SAMPLE_RATE * 12 / 100;
    private static final int FADE = 96; // 2 мс
    private static final AudioFormat FORMAT = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);

    private final ArrayDeque<short[]> queue = new ArrayDeque<>();
    private int queuedSamples;
    private short[] current;
    private int currentPos;
    private boolean playing;
    private int silentChunks;
    private float lastSample;
    private int fadeIn;
    private volatile boolean closed;

    public synchronized void push(short[] pcm) {
        if (closed || pcm.length == 0) return;
        queue.add(pcm);
        queuedSamples += pcm.length;
        // Защита от разрастания (например, после рывка времени): держим не больше ~1.5 сек
        while (queuedSamples > SAMPLE_RATE * 3 / 2 && !queue.isEmpty()) {
            queuedSamples -= queue.poll().length;
        }
    }

    public synchronized void clear() {
        queue.clear();
        queuedSamples = 0;
        current = null;
        playing = false;
    }

    public synchronized int queuedSamples() {
        return queuedSamples + (current == null ? 0 : current.length - currentPos);
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public AudioFormat getFormat() {
        return FORMAT;
    }

    private short nextSample() {
        if (current == null || currentPos >= current.length) {
            current = queue.poll();
            currentPos = 0;
            if (current == null) return Short.MIN_VALUE; // маркер "нет данных"
            queuedSamples -= current.length;
        }
        return current[currentPos++];
    }

    @Override
    public synchronized ByteBuffer read(int size) {
        if (closed) return null;
        int available = queuedSamples();
        if (!playing && available >= PREBUFFER) {
            playing = true;
            silentChunks = 0;
            fadeIn = FADE;
        }
        if (!playing && available == 0) {
            // ~4 секунды полной тишины - заканчиваем звук, он пересоздастся при новой речи
            if (++silentChunks > 100) return null;
        }
        ByteBuffer buf = ByteBuffer.allocateDirect(CHUNK * 2).order(ByteOrder.LITTLE_ENDIAN);
        if (!playing) {
            // Тишина с плавным затуханием последнего значения (без щелчка)
            for (int i = 0; i < CHUNK; i++) {
                lastSample *= 0.95f;
                buf.putShort((short) lastSample);
            }
            buf.flip();
            return buf;
        }
        for (int i = 0; i < CHUNK; i++) {
            short s = nextSample();
            if (s == Short.MIN_VALUE && current == null) {
                // Данные кончились посреди буфера: гасим остаток и уходим в буферизацию
                playing = false;
                for (int j = i; j < CHUNK; j++) {
                    lastSample *= 0.9f;
                    buf.putShort((short) lastSample);
                }
                break;
            }
            float v = s;
            if (fadeIn > 0) {
                v *= 1f - fadeIn / (float) FADE;
                fadeIn--;
            }
            lastSample = v;
            buf.putShort((short) v);
        }
        buf.flip();
        return buf;
    }

    @Override
    public void close() {
        closed = true;
        synchronized (this) {
            queue.clear();
            queuedSamples = 0;
        }
    }
}
