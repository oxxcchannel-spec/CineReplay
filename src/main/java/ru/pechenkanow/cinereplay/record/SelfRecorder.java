package ru.pechenkanow.cinereplay.record;

import com.mojang.datafixers.util.Pair;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Сервер не присылает клиенту пакеты о движении самого игрока, поэтому
 * мы сами создаём их каждый тик, чтобы в реплее записывающий игрок был виден.
 */
public final class SelfRecorder {
    private LocalPlayer lastPlayer;
    private ClientLevel lastLevel;
    private Vec3 lastPos = Vec3.ZERO;
    private float lastYRot, lastXRot, lastHeadRot;
    private boolean lastOnGround;
    private int lastVehicleId = Integer.MIN_VALUE;
    private final Map<EquipmentSlot, ItemStack> lastEquipment = new EnumMap<>(EquipmentSlot.class);
    private int ticksSinceFullSync;
    private boolean forceSpawn = true;

    public void reset() {
        lastPlayer = null;
        lastLevel = null;
        lastEquipment.clear();
        forceSpawn = true;
        lastVehicleId = Integer.MIN_VALUE;
    }

    /** Вызывается в конце каждого клиентского тика, пока идёт запись. */
    public void tick(Minecraft mc, Recorder rec) {
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null || mc.getConnection() == null) return;

        if (forceSpawn || p != lastPlayer || level != lastLevel) {
            // Без записи в таблисте клиент реплея не создаст сущность игрока - ждём её
            if (mc.getConnection().getPlayerInfo(p.getUUID()) == null) return;
            spawn(mc, p, rec);
            lastPlayer = p;
            lastLevel = level;
            forceSpawn = false;
            return;
        }

        // Позиция / поворот
        Vec3 pos = p.position();
        float yRot = p.getYRot(), xRot = p.getXRot(), head = p.getYHeadRot();
        boolean moved = pos.distanceToSqr(lastPos) > 1.0E-7;
        boolean rotated = Math.abs(yRot - lastYRot) > 0.01f || Math.abs(xRot - lastXRot) > 0.01f;
        if (moved || rotated || p.onGround() != lastOnGround || ++ticksSinceFullSync >= 40) {
            rec.writeSynthetic(ClientboundEntityPositionSyncPacket.of(p));
            lastPos = pos;
            lastYRot = yRot;
            lastXRot = xRot;
            lastOnGround = p.onGround();
            ticksSinceFullSync = 0;
        }
        if (Math.abs(head - lastHeadRot) > 0.01f) {
            rec.writeSynthetic(new ClientboundRotateHeadPacket(p, Mth.packDegrees(head)));
            lastHeadRot = head;
        }

        // Экипировка (сервер не шлёт её самому игроку)
        List<Pair<EquipmentSlot, ItemStack>> changed = new ArrayList<>();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack now = p.getItemBySlot(slot);
            ItemStack before = lastEquipment.getOrDefault(slot, ItemStack.EMPTY);
            if (!ItemStack.matches(now, before)) {
                changed.add(Pair.of(slot, now.copy()));
                lastEquipment.put(slot, now.copy());
            }
        }
        if (!changed.isEmpty()) {
            rec.writeSynthetic(new ClientboundSetEquipmentPacket(p.getId(), changed));
        }

        // Транспорт
        int vehicleId = p.getVehicle() == null ? -1 : p.getVehicle().getId();
        if (vehicleId != lastVehicleId) {
            if (p.getVehicle() != null) {
                rec.writeSynthetic(new ClientboundSetPassengersPacket(p.getVehicle()));
            }
            lastVehicleId = vehicleId;
        }
    }

    private void spawn(Minecraft mc, LocalPlayer p, Recorder rec) {
        List<Packet<? super ClientGamePacketListener>> bundle = new ArrayList<>();
        PlayerInfo info = mc.getConnection().getPlayerInfo(p.getUUID());
        if (info != null) {
            try {
                bundle.add(SnapshotBuilder.playerInfo(mc.getConnection(), List.of(info)));
            } catch (Throwable ignored) {
            }
        }
        SnapshotBuilder.entitySpawn(p, bundle);
        rec.writeSynthetic(new ClientboundBundlePacket(bundle));
        if (p.getVehicle() != null) {
            rec.writeSynthetic(new ClientboundSetPassengersPacket(p.getVehicle()));
        }
        lastPos = p.position();
        lastYRot = p.getYRot();
        lastXRot = p.getXRot();
        lastHeadRot = p.getYHeadRot();
        lastOnGround = p.onGround();
        lastVehicleId = p.getVehicle() == null ? -1 : p.getVehicle().getId();
        lastEquipment.clear();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            lastEquipment.put(slot, p.getItemBySlot(slot).copy());
        }
    }

    /** Взмах рукой (вызывается из миксина LocalPlayer.swing). */
    public void onSwing(LocalPlayer p, InteractionHand hand, Recorder rec) {
        rec.writeSynthetic(new ClientboundAnimatePacket(p, hand == InteractionHand.MAIN_HAND ? 0 : 3));
    }
}
