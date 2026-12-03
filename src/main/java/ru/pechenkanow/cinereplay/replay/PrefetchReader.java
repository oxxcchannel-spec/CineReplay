package ru.pechenkanow.cinereplay.replay;

import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.net.PacketCodec;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayDeque;

/**
 * Чтение пакетов с упреждением: отдельный поток распаковывает файл и заранее декодирует игровые пакеты,
 * пока главный поток применяет предыдущие. Вход в реплей и перемотка заметно быстрее,
 * особенно на многоядерных процессорах.
 * <p>
 * Семантика peek/next/position такая же, как у {@link ReplayFile.PacketReader}.
 */
public class PrefetchReader implements Closeable {
    /** Сколько байт данных может лежать в очереди (ограничение памяти). */
    private static final long MAX_QUEUED_BYTES = 48L << 20;
    private static final int MAX_QUEUED_ENTRIES = 20_000;

    /** Запись + уже декодированный пакет (или null, если декодировать заранее не вышло). */
    public static final class Item {
        private final ReplayFile.Entry entry;
        private final long start;
        private volatile Decoded dec;

        Item(ReplayFile.Entry entry, long start, Decoded dec) {
            this.entry = entry;
            this.start = start;
            this.dec = dec;
        }

        public ReplayFile.Entry entry() {
            return entry;
        }

        public long start() {
            return start;
        }

        /** Заранее декодированный пакет, если он декодирован именно этим кодеком. */
        public Packet<?> decodedWith(ProtocolInfo<?> codec) {
            Decoded d = dec;
            return d != null && d.codec == codec ? d.packet : null;
        }
    }

    private record Decoded(Packet<?> packet, ProtocolInfo<?> codec) {
    }

    private final ReplayFile.PacketReader src;
    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private long queuedBytes;
    private boolean srcEof;
    private long endPosition;
    private volatile boolean closed;
    private Thread worker;
    private Item peeked;

    // Кодек для упреждающего декодирования; меняется главным потоком (после фазы конфигурации)
    private volatile ProtocolInfo<?> codec;
    private volatile int generation;

    public PrefetchReader(ReplayFile.PacketReader src) {
        this.src = src;
    }

    /** Пропустить поток до смещения. Только до первого чтения. */
    public void skipTo(long target) throws IOException {
        if (worker != null) throw new IllegalStateException("skipTo after start");
        src.skipTo(target);
    }

    /** Главный поток сообщает актуальный кодек игровых пакетов (после логина / переконфигурации). */
    public void setPlayCodec(ProtocolInfo<?> info) {
        if (info != codec) {
            codec = info;
            generation++;
        }
    }

    public int generation() {
        return generation;
    }

    private void ensureStarted() {
        if (worker != null) return;
        worker = new Thread(this::run, "CineReplay-Prefetch");
        worker.setDaemon(true);
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    private void run() {
        boolean decode = true;
        int lastGen = generation;
        try {
            while (!closed) {
                if (generation != lastGen) {
                    lastGen = generation;
                    decode = true; // главный поток выдал новый кодек - можно снова декодировать заранее
                    backfill();
                }
                // Ждём место в очереди
                boolean full;
                synchronized (this) {
                    while (!closed && generation == lastGen && (queuedBytes > MAX_QUEUED_BYTES || queue.size() >= MAX_QUEUED_ENTRIES)) {
                        wait(50);
                    }
                    if (closed) return;
                    full = queuedBytes > MAX_QUEUED_BYTES || queue.size() >= MAX_QUEUED_ENTRIES;
                }
                if (full) continue;
                long start = src.position();
                ReplayFile.Entry e = src.next();
                if (e == null) {
                    synchronized (this) {
                        srcEof = true;
                        endPosition = src.position();
                        notifyAll();
                    }
                    return;
                }
                if (e.kind() == ReplayFormat.KIND_CONFIG) decode = false; // реестры могут смениться
                Packet<?> p = null;
                ProtocolInfo<?> c = codec;
                if (decode && c != null && e.kind() == ReplayFormat.KIND_PLAY) {
                    try {
                        p = PacketCodec.decode(c, e.data());
                    } catch (Throwable t) {
                        p = null; // главный поток попробует сам и залогирует ошибку
                    }
                }
                synchronized (this) {
                    queue.addLast(new Item(e, start, p != null ? new Decoded(p, c) : null));
                    queuedBytes += e.data() == null ? 0 : e.data().length;
                    notifyAll();
                }
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable t) {
            CineReplay.LOGGER.warn("Ошибка упреждающего чтения реплея", t);
            synchronized (this) {
                srcEof = true;
                endPosition = src.position();
                notifyAll();
            }
        }
    }

    /**
     * Кодек появился (или сменился) - декодируем то, что уже лежит в очереди без декодирования,
     * вплоть до следующей фазы конфигурации (после неё реестры могут быть другими).
     */
    private void backfill() {
        ProtocolInfo<?> c = codec;
        if (c == null) return;
        Item[] items;
        synchronized (this) {
            items = queue.toArray(new Item[0]);
        }
        for (Item it : items) {
            if (closed || generation != lastBackfillGen(c)) return;
            byte kind = it.entry.kind();
            if (kind == ReplayFormat.KIND_CONFIG) return;
            if (kind != ReplayFormat.KIND_PLAY || it.dec != null) continue;
            try {
                it.dec = new Decoded(PacketCodec.decode(c, it.entry.data()), c);
            } catch (Throwable ignored) {
            }
        }
    }

    private int lastBackfillGen(ProtocolInfo<?> c) {
        return codec == c ? generation : -1;
    }

    /** Следующая запись без извлечения (null - конец файла). */
    public Item peekItem() {
        if (peeked != null) return peeked;
        ensureStarted();
        synchronized (this) {
            while (queue.isEmpty() && !srcEof && !closed) {
                try {
                    wait(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            Item it = queue.pollFirst();
            if (it != null) {
                queuedBytes -= it.entry().data() == null ? 0 : it.entry().data().length;
                notifyAll();
            }
            peeked = it;
            return it;
        }
    }

    public ReplayFile.Entry peek() {
        Item it = peekItem();
        return it == null ? null : it.entry();
    }

    public Item nextItem() {
        Item it = peekItem();
        peeked = null;
        return it;
    }

    /** Смещение начала следующей непрочитанной записи (для снимков). */
    public long position() {
        Item it = peekItem();
        if (it != null) return it.start();
        synchronized (this) {
            return endPosition;
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        synchronized (this) {
            notifyAll();
            queue.clear();
        }
        if (worker != null) {
            try {
                worker.join(500);
            } catch (InterruptedException ignored) {
            }
        }
        src.close();
    }
}
