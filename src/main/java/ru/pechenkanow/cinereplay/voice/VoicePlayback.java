package ru.pechenkanow.cinereplay.voice;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import ru.pechenkanow.cinereplay.CineConfig;
import ru.pechenkanow.cinereplay.format.VoiceFrame;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Воспроизводит записанный голос SVC в реплее через звуковой движок Minecraft,
 * с позиционированием по говорящему игроку. Работает без подключения к серверу SVC.
 */
public final class VoicePlayback {
    /** Насколько раньше отправлять голос в OpenAL, чтобы компенсировать буферизацию (мс). */
    private static final long LOOKAHEAD_MS = 330;
    private static final AtomicInteger STREAM_COUNTER = new AtomicInteger();
    private static final Map<Integer, VoiceStream> STREAMS = new ConcurrentHashMap<>();

    private final List<VoiceFrame> frames;
    private int index;
    private long lastTime = -1;
    private final Map<UUID, Speaker> speakers = new HashMap<>();

    public VoicePlayback(List<VoiceFrame> frames) {
        this.frames = frames;
    }

    public boolean hasVoice() {
        return !frames.isEmpty();
    }

    public List<VoiceFrame> frames() {
        return frames;
    }

    /** Поток для миксина SoundBufferLibrary. */
    public static VoiceStream streamFor(int number) {
        return STREAMS.get(number);
    }

    /** Сброс после перемотки. */
    public void seek(long timeMs) {
        stopAll();
        index = lowerBound(timeMs);
        lastTime = timeMs;
        VoiceBridge.Opus opus = VoiceBridge.opus;
        if (opus != null) opus.resetDecoders();
    }

    private int lowerBound(long t) {
        int lo = 0, hi = frames.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (frames.get(mid).timeMs < t) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    /**
     * Вызывается каждый тик реплея.
     *
     * @param timeMs текущее время реплея
     * @param play   false - пауза/перемотка/скорость не 1x (голос не играем, но индекс двигаем)
     */
    public void tick(long timeMs, boolean play) {
        if (frames.isEmpty()) return;
        if (timeMs < lastTime) {
            seek(timeMs);
        }
        lastTime = timeMs;
        VoiceBridge.Opus opus = VoiceBridge.opus;
        long until = timeMs + (play ? LOOKAHEAD_MS : 0);
        while (index < frames.size() && frames.get(index).timeMs <= until) {
            VoiceFrame f = frames.get(index++);
            if (!play || opus == null) continue;
            if (f.timeMs < timeMs - 1000) continue; // слишком старое (после рывка времени)
            short[] pcm;
            try {
                pcm = opus.decode(f.channelId, f.opus);
            } catch (Throwable t) {
                continue;
            }
            if (pcm == null || pcm.length == 0) continue;
            Speaker sp = speakers.computeIfAbsent(f.channelId, Speaker::new);
            sp.update(f);
            sp.push(pcm);
        }
    }

    public void stopAll() {
        for (Speaker sp : speakers.values()) sp.release();
        speakers.clear();
    }

    /** Один говорящий (канал SVC). */
    public static final class Speaker {
        private final UUID channel;
        private byte type;
        private UUID entity;
        private double x, y, z;
        private float distance = CineConfig.get().voiceDefaultDistance;
        private VoiceStream stream;
        private VoiceSoundInstance instance;
        private int streamNumber = -1;

        Speaker(UUID channel) {
            this.channel = channel;
        }

        void update(VoiceFrame f) {
            this.type = f.type;
            this.entity = f.entityId;
            this.x = f.x;
            this.y = f.y;
            this.z = f.z;
            if (f.distance > 0.5f) this.distance = f.distance;
        }

        void push(short[] pcm) {
            if (stream == null || stream.isClosed() || instance == null || instance.isStopped()
                    || !Minecraft.getInstance().getSoundManager().isActive(instance)) {
                release();
                stream = new VoiceStream();
                streamNumber = STREAM_COUNTER.incrementAndGet();
                STREAMS.put(streamNumber, stream);
                stream.push(pcm);
                instance = new VoiceSoundInstance(this, streamNumber);
                Minecraft.getInstance().getSoundManager().play(instance);
            } else {
                stream.push(pcm);
            }
        }

        void release() {
            if (instance != null) {
                Minecraft.getInstance().getSoundManager().stop(instance);
            }
            if (streamNumber >= 0) STREAMS.remove(streamNumber);
            if (stream != null) stream.close();
            stream = null;
            instance = null;
            streamNumber = -1;
        }

        public boolean isStatic() {
            return type == VoiceFrame.TYPE_STATIC;
        }

        public float distance() {
            return distance;
        }

        public VoiceStream stream() {
            return stream == null ? new VoiceStream() : stream;
        }

        public UUID channel() {
            return channel;
        }

        /** Текущая позиция источника: сущность или координаты из пакета. */
        public double[] position() {
            if (type == VoiceFrame.TYPE_ENTITY && entity != null) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level != null) {
                    Player p = mc.level.getPlayerByUUID(entity);
                    Entity e = p;
                    if (e == null) {
                        for (Entity en : mc.level.entitiesForRendering()) {
                            if (entity.equals(en.getUUID())) {
                                e = en;
                                break;
                            }
                        }
                    }
                    if (e != null) return new double[]{e.getX(), e.getEyeY(), e.getZ()};
                }
                return null;
            }
            return new double[]{x, y, z};
        }
    }
}
