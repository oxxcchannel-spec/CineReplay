package ru.pechenkanow.cinereplay.replay;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.configuration.ClientboundCodeOfConductPacket;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.GameType;
import ru.pechenkanow.cinereplay.CineConfig;

/**
 * Решает, что делать с пакетом из записи при просмотре:
 * пропустить, выбросить или подменить.
 */
public final class ReplayFilter {
    /** ID сущности-камеры (локальный игрок в реплее). */
    public static final int CAMERA_ENTITY_ID = -1_934_567;

    private final ReplayHandler handler;

    public ReplayFilter(ReplayHandler handler) {
        this.handler = handler;
    }

    /** Фаза конфигурации. null - выбросить. */
    public Packet<?> filterConfig(Packet<?> p) {
        if (p instanceof ClientboundDisconnectPacket || p instanceof ClientboundTransferPacket
                || p instanceof ClientboundKeepAlivePacket || p instanceof ClientboundPingPacket
                || p instanceof ClientboundCookieRequestPacket || p instanceof ClientboundStoreCookiePacket
                || p instanceof ClientboundShowDialogPacket || p instanceof ClientboundClearDialogPacket
                || p instanceof ClientboundCodeOfConductPacket) {
            return null;
        }
        if (p instanceof ClientboundResourcePackPushPacket rp) {
            handler.onResourcePack();
            if (!CineConfig.get().replayServerResourcePacks) return null;
            if (!handler.firstTimePack(rp.id())) return null; // уже загружен - не перезагружать ресурсы (лаг)
        }
        if (p instanceof ClientboundCustomPayloadPacket cp && isDroppedPayload(cp)) return null;
        return p;
    }

