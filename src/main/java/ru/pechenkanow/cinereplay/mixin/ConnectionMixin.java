package ru.pechenkanow.cinereplay.mixin;

import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.CineReplay;
import ru.pechenkanow.cinereplay.record.LiveConnectionTracker;
import ru.pechenkanow.cinereplay.replay.ReplayHandler;

/**
 * Перехват входящих пакетов клиента для записи.
 */
@Mixin(Connection.class)
public abstract class ConnectionMixin {
    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
    private void cinereplay$onRead(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        Connection self = (Connection) (Object) this;
        if (self.getReceiving() != PacketFlow.CLIENTBOUND) return;
        PacketListener listener = self.getPacketListener();
        if (listener == null || ReplayHandler.isReplayConnection(self)) return;
        try {
            LiveConnectionTracker.onPacket(self, listener, packet);
        } catch (Throwable t) {
            CineReplay.LOGGER.error("Ошибка записи пакета", t);
        }
    }
}
