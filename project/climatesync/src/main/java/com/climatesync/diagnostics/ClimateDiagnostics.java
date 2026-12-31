package com.climatesync.diagnostics;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ColdSweatBridge;
import com.climatesync.compat.ColdSweatSeasonBridge;
import com.climatesync.compat.ClimateSyncHooks;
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

        // Snapshot the mixin state observed by gameplay BEFORE this diagnostic makes its own
        // WindsSim calls, so "withSeason" reflects real gameplay rather than this log line.
        boolean withSeasonSeen = ClimateSyncHooks.lastWithSeasonSeen();
        boolean withSeason = ClimateSyncHooks.lastWithSeason();

        // --- Earth Platform (the agreed base climate) ---
        boolean hasEarth = EarthPlatformBridge.hasEarth(level);
        boolean shouldUseEarthClimate = ClimateSyncHooks.shouldUseEarthClimate(level);
        double earthBase = EarthPlatformBridge.celsius(level, pos.getX(), pos.getY(), pos.getZ());
        double earthAtY62 = EarthPlatformBridge.celsius(level, pos.getX(), 62, pos.getZ());
        double earthAltitude = Double.isFinite(earthBase) && Double.isFinite(earthAtY62)
                ? earthBase - earthAtY62
                : Double.NaN;

        boolean precipitation = BiomeWeather.biomeAt(level, pos).value().hasPrecipitation();
        double diurnal = Double.isFinite(earthBase)
                ? EarthPlatformBridge.diurnalDeltaC(earthBase, level.getDayTime(), precipitation)
                : Double.NaN;

        double season = CompatState.hasColdSweatSeasons()
                ? ColdSweatSeasonBridge.seasonOffsetC(level)
                : Double.NaN;

        // --- Create: Atmospherics (server side, same position and game time) ---
        double drift = Double.NaN;
        double weatherDelta = Double.NaN;
        double atmospherics = Double.NaN;
        WindsSim.Simulation sim = WindsSim.forLevel(level);
        if (sim != null) {
            drift = sim.heat.driftC(x, z);
            // weatherDeltaC uses withSeason = !SereneSeasons, exactly like ClimateTempModifier,
            // so this is the value Cold Sweat actually receives.
            weatherDelta = sim.weatherDeltaC(level, x, y, z, !CompatState.hasSereneSeasons());
            atmospherics = sim.temperatureC(level, x, y, z);
        }

        // Everything Create: Atmospherics adds on top of the agreed core (drift, weather,
        // seasonal and rare events, cave, rain, extreme weather).
        double atmosphericsExtras = atmospherics - (earthBase + diurnal + season);

        // --- Cold Sweat (final WORLD temperature, server side) ---
        double coldSweat = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldTemperatureC(level, pos)
                : Double.NaN;

        // --- Deltas (all in Celsius) ---
        double deltaAtmosphericsVsEarth = atmospherics - earthBase;
        double deltaColdSweatVsEarth = coldSweat - earthBase;
        double deltaAtmosphericsVsColdSweat = atmospherics - coldSweat;

        String message = String.format(
                Locale.ROOT,
                "[ClimateSync] cubic diag dim=%s side=server pos=(%.2f, %.2f, %.2f) "
                        + "hasEarth=%s shouldUseEarthClimate=%s withSeason=%s "
                        + "earthBase=%s earthAtY62=%s earthAltitude=%s diurnal=%s season=%s "
                        + "atmosphericsTemperature=%s atmosphericsDrift=%s atmosphericsWeatherDelta=%s atmosphericsExtras=%s "
                        + "coldSweatWorldTemperature=%s "
                        + "deltaAtmosphericsVsEarth=%s deltaColdSweatVsEarth=%s deltaAtmosphericsVsColdSweat=%s "
                        + "mixin[airC: serverReplaced=%d serverOriginal=%d clientOriginal=%d; "
                        + "altitude: serverReplaced=%d serverOriginal=%d clientOriginal=%d]",
                level.dimension().location(),
                x, y, z,
                hasEarth, shouldUseEarthClimate, withSeasonSeen ? String.valueOf(withSeason) : "n/a",
                c(earthBase), c(earthAtY62), c(earthAltitude), c(diurnal), c(season),
                c(atmospherics), c(drift), c(weatherDelta), c(atmosphericsExtras),
                c(coldSweat),
                c(deltaAtmosphericsVsEarth), c(deltaColdSweatVsEarth), c(deltaAtmosphericsVsColdSweat),
                ClimateSyncHooks.airCServerReplaced(), ClimateSyncHooks.airCServerOriginal(), ClimateSyncHooks.airCClientOriginal(),
                ClimateSyncHooks.altitudeServerReplaced(), ClimateSyncHooks.altitudeServerOriginal(), ClimateSyncHooks.altitudeClientOriginal()
        );
        ClimateSync.LOGGER.info(message);
    }

    /** Formats a Celsius value with two decimals, or {@code n/a} when it is not a real number. */
    private static String c(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "n/a";
    }
}