    /** Игровая фаза. null - выбросить. */
    public Packet<?> filterPlay(Packet<?> p, boolean seeking) {
        // --- Пакеты, адресованные только самому записывающему игроку ---
        if (p instanceof ClientboundLoginPacket login) {
            handler.onRecordedLogin(login.playerId());
            CommonPlayerSpawnInfo s = spectator(login.commonPlayerSpawnInfo());
            handler.onSpawnInfo(s);
            handler.onChunkRadius(chunkRadius(login.chunkRadius()));
            return new ClientboundLoginPacket(CAMERA_ENTITY_ID, login.hardcore(), login.levels(), login.maxPlayers(),
                    chunkRadius(login.chunkRadius()), login.simulationDistance(), false, false, login.doLimitedCrafting(), s, false);
        }
        if (p instanceof ClientboundRespawnPacket respawn) {
            handler.onRecordedRespawn();
            CommonPlayerSpawnInfo s = spectator(respawn.commonPlayerSpawnInfo());
            handler.onSpawnInfo(s);
            return new ClientboundRespawnPacket(s, respawn.dataToKeep());
        }
        if (p instanceof ClientboundSetChunkCacheCenterPacket c) {
            handler.onChunkCenter(c.getX(), c.getZ());
            return p;
        }
        if (p instanceof ClientboundSetChunkCacheRadiusPacket r) {
            int rad = chunkRadius(r.getRadius());
            handler.onChunkRadius(rad);
            return new ClientboundSetChunkCacheRadiusPacket(rad);
        }
        if (p instanceof ClientboundForgetLevelChunkPacket && CineConfig.get().replayKeepChunks) {
            // Не выгружаем: можно облетать всю область, где побывал игрок
            return null;
        }
        if (p instanceof ClientboundPlayerPositionPacket pos) {
            if (pos.relatives().isEmpty() || !pos.relatives().contains(Relative.X)) {
                handler.onRecordedTeleport(pos.change().position(), pos.change().yRot(), pos.change().xRot());
            }
            return null;
        }
        if (p instanceof ClientboundGameEventPacket ge) {
            var ev = ge.getEvent();
            if (ev == ClientboundGameEventPacket.CHANGE_GAME_MODE || ev == ClientboundGameEventPacket.WIN_GAME
                    || ev == ClientboundGameEventPacket.DEMO_EVENT || ev == ClientboundGameEventPacket.IMMEDIATE_RESPAWN
                    || ev == ClientboundGameEventPacket.LIMITED_CRAFTING) {
                return null;
            }
            if (seeking && CineConfig.get().skipEffectsWhileSeeking
                    && (ev == ClientboundGameEventPacket.PLAY_ARROW_HIT_SOUND || ev == ClientboundGameEventPacket.GUARDIAN_ELDER_EFFECT
                    || ev == ClientboundGameEventPacket.PUFFER_FISH_STING)) {
                return null;
            }
            return p;
        }
        if (p instanceof ClientboundPlayerRotationPacket || p instanceof ClientboundPlayerLookAtPacket
                || p instanceof ClientboundSetHealthPacket || p instanceof ClientboundSetExperiencePacket
                || p instanceof ClientboundPlayerAbilitiesPacket || p instanceof ClientboundSetHeldSlotPacket
                || p instanceof ClientboundSetCursorItemPacket || p instanceof ClientboundSetPlayerInventoryPacket
                || p instanceof ClientboundContainerSetContentPacket || p instanceof ClientboundContainerSetSlotPacket
                || p instanceof ClientboundContainerSetDataPacket || p instanceof ClientboundContainerClosePacket
                || p instanceof ClientboundOpenScreenPacket || p instanceof ClientboundOpenBookPacket
                || p instanceof ClientboundOpenSignEditorPacket || p instanceof ClientboundMountScreenOpenPacket
                || p instanceof ClientboundMerchantOffersPacket || p instanceof ClientboundPlaceGhostRecipePacket
                || p instanceof ClientboundRecipeBookAddPacket || p instanceof ClientboundRecipeBookRemovePacket
                || p instanceof ClientboundRecipeBookSettingsPacket || p instanceof ClientboundCooldownPacket
                || p instanceof ClientboundAwardStatsPacket || p instanceof ClientboundSelectAdvancementsTabPacket
                || p instanceof ClientboundUpdateAdvancementsPacket || p instanceof ClientboundCommandSuggestionsPacket
                || p instanceof ClientboundCustomChatCompletionsPacket || p instanceof ClientboundPlayerCombatKillPacket
                || p instanceof ClientboundPlayerCombatEnterPacket || p instanceof ClientboundPlayerCombatEndPacket
                || p instanceof ClientboundSetCameraPacket || p instanceof ClientboundTickingStatePacket
                || p instanceof ClientboundTickingStepPacket || p instanceof ClientboundBlockChangedAckPacket
                || p instanceof ClientboundMoveVehiclePacket || p instanceof ClientboundTagQueryPacket
                || p instanceof net.minecraft.network.protocol.ping.ClientboundPongResponsePacket || p instanceof ClientboundDebugSamplePacket) {
            return null;
        }
        // --- Изменения чанков (для кэша снимков) ---
        if (p instanceof ClientboundBlockUpdatePacket bu) {
            handler.markChunkDirty(bu.getPos().getX() >> 4, bu.getPos().getZ() >> 4);
        } else if (p instanceof ClientboundSectionBlocksUpdatePacket sb) {
            sb.runUpdates((pos, state) -> handler.markChunkDirty(pos.getX() >> 4, pos.getZ() >> 4));
        } else if (p instanceof ClientboundLevelChunkWithLightPacket ch) {
            handler.markChunkDirty(ch.getX(), ch.getZ());
        } else if (p instanceof ClientboundLightUpdatePacket lu) {
            handler.markChunkDirty(lu.getX(), lu.getZ());
        } else if (p instanceof ClientboundBlockEntityDataPacket be) {
            handler.markChunkDirty(be.getPos().getX() >> 4, be.getPos().getZ() >> 4);
        } else if (p instanceof ClientboundResourcePackPushPacket) {
            handler.onResourcePack();
        }
        // --- Сетевые служебные ---
        if (p instanceof ClientboundDisconnectPacket || p instanceof ClientboundTransferPacket
                || p instanceof ClientboundKeepAlivePacket || p instanceof ClientboundPingPacket
                || p instanceof ClientboundCookieRequestPacket || p instanceof ClientboundStoreCookiePacket
                || p instanceof ClientboundShowDialogPacket || p instanceof ClientboundClearDialogPacket) {
            return null;
        }
        if (p instanceof ClientboundResourcePackPushPacket rp) {
            if (!CineConfig.get().replayServerResourcePacks) return null;
            if (!handler.firstTimePack(rp.id())) return null;
        }
        if (p instanceof ClientboundCustomPayloadPacket cp && isDroppedPayload(cp)) return null;
        if (!CineConfig.get().replayShowChat && (p instanceof ClientboundPlayerChatPacket
                || p instanceof ClientboundSystemChatPacket || p instanceof ClientboundDisguisedChatPacket)) {
            return null;
        }
        // Подписанный чат: в реплее цепочка подписей неполная (и клиент бы отключился),
        // поэтому превращаем сообщение в обычное системное с тем же оформлением.
        if (p instanceof ClientboundPlayerChatPacket chat) {
            if (seeking) return null;
            try {
                net.minecraft.network.chat.Component msg = chat.unsignedContent() != null
                        ? chat.unsignedContent()
                        : net.minecraft.network.chat.Component.literal(chat.body().content());
                return new ClientboundSystemChatPacket(chat.chatType().decorate(msg), false);
            } catch (Throwable t) {
                return null;
            }
        }
        if (p instanceof ClientboundDeleteChatPacket) return null;
        // --- Во время перемотки эффекты не нужны ---
        if (seeking && CineConfig.get().skipEffectsWhileSeeking) {
            if (p instanceof ClientboundSoundPacket || p instanceof ClientboundSoundEntityPacket
                    || p instanceof ClientboundLevelParticlesPacket || p instanceof ClientboundLevelEventPacket
                    || p instanceof ClientboundExplodePacket || p instanceof ClientboundHurtAnimationPacket
                    || p instanceof ClientboundDamageEventPacket || p instanceof ClientboundAnimatePacket
                    || p instanceof ClientboundSetTitleTextPacket || p instanceof ClientboundSetSubtitleTextPacket
                    || p instanceof ClientboundSetActionBarTextPacket || p instanceof ClientboundStopSoundPacket) {
                return null;
            }
        }
        return p;
    }

    private static int chunkRadius(int recorded) {
        if (!CineConfig.get().replayKeepChunks) return recorded;
        return Math.max(recorded, Math.min(64, CineConfig.get().replayChunkRadius));
    }

    private static boolean isDroppedPayload(ClientboundCustomPayloadPacket cp) {
        try {
            String ns = cp.payload().type().id().getNamespace();
            return CineConfig.get().droppedPayloadNamespaces.contains(ns);
        } catch (Throwable t) {
            return false;
        }
    }

    private static CommonPlayerSpawnInfo spectator(CommonPlayerSpawnInfo s) {
        return new CommonPlayerSpawnInfo(s.dimensionType(), s.dimension(), s.seed(), GameType.SPECTATOR, GameType.SPECTATOR,
                s.isDebug(), s.isFlat(), s.lastDeathLocation(), s.portalCooldown(), s.seaLevel());
    }
}
