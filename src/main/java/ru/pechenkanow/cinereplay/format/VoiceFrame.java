package ru.pechenkanow.cinereplay.format;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * Один голосовой пакет Simple Voice Chat (20 мс, 48 кГц моно), сжатый Opus.
 */
public final class VoiceFrame {
    public static final byte TYPE_ENTITY = 0;
    public static final byte TYPE_LOCATIONAL = 1;
    public static final byte TYPE_STATIC = 2;

    public final long timeMs;
    public final byte type;
    /** ID канала (обычно UUID говорящего игрока). */
    public final UUID channelId;
    /** UUID сущности, к которой привязан звук (для TYPE_ENTITY). */
    public final UUID entityId;
    public final double x, y, z;
    public final float distance;
    public final boolean whispering;
    public final byte[] opus;

    public VoiceFrame(long timeMs, byte type, UUID channelId, UUID entityId, double x, double y, double z,
                      float distance, boolean whispering, byte[] opus) {
        this.timeMs = timeMs;
        this.type = type;
        this.channelId = channelId;
        this.entityId = entityId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.distance = distance;
        this.whispering = whispering;
        this.opus = opus;
    }

    public void write(DataOutputStream out) throws IOException {
        out.writeInt((int) timeMs);
        out.writeByte(type);
        out.writeLong(channelId.getMostSignificantBits());
        out.writeLong(channelId.getLeastSignificantBits());
        out.writeLong(entityId.getMostSignificantBits());
        out.writeLong(entityId.getLeastSignificantBits());
        out.writeDouble(x);
        out.writeDouble(y);
        out.writeDouble(z);
        out.writeFloat(distance);
        out.writeBoolean(whispering);
        out.writeShort(opus.length);
        out.write(opus);
    }

    public static VoiceFrame read(DataInputStream in) throws IOException {
        long t = in.readInt() & 0xFFFFFFFFL;
        byte type = in.readByte();
        UUID ch = new UUID(in.readLong(), in.readLong());
        UUID ent = new UUID(in.readLong(), in.readLong());
        double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
        float dist = in.readFloat();
        boolean wh = in.readBoolean();
        int len = in.readUnsignedShort();
        byte[] data = new byte[len];
        in.readFully(data);
        return new VoiceFrame(t, type, ch, ent, x, y, z, dist, wh, data);
    }
}
