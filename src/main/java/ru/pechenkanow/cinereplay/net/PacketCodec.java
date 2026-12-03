package ru.pechenkanow.cinereplay.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GameProtocols;

/**
 * Кодирование/декодирование пакетов теми же кодеками, что использует сам Minecraft.
 */
public final class PacketCodec {
    private static RegistryAccess cachedAccess;
    private static ProtocolInfo<ClientGamePacketListener> cachedPlay;

    private PacketCodec() {
    }

    public static ProtocolInfo<ClientConfigurationPacketListener> config() {
        return ConfigurationProtocols.CLIENTBOUND;
    }

    public static synchronized ProtocolInfo<ClientGamePacketListener> play(RegistryAccess access) {
        if (cachedPlay == null || cachedAccess != access) {
            cachedPlay = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access));
            cachedAccess = access;
        }
        return cachedPlay;
    }

    @SuppressWarnings("unchecked")
    public static byte[] encode(ProtocolInfo<?> info, Packet<?> packet) {
        ByteBuf buf = Unpooled.buffer(256);
        try {
            StreamCodec<ByteBuf, Packet<?>> codec = (StreamCodec<ByteBuf, Packet<?>>) (Object) info.codec();
            codec.encode(buf, packet);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } finally {
            buf.release();
        }
    }

    public static Packet<?> decode(ProtocolInfo<?> info, byte[] data) {
        // Буфер не освобождаем вручную: он поверх byte[] и некоторые пакеты модов могут держать на него ссылку.
        ByteBuf buf = Unpooled.wrappedBuffer(data);
        return info.codec().decode(buf);
    }
}
