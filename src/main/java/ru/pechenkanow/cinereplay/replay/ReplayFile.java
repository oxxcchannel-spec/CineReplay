package ru.pechenkanow.cinereplay.replay;

import ru.pechenkanow.cinereplay.format.ReplayFormat;
import ru.pechenkanow.cinereplay.format.ReplayMeta;
import ru.pechenkanow.cinereplay.format.VoiceFrame;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Чтение файла реплея .crp.
 */
public class ReplayFile implements Closeable {
    private final Path path;
    private final ZipFile zip;
    private final ReplayMeta meta;

    public ReplayFile(Path path) throws IOException {
        this.path = path;
        this.zip = new ZipFile(path.toFile());
        ZipEntry metaEntry = zip.getEntry(ReplayFormat.ENTRY_META);
        if (metaEntry == null) throw new IOException("В файле нет meta.json");
        try (InputStream in = zip.getInputStream(metaEntry)) {
            this.meta = ReplayMeta.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Только meta.json, без открытия всего файла надолго. */
    public static ReplayMeta readMeta(Path path) throws IOException {
        try (ZipFile z = new ZipFile(path.toFile())) {
            ZipEntry e = z.getEntry(ReplayFormat.ENTRY_META);
            if (e == null) throw new IOException("no meta");
            try (InputStream in = z.getInputStream(e)) {
                return ReplayMeta.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    public Path path() {
        return path;
    }

    public ReplayMeta meta() {
        return meta;
    }

    public PacketReader openPackets() throws IOException {
        ZipEntry e = zip.getEntry(ReplayFormat.ENTRY_PACKETS);
        if (e == null) throw new IOException("В файле нет packets.bin");
        return new PacketReader(new DataInputStream(new BufferedInputStream(zip.getInputStream(e), 1 << 16)));
    }

    public List<VoiceFrame> readVoice() {
        List<VoiceFrame> out = new ArrayList<>();
        ZipEntry e = zip.getEntry(ReplayFormat.ENTRY_VOICE);
        if (e == null) return out;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(zip.getInputStream(e), 1 << 16))) {
            while (true) {
                out.add(VoiceFrame.read(in));
            }
        } catch (EOFException ignored) {
        } catch (IOException ex) {
            ru.pechenkanow.cinereplay.CineReplay.LOGGER.warn("Голос прочитан не полностью: {}", ex.toString());
        }
        out.sort(Comparator.comparingLong(f -> f.timeMs));
        return out;
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    /** Одна запись из packets.bin. */
    public record Entry(long timeMs, byte kind, byte[] data) {
    }

    public static class PacketReader implements Closeable {
        private final DataInputStream in;
        private Entry peeked;
        private long peekedStart;
        private boolean eof;
        /** Сколько байт потока прочитано (конец последней считанной записи). */
        private long offset;

        PacketReader(DataInputStream in) {
            this.in = in;
        }

        /** Смещение начала следующей непрочитанной записи. */
        public long position() {
            return peeked != null ? peekedStart : offset;
        }

        /** Пропустить поток до смещения (для быстрого старта со снимка). */
        public void skipTo(long target) throws IOException {
            if (peeked != null) throw new IllegalStateException("skipTo after peek");
            while (offset < target) {
                long n = in.skip(target - offset);
                if (n <= 0) {
                    if (in.read() < 0) throw new EOFException();
                    n = 1;
                }
                offset += n;
            }
        }

        public Entry peek() {
            if (peeked == null && !eof) {
                peekedStart = offset;
                peeked = readNext();
            }
            return peeked;
        }

        public Entry next() {
            Entry e = peek();
            peeked = null;
            return e;
        }

        private Entry readNext() {
            try {
                long t = in.readInt() & 0xFFFFFFFFL;
                byte kind = in.readByte();
                int len = in.readInt();
                if (len < 0 || len > 64 * 1024 * 1024) {
                    eof = true;
                    return null;
                }
                byte[] data = new byte[len];
                in.readFully(data);
                offset += 9L + len;
                return new Entry(t, kind, data);
            } catch (IOException e) {
                eof = true; // конец файла или обрезанный хвост после краша
                return null;
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
