package ru.pechenkanow.cinereplay.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.pechenkanow.cinereplay.record.Recorder;

/** Запоминаем, к какому серверу подключаемся: в момент начала записи клиент ещё не знает ServerData. */
@Mixin(ConnectScreen.class)
public abstract class ConnectScreenMixin {
    @Inject(method = "startConnecting", at = @At("HEAD"))
    private static void cinereplay$remember(Screen parent, Minecraft mc, ServerAddress address, ServerData data, boolean quickPlay,
                                            TransferState transfer, CallbackInfo ci) {
        Recorder.rememberServer(data, address);
    }
}
