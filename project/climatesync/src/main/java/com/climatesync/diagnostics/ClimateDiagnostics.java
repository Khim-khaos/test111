package com.climatesync.diagnostics;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.ColdSweatBridge;
import com.climatesync.compat.ColdSweatSeasonBridge;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Optional diagnostics for {@code earthplatform:cubic}.
 * <p>
 * Registered only when Earth Platform and Create: Atmospherics are both present. Disabled
 * by default through {@code climatesync-common.toml} and throttled per player so it never
 * writes a line every tick.
 * <p>
 * All Create: Atmospherics classes whose hierarchy touches Create are reached through
 * reflection, so Create is not needed on the compile-only classpath.
 */
public final class ClimateDiagnostics {
    private static final Map<UUID, Long> LAST_LOG_TICK = new HashMap<>();

    /** Bounded search radius around the player for a loaded Create: Atmospherics thermometer. */
    private static final int THERMOMETER_RADIUS_CHUNKS = 8;

    private static volatile Class<?> thermometerClass;
    private static volatile boolean thermometerClassResolved;
    private static volatile Method thermometerMeasure;
    private static volatile Method privateTemperatureCMethod;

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
        double playerX = player.getX();
        double playerY = player.getY();
        double playerZ = player.getZ();
        BlockPos playerBlock = BlockPos.containing(playerX, playerY, playerZ);

        // Snapshot the mixin state observed by gameplay BEFORE this diagnostic makes its own
        // WindsSim calls, so "withSeason" reflects real gameplay rather than this log line.
        boolean withSeasonSeen = ClimateSyncHooks.lastWithSeasonSeen();
        boolean withSeason = ClimateSyncHooks.lastWithSeason();

        // --- Earth Platform (the agreed base climate) ---
        boolean hasEarth = EarthPlatformBridge.hasEarth(level);
        boolean shouldUseEarthClimate = ClimateSyncHooks.shouldUseEarthClimate(level);
        double earthBase = EarthPlatformBridge.celsius(level, playerBlock.getX(), playerBlock.getY(), playerBlock.getZ());
        double earthAtY62 = EarthPlatformBridge.celsius(level, playerBlock.getX(), 62, playerBlock.getZ());
        double earthAltitude = Double.isFinite(earthBase) && Double.isFinite(earthAtY62)
                ? earthBase - earthAtY62
                : Double.NaN;

        // --- Create: Atmospherics at the player block (calculation in the player's coordinates) ---
        WindsSim.Simulation sim = WindsSim.forLevel(level);
        Vec3 playerProjected = projectOutOfSubLevel(level, Vec3.atCenterOf(playerBlock));
        AtmosphericsSample playerSample = sampleAtmospherics(level, sim, playerBlock, playerProjected, dayTime);
        double atmosphericsAtPlayerDisplayed = roundToTenth(playerSample.finalC);

        // --- Create: Atmospherics at the real thermometer block (bounded search around the player) ---
        BlockPos thermometerBlock = findNearestThermometer(level, player);
        boolean thermometerFound = thermometerBlock != null;
        Vec3 thermometerProjected = thermometerFound
                ? projectOutOfSubLevel(level, Vec3.atCenterOf(thermometerBlock))
                : null;
        AtmosphericsSample thermometerSample = thermometerFound
                ? sampleAtmospherics(level, sim, thermometerBlock, thermometerProjected, dayTime)
                : null;

        // --- Cold Sweat: the player's actual WORLD trait (the value the HUD is drawn from) ---
        List<TempModifier> worldModifiers = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldModifiers(player)
                : List.of();
        boolean hasColdSweatWorld = !worldModifiers.isEmpty();
        ColdSweatBridge.WorldBreakdown csBreakdown = hasColdSweatWorld
                ? ColdSweatBridge.breakdown(worldModifiers)
                : new ColdSweatBridge.WorldBreakdown();
        String modifierBreakdown = hasColdSweatWorld ? csBreakdown.all : "n/a";
        double coldSweatFinal = hasColdSweatWorld
                ? ColdSweatBridge.worldTraitC(player)
                : Double.NaN;
        // Server-side approximation of the HUD number: the client smooths WORLD_TEMP and then
        // prints (int) blend(PREV_WORLD_TEMP, WORLD_TEMP, partialTick) + offset (offset = 0).
        double coldSweatDisplayed = Double.isFinite(coldSweatFinal) ? (int) coldSweatFinal : Double.NaN;
        // Legacy dummy-player path (WorldHelper.getTemperatureAt) for comparison only.
        double dummyWorld = CompatState.hasColdSweat()
                ? ColdSweatBridge.worldTemperatureC(level, playerBlock)
                : Double.NaN;

