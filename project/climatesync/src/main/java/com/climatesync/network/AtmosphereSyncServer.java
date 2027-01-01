package com.climatesync.network;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.AtmosphereSnapshot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Server-side sender: periodically samples the authoritative atmosphere snapshot at each
 * player position in {@code earthplatform:cubic} and sends it to that player.
 * <p>
 * The sampling is per player but backed by the region-cell cache in
 * {@link AtmosphereEngine}, so the heavy weather math runs once per cell per TTL, not once per
 * player per tick.
 */
@EventBusSubscriber(modid = ClimateSync.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class AtmosphereSyncServer {
    private AtmosphereSyncServer() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!ClimateSyncConfig.syncEnabled()) {
            return;
        }
        int interval = Math.max(1, ClimateSyncConfig.syncIntervalTicks());
        if (event.getServer().getTickCount() % interval != 0) {
            return;
        }
        for (ServerLevel level : event.getServer().getAllLevels()) {
            if (!AtmosphereEngine.isActive(level)) {
                continue;
            }
            for (ServerPlayer player : level.players()) {
                AtmosphereSnapshot snapshot = AtmosphereEngine.getSnapshot(level, player.blockPosition());
                if (snapshot == null) {
                    continue;
                }
                PacketDistributor.sendToPlayer(player, new AtmosphereSyncPayload(snapshot));
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        AtmosphereEngine.clearAll();
    }
}
