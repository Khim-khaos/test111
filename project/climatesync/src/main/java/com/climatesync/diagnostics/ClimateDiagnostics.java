package com.climatesync.diagnostics;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ColdSweatBridge;
import com.climatesync.compat.ColdSweatSeasonBridge;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.EarthPlatformBridge;
import com.enzonic.aeronauticswinds.WindsSim;
import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Optional diagnostics for {@code earthplatform:cubic}.
 * <p>
 * Registered only when Earth Platform and Create: Atmospherics are both present. Disabled
 * by default through {@code climatesync-common.toml} and throttled per player so it never
 * writes a line every tick.
 */
public final class ClimateDiagnostics {
    private static final Map<UUID, Long> LAST_LOG_TICK = new HashMap<>();

    private ClimateDiagnostics() {
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (!ClimateSyncConfig.DIAGNOSTICS.get()) {
            return;
        }

        int interval = ClimateSyncConfig.DIAGNOSTIC_INTERVAL_TICKS.get();
        MinecraftServer server = event.getServer();
        for (ServerLevel level : server.getAllLevels()) {
            if (!CompatState.CUBIC_DIMENSION.equals(level.dimension().location().toString())) {
                continue;
            }

            long now = level.getGameTime();
            for (ServerPlayer player : level.players()) {
                Long last = LAST_LOG_TICK.get(player.getUUID());
                if (last != null && now - last < interval) {
                    continue;
                }
                LAST_LOG_TICK.put(player.getUUID(), now);
                logPlayer(level, player);
            }
        }
    }

    private static void logPlayer(ServerLevel level, ServerPlayer player) {
        double x = player.getX();
        double y = player.getY();
        double z = player.getZ();
        BlockPos pos = BlockPos.containing(x, y, z);

        double earthBase = EarthPlatformBridge.celsius(level, pos.getX(), pos.getY(), pos.getZ());
        double earthSeaLevel = EarthPlatformBridge.celsius(level, pos.getX(), 62, pos.getZ());
        double earthAltitude = Double.isFinite(earthBase) && Double.isFinite(earthSeaLevel)
                ? earthBase - earthSeaLevel
                : Double.NaN;

        boolean precipitation = BiomeWeather.biomeAt(level, pos).value().hasPrecipitation();
        double diurnal = Double.isFinite(earthBase)
                ? EarthPlatformBridge.diurnalDeltaC(earthBase, level.getDayTime(), precipitation)
                : Double.NaN;

        double season = CompatState.hasColdSweatSeasons()
                ? ColdSweatSeasonBridge.seasonOffsetC(level)
                : Double.NaN;

        WindsSim.Simulation sim = WindsSim.forLevel(level);
        double drift = sim.heat.driftC(x, z);
        double weatherDelta = sim.weatherDeltaC(level, x, y, z, !CompatState.hasSereneSeasons());
        double atmospherics = sim.temperatureC(level, x, y, z);

        double coldSweat = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldTemperatureC(level, pos)
                : Double.NaN;

        // Everything Create: Atmospherics adds on top of the agreed core (drift, weather,
        // seasonal and rare events, cave, rain, extreme weather).
        double extras = atmospherics - (earthBase + diurnal + season);

        String message = String.format(
                Locale.ROOT,
                "[ClimateSync] cubic diag pos=(%.2f, %.2f, %.2f) "
                        + "earthBase=%.2fC earthAltitude=%.2fC diurnal=%.2fC season=%.2fC "
                        + "drift=%.2fC weatherDelta=%.2fC extras=%.2fC "
                        + "atmospherics=%.2fC coldSweat=%.2fC",
                x, y, z,
                earthBase, earthAltitude, diurnal, season,
                drift, weatherDelta, extras, atmospherics, coldSweat
        );
        ClimateSync.LOGGER.info(message);
    }
}