        // --- Deltas (all in Celsius) ---
        double deltaPlayer = playerSample.finalC - coldSweatFinal;
        double deltaThermometerVsColdSweat = thermometerFound ? thermometerSample.finalC - coldSweatFinal : Double.NaN;
        double deltaThermometerVsPlayer = thermometerFound ? thermometerSample.finalC - playerSample.finalC : Double.NaN;
        double deltaDisplayed = thermometerFound
                ? thermometerSample.displayed - coldSweatDisplayed
                : Double.NaN;

        String displaySource = "AW:ThermometerBlockEntity.measure(server,blockCenter,10t)->format(0.1C)"
                + "|CS:HUD.Overlays.WORLD_TEMP(Trait.WORLD,MC->C,sync=5t,smoothing=10,text=(int)blend,offset=0)";

        String message = String.format(
                Locale.ROOT,
                "[ClimateSync] cubic diag dim=%s side=server gameTime=%d dayTime=%d "
                        + "position_player=(%.2f, %.2f, %.2f) block_player=(%d, %d, %d) "
                        + "thermometer=%s position_thermometer=%s position_thermometer_projected=%s "
                        + "atmosphericsSamplePosition=player displaySource=%s "
                        + "hasEarth=%s shouldUseEarthClimate=%s withSeason=%s "
                        + "earthPlatformBase=%s earthPlatformDiurnal=%s earthPlatformSeason=%s "
                        + "earthAtY62=%s earthAltitude=%s "
                        + "atmosphericsRaw=%s atmosphericsDrift=%s atmosphericsWeather=%s atmosphericsSeasonalEvents=%s "
                        + "atmosphericsCave=%s atmosphericsProfileOffset=%s atmosphericsLocal=%s atmosphericsFinal=%s "
                        + "atmosphericsAtPlayerDisplayed=%s atmosphericsDisplayed=%s "
                        + "coldSweatRawWorld=%s coldSweatBiome=%s coldSweatShade=%s coldSweatCave=%s "
                        + "coldSweatBlock=%s coldSweatEntities=%s coldSweatSeason=%s coldSweatAltitude=%s "
                        + "coldSweatElevation=%s coldSweatClimate=%s coldSweatOther=[%s] "
                        + "coldSweatFinal=%s coldSweatDisplayed=%s "
                        + "coldSweatModifierBreakdown=[%s] coldSweatFinalWorldDummy=%s "
                        + "deltaAtmosphericsVsColdSweat=%s deltaDisplayed=%s "
                        + "thermometerEarthPlatformBase=%s thermometerEarthPlatformDiurnal=%s thermometerEarthPlatformSeason=%s "
                        + "thermometerAtmosphericsDrift=%s thermometerAtmosphericsWeather=%s "
                        + "thermometerAtmosphericsSeasonalEvents=%s thermometerAtmosphericsCave=%s "
                        + "thermometerAtmosphericsLocal=%s thermometerAtmosphericsFinal=%s "
                        + "thermometerAtmosphericsDisplayed=%s "
                        + "deltaThermometerVsColdSweat=%s deltaThermometerVsPlayer=%s "
                        + "mixin[airC: serverReplaced=%d serverOriginal=%d clientOriginal=%d; "
                        + "altitude: serverReplaced=%d serverOriginal=%d clientOriginal=%d]",
                level.dimension().location(),
                gameTime, dayTime,
                playerX, playerY, playerZ, playerBlock.getX(), playerBlock.getY(), playerBlock.getZ(),
                thermometerFound ? "found" : "not_found",
                thermometerFound ? pos(thermometerBlock) : "n/a",
                thermometerFound ? pos(thermometerProjected) : "n/a",
                displaySource,
                hasEarth, shouldUseEarthClimate, withSeasonSeen ? String.valueOf(withSeason) : "n/a",
                c(playerSample.epBase), c(playerSample.epDiurnal), c(playerSample.epSeason),
                c(earthAtY62), c(earthAltitude),
                c(playerSample.rawWithSeason), c(playerSample.drift), c(playerSample.weather),
                c(playerSample.seasonalEvents),
                c(playerSample.cave), c(playerSample.profileOffset), c(playerSample.local), c(playerSample.finalC),
                fmtAtmosphericsDisplayed(atmosphericsAtPlayerDisplayed),
                thermometerFound ? fmtAtmosphericsDisplayed(thermometerSample.displayed) : "n/a",
                c(csBreakdown.rawWorld),
                cs(csBreakdown.hasBiome, csBreakdown.biome), cs(csBreakdown.hasShade, csBreakdown.shade),
                cs(csBreakdown.hasCave, csBreakdown.cave),
                cs(csBreakdown.hasBlock, csBreakdown.block), cs(csBreakdown.hasEntities, csBreakdown.entities),
                cs(csBreakdown.hasSeason, csBreakdown.season),
                cs(csBreakdown.hasAltitude, csBreakdown.altitude), cs(csBreakdown.hasElevation, csBreakdown.elevation),
                cs(csBreakdown.hasClimate, csBreakdown.climate),
                csBreakdown.other.isEmpty() ? "none" : String.join(", ", csBreakdown.other),
                c(coldSweatFinal), fmtColdSweatDisplayed(coldSweatDisplayed),
                modifierBreakdown, c(dummyWorld),
                c(deltaPlayer), c(deltaDisplayed),
                thermometerFound ? c(thermometerSample.epBase) : "n/a",
                thermometerFound ? c(thermometerSample.epDiurnal) : "n/a",
                thermometerFound ? c(thermometerSample.epSeason) : "n/a",
                thermometerFound ? c(thermometerSample.drift) : "n/a",
                thermometerFound ? c(thermometerSample.weather) : "n/a",
                thermometerFound ? c(thermometerSample.seasonalEvents) : "n/a",
                thermometerFound ? c(thermometerSample.cave) : "n/a",
                thermometerFound ? c(thermometerSample.local) : "n/a",
                thermometerFound ? c(thermometerSample.finalC) : "n/a",
                thermometerFound ? fmtAtmosphericsDisplayed(thermometerSample.displayed) : "n/a",
                c(deltaThermometerVsColdSweat), c(deltaThermometerVsPlayer),
                ClimateSyncHooks.airCServerReplaced(), ClimateSyncHooks.airCServerOriginal(), ClimateSyncHooks.airCClientOriginal(),
                ClimateSyncHooks.altitudeServerReplaced(), ClimateSyncHooks.altitudeServerOriginal(), ClimateSyncHooks.altitudeClientOriginal()
        );
        ClimateSync.LOGGER.info(message);
    }

    // --- Create: Atmospherics chain at one point -------------------------------------------------

    private static final class AtmosphericsSample {
        double epBase = Double.NaN;
        double epDiurnal = Double.NaN;
        double epSeason = Double.NaN;
        double rawWithSeason = Double.NaN;
        double drift = Double.NaN;
        double weather = Double.NaN;
        double seasonalEvents = Double.NaN;
        double cave = Double.NaN;
        double profileOffset = Double.NaN;
        double local = Double.NaN;
        double finalC = Double.NaN;
        double displayed = Double.NaN;
    }

    /**
     * Evaluates the Create: Atmospherics chain at one block, using the same methods that
     * {@code ThermometerBlockEntity.measure} uses. Every component is in Celsius.
     * <ul>
     *   <li>{@code finalC} is {@code ThermometerBlockEntity.measure} (temperatureC + local/greenhouse);</li>
     *   <li>{@code local} is {@code measure - temperatureC} (LocalTemperature + greenhouse);</li>
     *   <li>{@code weather} is the weather-only delta: {@code weatherDeltaC(false)} minus
     *       {@code seasonalEvents} and minus {@code drift} (the latter is part of the delta because
     *       the with-weather branch calls {@code HeatField.airC} while the no-weather branch does not);</li>
     *   <li>{@code seasonalEvents} is the Create: Atmospherics seasonal event offset;</li>
     *   <li>{@code cave} is the cave offset, isolated from the private no-weather call
     *       (which does not include drift);</li>
     *   <li>{@code drift} is {@code HeatField.driftC(x, z)}.</li>
     * </ul>
     */
    private static AtmosphericsSample sampleAtmospherics(
            ServerLevel level, WindsSim.Simulation sim, BlockPos blockPos, Vec3 projected, long dayTime) {
        AtmosphericsSample sample = new AtmosphericsSample();
        BlockPos awPos = BlockPos.containing(projected);

        sample.epBase = EarthPlatformBridge.celsius(level, awPos.getX(), awPos.getY(), awPos.getZ());
        boolean precipitation = BiomeWeather.biomeAt(level, awPos).value().hasPrecipitation();
        sample.epDiurnal = Double.isFinite(sample.epBase)
                ? EarthPlatformBridge.diurnalDeltaC(sample.epBase, dayTime, precipitation)
                : Double.NaN;
        sample.epSeason = CompatState.hasColdSweatSeasons()
                ? ColdSweatSeasonBridge.seasonOffsetC(level)
                : Double.NaN;

        if (sim == null) {
            return sample;
        }

        double rawNoSeason = ClimateSyncHooks.airC(level, projected.x, projected.y, projected.z, false);
        sample.rawWithSeason = ClimateSyncHooks.airC(level, projected.x, projected.y, projected.z, true);

        sample.drift = sim.heat.driftC(projected.x, projected.z);

        // weatherDeltaC(withSeason=false) = private(false, true) - private(false, false).
        // The with-weather branch goes through HeatField.airC (which adds driftC), while the
        // no-weather branch does not, so the delta contains drift + weather + seasonal events.
        double weatherDeltaNoSeason = sim.weatherDeltaC(level, projected.x, projected.y, projected.z, false);
        double seasonalEvents = seasonalEventOffsetC(sim, level, projected.x, projected.y, projected.z);
        sample.seasonalEvents = seasonalEvents;
        sample.weather = Double.isFinite(weatherDeltaNoSeason) && Double.isFinite(seasonalEvents)
                && Double.isFinite(sample.drift)
                ? weatherDeltaNoSeason - seasonalEvents - sample.drift
                : Double.NaN;

        // private(false, false) does not call HeatField.airC, so it contains no drift:
        // rawNoSeason + altitudeTemperatureOffset(64) + cave.
        double noSeasonNoWeather = privateTemperatureC(sim, level, projected.x, projected.y, projected.z, false, false);
        sample.cave = Double.isFinite(noSeasonNoWeather) && Double.isFinite(rawNoSeason)
                ? noSeasonNoWeather - rawNoSeason
                : Double.NaN;

        double temperatureC = sim.temperatureC(level, projected.x, projected.y, projected.z);
        if (Double.isFinite(temperatureC) && Double.isFinite(sample.rawWithSeason) && Double.isFinite(sample.drift)
                && Double.isFinite(sample.weather) && Double.isFinite(sample.seasonalEvents)
                && Double.isFinite(sample.cave)) {
            sample.profileOffset = temperatureC
                    - (sample.rawWithSeason + sample.drift + sample.weather + sample.seasonalEvents + sample.cave);
        }
        double measured = safeMeasure(level, blockPos);
        sample.local = Double.isFinite(measured) && Double.isFinite(temperatureC)
                ? measured - temperatureC
                : Double.NaN;
        sample.finalC = measured;
        sample.displayed = roundToTenth(measured);
        return sample;
    }

    // --- Reflection helpers (Create: Atmospherics / Create / Sable) -------------------------------

    private static Class<?> thermometerClass() {
        if (!thermometerClassResolved) {
            try {
                thermometerClass = Class.forName("com.enzonic.aeronauticswinds.blockentity.ThermometerBlockEntity");
            } catch (Throwable ignored) {
                thermometerClass = null;
            }
            thermometerClassResolved = true;
        }
        return thermometerClass;
    }

    private static double safeMeasure(Level level, BlockPos pos) {
        try {
            Method measure = thermometerMeasure;
            if (measure == null) {
                Class<?> type = thermometerClass();
                if (type == null) {
                    return Double.NaN;
                }
                measure = type.getMethod("measure", Level.class, BlockPos.class);
                thermometerMeasure = measure;
            }
            Object result = measure.invoke(null, level, pos);
            return result instanceof Double value ? value : Double.NaN;
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    private static double privateTemperatureC(
            WindsSim.Simulation sim, Level level, double x, double y, double z,
            boolean withSeason, boolean withWeather) {
        try {
            Method method = privateTemperatureCMethod;
            if (method == null) {
                method = sim.getClass().getDeclaredMethod(
                        "temperatureC", Level.class, double.class, double.class, double.class,
                        boolean.class, boolean.class);
                method.setAccessible(true);
                privateTemperatureCMethod = method;
            }
            Object result = method.invoke(sim, level, x, y, z, withSeason, withWeather);
            return result instanceof Double value ? value : Double.NaN;
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    private static double seasonalEventOffsetC(
            WindsSim.Simulation sim, Level level, double x, double y, double z) {
        try {
            Class<?> eventsClass = Class.forName("com.enzonic.aeronauticswinds.season.SeasonalEvents");
            Method enabled = eventsClass.getMethod("enabled");
            enabled.setAccessible(true);
            Object enabledResult = enabled.invoke(null);
            if (enabledResult instanceof Boolean flag && !flag) {
                return 0.0;
            }
            Method at = eventsClass.getMethod(
                    "at", Level.class, WindsSim.Simulation.class, double.class, double.class, double.class);
            at.setAccessible(true);
            Object event = at.invoke(null, level, sim, x, y, z);
            if (event == null) {
                return 0.0;
            }
            Method strength = eventsClass.getMethod(
                    "strength", Level.class, WindsSim.Simulation.class, double.class, double.class, double.class,
                    at.getReturnType());
            strength.setAccessible(true);
            Object strengthResult = strength.invoke(null, level, sim, x, y, z, event);
            Method offset = event.getClass().getMethod("temperatureOffsetC", double.class, boolean.class);
            offset.setAccessible(true);
            boolean canSeeSky = level.canSeeSky(BlockPos.containing(x, y, z));
            Object offsetResult = offset.invoke(event, ((Number) strengthResult).doubleValue(), canSeeSky);
            return offsetResult instanceof Number number ? number.doubleValue() : Double.NaN;
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    private static Vec3 projectOutOfSubLevel(Level level, Vec3 pos) {
        try {
            Class<?> sable = Class.forName("dev.ryanhcode.sable.Sable");
            Object helper = sable.getField("HELPER").get(null);
            Method method = helper.getClass().getMethod("projectOutOfSubLevel", Level.class, Vec3.class);
            Object result = method.invoke(helper, level, pos);
            if (result instanceof Vec3 projected) {
                return projected;
            }
        } catch (Throwable ignored) {
        }
        return pos;
    }

    private static BlockPos findNearestThermometer(ServerLevel level, ServerPlayer player) {
        Class<?> type = thermometerClass();
        if (type == null) {
            return null;
        }
        BlockPos playerBlock = player.blockPosition();
        int playerChunkX = playerBlock.getX() >> 4;
        int playerChunkZ = playerBlock.getZ() >> 4;
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();

        BlockPos best = null;
        double bestDistanceSq = Double.MAX_VALUE;
        for (int cx = playerChunkX - THERMOMETER_RADIUS_CHUNKS; cx <= playerChunkX + THERMOMETER_RADIUS_CHUNKS; cx++) {
            for (int cz = playerChunkZ - THERMOMETER_RADIUS_CHUNKS; cz <= playerChunkZ + THERMOMETER_RADIUS_CHUNKS; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                    if (!type.isInstance(entry.getValue())) {
                        continue;
                    }
                    BlockPos pos = entry.getKey();
                    Vec3 projected = projectOutOfSubLevel(level, Vec3.atCenterOf(pos));
                    double dx = projected.x - px;
                    double dy = projected.y - py;
                    double dz = projected.z - pz;
                    double distanceSq = dx * dx + dy * dy + dz * dz;
                    if (distanceSq < bestDistanceSq) {
                        bestDistanceSq = distanceSq;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    // --- Formatting ---------------------------------------------------------------------------

    private static String pos(BlockPos pos) {
        return "(" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")";
    }

    private static String pos(Vec3 pos) {
        return String.format(Locale.ROOT, "(%.2f, %.2f, %.2f)", pos.x, pos.y, pos.z);
    }

    /** Rounds a Create: Atmospherics reading the same way {@code ThermometerBlockEntity.format} does. */
    private static double roundToTenth(double value) {
        return Double.isFinite(value) ? Math.round(value * 10.0) / 10.0 : Double.NaN;
    }

    /** Formats a Celsius value with two decimals, or {@code n/a} when it is not a real number. */
    private static String c(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "n/a";
    }

    /** Cold Sweat modifier contribution: {@code absent} when the modifier is not applied. */
    private static String cs(boolean present, double value) {
        return present ? c(value) : "absent";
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
