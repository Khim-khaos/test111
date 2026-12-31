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
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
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
        long gameTime = level.getGameTime();
        long dayTime = level.getDayTime();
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
                ? EarthPlatformBridge.diurnalDeltaC(earthBase, dayTime, precipitation)
                : Double.NaN;

        double season = CompatState.hasColdSweatSeasons()
                ? ColdSweatSeasonBridge.seasonOffsetC(level)
                : Double.NaN;

        // --- Create: Atmospherics: the chain behind the thermometer reading at this block ---
        // raw     = replacement returned for BiomeClimate.airC(season, day): EP base + diurnal + season
        // weather = weather delta without season (withSeason = !SereneSeasons), i.e. exactly what
        //           ClimateTempModifier feeds into Cold Sweat (rain + extreme + rare events)
        // drift   = HeatField.driftC(x, z), a Create: Atmospherics-only local term
        // final   = WindsSim$Simulation.temperatureC(level, x, y, z) (withSeason + withWeather);
        //           this is what ThermometerBlockEntity.measure() calls at the block centre
        // extras  = final - raw - drift - weather (seasonal events + cave offset)
        double raw = ClimateSyncHooks.airC(level, x, y, z, true);
        double drift = Double.NaN;
        double weather = Double.NaN;
        double finalAtmospherics = Double.NaN;
        double displayedAtmospherics = Double.NaN;
        WindsSim.Simulation sim = WindsSim.forLevel(level);
        if (sim != null) {
            drift = sim.heat.driftC(x, z);
            weather = sim.weatherDeltaC(level, x, y, z, !CompatState.hasSereneSeasons());
            finalAtmospherics = sim.temperatureC(level, x, y, z);
            // What the thermometer UI prints: measure() adds greenhouse + LocalTemperature on top
            // of temperatureC, then format() rounds the result to 0.1 C.
            displayedAtmospherics = roundToTenth(safeMeasure(level, pos));
        }
        double atmosphericsExtras = finalAtmospherics - raw - drift - weather;

        // --- Cold Sweat: the player's actual WORLD trait (the value the HUD is drawn from) ---
        List<TempModifier> worldModifiers = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldModifiers(player)
                : List.of();
        boolean hasColdSweatWorld = !worldModifiers.isEmpty();
        double rawWorld = hasColdSweatWorld
                ? ColdSweatBridge.rawWorldC(worldModifiers)
                : Double.NaN;
        String modifierBreakdown = hasColdSweatWorld
                ? ColdSweatBridge.modifierBreakdown(worldModifiers)
                : "n/a";
        double finalWorld = hasColdSweatWorld
                ? ColdSweatBridge.worldTraitC(player)
                : Double.NaN;
        // The HUD prints (int) blend(PREV_WORLD_TEMP, WORLD_TEMP, partialTick) + offset in Celsius;
        // WORLD_TEMP is the smoothed WORLD trait converted MC -> C, offset is 0 in client.toml.
        double displayedColdSweat = Double.isFinite(finalWorld) ? (int) finalWorld : Double.NaN;
        // Legacy dummy-player path (WorldHelper.getTemperatureAt) for comparison only.
        double dummyWorld = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldTemperatureC(level, pos)
                : Double.NaN;

        // --- Deltas (all in Celsius) ---
        double deltaFinal = finalAtmospherics - finalWorld;
        double deltaDisplayed = displayedAtmospherics - displayedColdSweat;

        String displaySource = "AW:ThermometerBlockEntity.measure(server,blockCenter,10t)->format(0.1C)"
                + "|CS:HUD.Overlays.WORLD_TEMP(Trait.WORLD,MC->C,sync=5t,smoothing=10,text=(int)blend,offset=0)";

        String message = String.format(
                Locale.ROOT,
                "[ClimateSync] cubic diag dim=%s side=server gameTime=%d dayTime=%d "
                        + "position=(%.2f, %.2f, %.2f) block=(%d, %d, %d) displaySource=%s "
                        + "hasEarth=%s shouldUseEarthClimate=%s withSeason=%s "
                        + "earthPlatformBase=%s earthPlatformDiurnal=%s earthPlatformSeason=%s "
                        + "earthAtY62=%s earthAltitude=%s "
                        + "atmosphericsRaw=%s atmosphericsWeather=%s atmosphericsDrift=%s "
                        + "atmosphericsExtras=%s atmosphericsFinal=%s "
                        + "coldSweatRawWorld=%s coldSweatModifierBreakdown=[%s] coldSweatFinalWorld=%s "
                        + "coldSweatFinalWorldDummy=%s "
                        + "atmosphericsDisplayed=%s coldSweatDisplayed=%s "
                        + "deltaFinal=%s deltaDisplayed=%s "
                        + "mixin[airC: serverReplaced=%d serverOriginal=%d clientOriginal=%d; "
                        + "altitude: serverReplaced=%d serverOriginal=%d clientOriginal=%d]",
                level.dimension().location(),
                gameTime, dayTime,
                x, y, z, pos.getX(), pos.getY(), pos.getZ(), displaySource,
                hasEarth, shouldUseEarthClimate, withSeasonSeen ? String.valueOf(withSeason) : "n/a",
                c(earthBase), c(diurnal), c(season),
                c(earthAtY62), c(earthAltitude),
                c(raw), c(weather), c(drift),
                c(atmosphericsExtras), c(finalAtmospherics),
                c(rawWorld), modifierBreakdown, c(finalWorld),
                c(dummyWorld),
                fmtAtmosphericsDisplayed(displayedAtmospherics), fmtColdSweatDisplayed(displayedColdSweat),
                c(deltaFinal), c(deltaDisplayed),
                ClimateSyncHooks.airCServerReplaced(), ClimateSyncHooks.airCServerOriginal(), ClimateSyncHooks.airCClientOriginal(),
                ClimateSyncHooks.altitudeServerReplaced(), ClimateSyncHooks.altitudeServerOriginal(), ClimateSyncHooks.altitudeClientOriginal()
        );
        ClimateSync.LOGGER.info(message);
    }

    /**
     * Create: Atmospherics thermometer measurement, guarded so diagnostics never break a server
     * tick. Called through reflection because {@code ThermometerBlockEntity} extends a Create
     * class ({@code SmartBlockEntity}), which is not on the compile-only classpath.
     */
    private static double safeMeasure(ServerLevel level, BlockPos pos) {
        try {
            Class<?> type = Class.forName("com.enzonic.aeronauticswinds.blockentity.ThermometerBlockEntity");
            Method measure = type.getMethod("measure", Level.class, BlockPos.class);
            Object result = measure.invoke(null, level, pos);
            return result instanceof Double value ? value : Double.NaN;
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    /** Rounds a Create: Atmospherics reading the same way {@code ThermometerBlockEntity.format} does. */
    private static double roundToTenth(double value) {
        return Double.isFinite(value) ? Math.round(value * 10.0) / 10.0 : Double.NaN;
    }

    /** Formats a Celsius value with two decimals, or {@code n/a} when it is not a real number. */
    private static String c(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "n/a";
    }

    /** Create: Atmospherics UI value: rounded to 0.1 C (one decimal), or {@code n/a}. */
    private static String fmtAtmosphericsDisplayed(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.1f", value) : "n/a";
    }

    /** Cold Sweat HUD value: an integer Celsius number (truncated), or {@code n/a}. */
    private static String fmtColdSweatDisplayed(double value) {
        return Double.isFinite(value) ? String.valueOf((int) value) : "n/a";
    }
}
