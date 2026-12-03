package ru.pechenkanow.cinereplay.render;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.pechenkanow.cinereplay.format.VoiceFrame;
import ru.pechenkanow.cinereplay.voice.VoiceBridge;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Сводит голос SVC в стерео-дорожку WAV во время рендера видео
 * (с затуханием по расстоянию до камеры и панорамой лево/право).
 */
public class VoiceMixer {
    private static final int RATE = 48000;
    private final List<VoiceFrame> frames;
    private final long startMs;
    private int index;
    private float[] left = new float[RATE * 60];
    private float[] right = new float[RATE * 60];
    private int maxSample;

    public VoiceMixer(List<VoiceFrame> frames, long startMs) {
        this.frames = frames;
        this.startMs = startMs;
        int lo = 0, hi = frames.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (frames.get(mid).timeMs < startMs) lo = mid + 1;
            else hi = mid;
        }
        this.index = lo;
        VoiceBridge.Opus opus = VoiceBridge.opus;
        if (opus != null) opus.resetDecoders();
    }

    /** Состояние одного говорящего: куда класть следующий кадр и текущая громкость (для плавности). */
    private static final class Chan {
        long nextSample = Long.MIN_VALUE;
        float gl = -1, gr = -1;
    }

    private final java.util.Map<UUID, Chan> chans = new java.util.HashMap<>();

    /**
     * Добавить голос, начавшийся до времени replayTimeMs.
     * Кадры одного говорящего кладутся подряд (без дыр и наложений из-за сетевого "дрожания"
     * при записи), громкость и панорама меняются плавно внутри кадра.
     */
    public void advanceTo(long replayTimeMs, Vec3 camPos, float camYaw) {
        VoiceBridge.Opus opus = VoiceBridge.opus;
        while (index < frames.size() && frames.get(index).timeMs <= replayTimeMs) {
            VoiceFrame f = frames.get(index++);
            if (opus == null) continue;
            short[] pcm;
            try {
                pcm = opus.decode(f.channelId, f.opus);
            } catch (Throwable t) {
                continue;
            }
            if (pcm == null || pcm.length == 0) continue;
            float gl = 1f, gr = 1f;
            if (f.type != VoiceFrame.TYPE_STATIC) {
                Vec3 src = sourcePos(f);
                if (src == null) {
                    gl = gr = 0;
                } else {
                    double d = src.distanceTo(camPos);
                    float dist = f.distance > 0.5f ? f.distance : 48f;
                    float g = (float) Math.max(0, 1.0 - d / dist);
                    double dx = src.x - camPos.x, dz = src.z - camPos.z;
                    double angleToSrc = Math.toDegrees(Math.atan2(-dx, dz));
                    double rel = Math.toRadians(angleToSrc - camYaw);
                    float pan = (float) Math.sin(rel) * 0.8f; // не до упора - естественнее
                    gl = g * (float) Math.sqrt(0.5 * (1 - pan));
                    gr = g * (float) Math.sqrt(0.5 * (1 + pan));
                }
            }
            Chan ch = chans.computeIfAbsent(f.channelId, k -> new Chan());
            long wanted = (f.timeMs - startMs) * RATE / 1000L;
            long start;
            // В пределах 150 мс от ожидаемого - продолжаем фразу вплотную
            if (ch.nextSample != Long.MIN_VALUE && Math.abs(wanted - ch.nextSample) < RATE * 15 / 100) {
                start = ch.nextSample;
            } else {
                start = wanted;
                ch.gl = gl;
                ch.gr = gr;
            }
            ch.nextSample = start + pcm.length;
            if (start < 0 || start > Integer.MAX_VALUE - pcm.length) continue;
            float gl0 = ch.gl < 0 ? gl : ch.gl, gr0 = ch.gr < 0 ? gr : ch.gr;
            ch.gl = gl;
            ch.gr = gr;
            int st = (int) start;
            ensure(st + pcm.length);
            for (int i = 0; i < pcm.length; i++) {
                float k = i / (float) pcm.length;
                float s = pcm[i] / 32768f;
                left[st + i] += s * (gl0 + (gl - gl0) * k);
                right[st + i] += s * (gr0 + (gr - gr0) * k);
            }
            maxSample = Math.max(maxSample, st + pcm.length);
        }
    }

    private Vec3 sourcePos(VoiceFrame f) {
        if (f.type == VoiceFrame.TYPE_LOCATIONAL) return new Vec3(f.x, f.y, f.z);
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        UUID id = f.entityId;
        Entity e = mc.level.getPlayerByUUID(id);
        if (e == null) {
            for (Entity en : mc.level.entitiesForRendering()) {
                if (id.equals(en.getUUID())) {
                    e = en;
                    break;
                }
            }
        }
        return e == null ? null : e.getEyePosition();
    }

    private void ensure(int n) {
        if (n <= left.length) return;
        int size = Math.max(n, left.length * 2);
        float[] l = new float[size], r = new float[size];
        System.arraycopy(left, 0, l, 0, left.length);
        System.arraycopy(right, 0, r, 0, right.length);
        left = l;
        right = r;
    }

    public boolean isEmpty() {
        return maxSample == 0;
    }

    /** Записывает WAV длиной durationMs (тишина в конце, если нужно). */
    public void writeWav(Path out, long durationMs) throws IOException {
        int samples = (int) (durationMs * RATE / 1000L);
        ensure(samples);
        int dataLen = samples * 4;
        try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(out), 1 << 16)) {
            ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            h.put("RIFF".getBytes()).putInt(36 + dataLen).put("WAVE".getBytes());
            h.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 2).putInt(RATE)
                    .putInt(RATE * 4).putShort((short) 4).putShort((short) 16);
            h.put("data".getBytes()).putInt(dataLen);
            os.write(h.array());
            ByteBuffer b = ByteBuffer.allocate(4096 * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < samples; i++) {
                b.putShort(clip(left[i]));
                b.putShort(clip(right[i]));
                if (!b.hasRemaining()) {
                    os.write(b.array(), 0, b.position());
                    b.clear();
                }
            }
            os.write(b.array(), 0, b.position());
        }
    }

    private static short clip(float v) {
        // Мягкое ограничение, чтобы несколько голосов не хрипели
        float a = Math.abs(v);
        float x = a < 0.8f ? v : Math.signum(v) * (0.8f + 0.2f * (float) Math.tanh((a - 0.8f) / 0.2f));
        return (short) Math.round(Math.max(-1f, Math.min(1f, x)) * 32767f);
    }
}
