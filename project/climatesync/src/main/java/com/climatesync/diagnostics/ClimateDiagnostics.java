package com.climatesync.diagnostics;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.compat.ColdSweatBridge;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.DiurnalReference;
import com.climatesync.compat.EarthPlatformBridge;
import com.climatesync.compat.SableProjection;
import com.enzonic.aeronauticswinds.WindsSim;
import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import com.momosoftworks.coldsweat.api.temperature.modifier.BiomeTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import com.momosoftworks.coldsweat.config.ConfigSettings;
import com.momosoftworks.coldsweat.data.codec.configuration.BiomeTempData;
import com.momosoftworks.coldsweat.util.world.WorldHelper;
import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.Tags;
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

    // Cached Sable reflection handles: the diagnostics walk up to 49 biome sample points and
    // every block entity candidate, so resolving Class/Field/Method on each call would dominate.
    private static volatile Object sableHelper;
    private static volatile boolean sableHelperResolved;
    private static volatile Method sableGetContainingEntityMethod;
    private static volatile Method sableGetContainerMethod;
    private static volatile Method sableGetAllSubLevelsMethod;
    private static volatile Method sableGetPlotMethod;
    private static volatile Method sableGetPlotChunkMinMethod;
    private static volatile Method sableGetPlotChunkMaxMethod;
    private static volatile Method sableGetPlotCenterBlockMethod;
    private static volatile Method sableGetPlotLoadedChunksMethod;
    private static volatile Method sableGetChunkMethod;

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
                AtmosphereDiagnostics.log(level, player);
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
        Vec3 playerProjected = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(playerBlock));
        AtmosphericsSample playerSample = sampleAtmospherics(level, sim, playerBlock, playerProjected, dayTime);
        double atmosphericsAtPlayerDisplayed = roundToTenth(playerSample.finalC);

        // --- Create: Atmospherics at the real thermometer block (bounded search around the player) ---
        ThermometerSearch thermometerSearch = findNearestThermometer(level, player);
        BlockPos thermometerBlock = thermometerSearch.pos;
        boolean thermometerFound = thermometerBlock != null;
        boolean thermometerClassFound = thermometerClass() != null;
        Vec3 thermometerProjected = thermometerFound
                ? SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(thermometerBlock))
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

        // --- Sable: is the player inside a sublevel and does projection change coordinates? ---
        Vec3 playerBlockCenter = Vec3.atCenterOf(playerBlock);
        double sableProjectionDelta = playerProjected.distanceTo(playerBlockCenter);
        boolean sableProjectionChanged = sableProjectionDelta > 1.0e-6;
        boolean sablePlayerInSubLevel = sablePlayerInSubLevel(player);
        int sableSubLevelCount = sableSubLevels(level).size();

        // --- Central point biome: BiomeWeather.biomeAt vs level.getBiome / BiomeManager ---
        // BiomeWeather.biomeAt only falls back to getUncachedNoiseBiome (no BiomeManager zoom)
        // when ServerChunkCache.getChunkNow returns null, so the chunk state is logged too.
        Holder<Biome> centerBiomeAw = BiomeWeather.biomeAt(level, playerBlock);
        Holder<Biome> centerBiomeLevel = level.getBiome(playerBlock);
        Holder<Biome> centerBiomeManager = level.getBiomeManager().getBiome(playerBlock);
        boolean centerChunkLoaded = level.getChunkSource().getChunkNow(playerBlock.getX() >> 4, playerBlock.getZ() >> 4) != null;
        Holder<Biome> centerBiomeUncached = safeUncachedNoiseBiome(level, playerBlock);
        BlockPos thermometerWorldBlock = thermometerFound ? BlockPos.containing(thermometerProjected) : null;

        // --- Unified diurnal reference: the central position Create: Atmospherics uses ---
        // (player block centre projected out of any Sable sublevel, biome via BiomeWeather).
        // Cold Sweat's 49 samples now receive this flag through DiurnalSyncContext.
        BlockPos diurnalRefPos = DiurnalReference.referencePosition(level, playerBlock);
        Holder<Biome> diurnalRefBiome = DiurnalReference.referenceBiome(level, playerBlock);
        Boolean diurnalRefWet = null;
        if (diurnalRefBiome != null) {
            try {
                diurnalRefWet = diurnalRefBiome.value().hasPrecipitation();
            } catch (Throwable ignored) {
            }
        }

        // --- Cold Sweat BiomeTempModifier: reproduce its grid (49 points for a player) aggregated ---
        ColdSweatBiomeStats csBiomeStats = hasColdSweatWorld
                ? sampleColdSweatBiome(level, player, dayTime, worldModifiers, diurnalRefWet)
                : new ColdSweatBiomeStats();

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

        // Appended as a separate format call so the existing field order above stays untouched.
        String extra = String.format(
                Locale.ROOT,
                " biomeCenterAw=%s biomeCenterLevel=%s biomeCenterManager=%s biomeCenterUncached=%s "
                        + "precipitationCenterAw=%s precipitationCenterLevel=%s precipitationCenterManager=%s "
                        + "precipitationCenterUncached=%s centerChunkLoaded=%s "
                        + "coldSweatBiomeGridPoints=%d coldSweatBiomeSamples=%d coldSweatBiomeWetSamples=%d "
                        + "coldSweatBiomeDrySamples=%d coldSweatBiomeAverageBase=%s "
                        + "coldSweatBiomeAverageWetDiurnal=%s coldSweatBiomeAverageDryDiurnal=%s "
                        + "coldSweatBiomeAverageFinal=%s coldSweatBiomeSamplesByAwWet=%d "
                        + "coldSweatBiomePrecipMismatch=%d coldSweatBiomeNanSamples=%d coldSweatBiomeWetCoords=[%s] "
                        + "sablePlayerInSubLevel=%s sablePlayerBlockCenter=%s sablePlayerBlockCenterProjected=%s "
                        + "sableProjectionChanged=%s sableProjectionDelta=%s sableSubLevels=%d "
                        + "earthPlatformBaseOriginal=%s earthPlatformBaseProjected=%s "
                        + "thermometerClassFound=%s thermometerReason=%s thermometerSearchLoadedChunks=%d "
                        + "thermometerSearchBlockEntities=%d thermometerSearchCubeWorldCubes=%d "
                        + "thermometerSearchCubeWorldBlockEntities=%d thermometerSearchSubLevels=%d "
                        + "thermometerSearchSubLevelBlockEntities=%d "
                        + "thermometerBiomeAw=%s thermometerBiomeLevel=%s thermometerPrecipitationAw=%s "
                        + "thermometerPrecipitationLevel=%s "
                        + "coldSweatDiurnalReferencePosition=%s coldSweatDiurnalReferenceBiome=%s "
                        + "coldSweatDiurnalReferenceWet=%s coldSweatDiurnalAppliedWetSamples=%d "
                        + "coldSweatDiurnalAppliedDrySamples=%d coldSweatBiomeAverageAppliedDiurnal=%s",
                biomeId(centerBiomeAw), biomeId(centerBiomeLevel), biomeId(centerBiomeManager), biomeId(centerBiomeUncached),
                precip(centerBiomeAw), precip(centerBiomeLevel), precip(centerBiomeManager),
                precip(centerBiomeUncached), centerChunkLoaded,
                csBiomeStats.gridPoints, csBiomeStats.samples, csBiomeStats.wetSamples,
                csBiomeStats.drySamples, c(csBiomeStats.averageBase),
                c(csBiomeStats.averageWetDiurnal), c(csBiomeStats.averageDryDiurnal),
                c(csBiomeStats.averageFinal), csBiomeStats.awWetSamples,
                csBiomeStats.precipitationMismatch, csBiomeStats.nanSamples, csBiomeStats.wetCoords,
                sablePlayerInSubLevel, pos(playerBlockCenter), pos(playerProjected),
                sableProjectionChanged, String.format(Locale.ROOT, "%.4f", sableProjectionDelta), sableSubLevelCount,
                c(earthBase), c(playerSample.epBase),
                thermometerClassFound, thermometerSearch.reason, thermometerSearch.loadedChunks,
                thermometerSearch.blockEntities, thermometerSearch.cubeWorldCubes,
                thermometerSearch.cubeWorldBlockEntities, thermometerSearch.subLevels,
                thermometerSearch.subLevelBlockEntities,
                thermometerWorldBlock != null ? biomeId(BiomeWeather.biomeAt(level, thermometerWorldBlock)) : "n/a",
                thermometerWorldBlock != null ? biomeId(level.getBiome(thermometerWorldBlock)) : "n/a",
                thermometerWorldBlock != null ? precip(BiomeWeather.biomeAt(level, thermometerWorldBlock)) : "n/a",
                thermometerWorldBlock != null ? precip(level.getBiome(thermometerWorldBlock)) : "n/a",
                diurnalRefPos != null ? pos(diurnalRefPos) : "n/a",
                biomeId(diurnalRefBiome),
                diurnalRefWet == null ? "n/a" : diurnalRefWet.toString(),
                csBiomeStats.appliedWetSamples, csBiomeStats.appliedDrySamples,
                c(csBiomeStats.averageAppliedDiurnal));
        ClimateSync.LOGGER.info(message + extra);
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
        // Single seasonal source: AtmosphereEngine/SeasonBridge (Cold Sweat curve when present,
        // otherwise the ClimateSync fallback curve), matching the unified temperature pipeline.
        sample.epSeason = AtmosphereEngine.seasonalDeltaC(level, awPos);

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

    /**
     * Resolves every Sable handle once. Sable is an optional dependency, so a failure here must
     * never break the diagnostics: all callers treat a {@code null} handle as "not available".
     */
    private static void sableResolve() {
        if (sableHelperResolved) {
            return;
        }
        try {
            Class<?> sable = Class.forName("dev.ryanhcode.sable.Sable");
            Object helper = sable.getField("HELPER").get(null);
            sableHelper = helper;
            sableGetContainingEntityMethod = helper.getClass().getMethod("getContaining", Entity.class);

            Class<?> containerClass = Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer");
            sableGetContainerMethod = containerClass.getMethod("getContainer", Level.class);
            sableGetAllSubLevelsMethod = containerClass.getMethod("getAllSubLevels");

            Class<?> subLevelClass = Class.forName("dev.ryanhcode.sable.sublevel.SubLevel");
            sableGetPlotMethod = subLevelClass.getMethod("getPlot");

            Class<?> plotClass = Class.forName("dev.ryanhcode.sable.sublevel.plot.LevelPlot");
            sableGetPlotChunkMinMethod = plotClass.getMethod("getChunkMin");
            sableGetPlotChunkMaxMethod = plotClass.getMethod("getChunkMax");
            sableGetPlotCenterBlockMethod = plotClass.getMethod("getCenterBlock");
            sableGetPlotLoadedChunksMethod = plotClass.getMethod("getLoadedChunks");

            Class<?> holderClass = Class.forName("dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder");
            sableGetChunkMethod = holderClass.getMethod("getChunk");
        } catch (Throwable ignored) {
            sableHelper = null;
        }
        sableHelperResolved = true;
    }

    private static final class ThermometerSearch {
        BlockPos pos;
        String reason = "not_found";
        int loadedChunks;
        int blockEntities;
        int cubeWorldCubes;
        int cubeWorldBlockEntities;
        int subLevels;
        int subLevelBlockEntities;
    }

    private static final class ColdSweatBiomeStats {
        int gridPoints;
        int samples;
        int wetSamples;
        int drySamples;
        int awWetSamples;
        int precipitationMismatch;
        int nanSamples;
        int appliedWetSamples;
        int appliedDrySamples;
        double averageBase = Double.NaN;
        double averageWetDiurnal = Double.NaN;
        double averageDryDiurnal = Double.NaN;
        double averageAppliedDiurnal = Double.NaN;
        double averageFinal = Double.NaN;
        String wetCoords = "none";
    }

    private static boolean sablePlayerInSubLevel(ServerPlayer player) {
        sableResolve();
        Method method = sableGetContainingEntityMethod;
        Object helper = sableHelper;
        if (method == null || helper == null) {
            return false;
        }
        try {
            return method.invoke(helper, player) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** @return the loaded Sable sublevels of this level, or an empty list when Sable is absent */
    private static Collection<?> sableSubLevels(Level level) {
        sableResolve();
        Method containerMethod = sableGetContainerMethod;
        Method allMethod = sableGetAllSubLevelsMethod;
        if (containerMethod == null || allMethod == null) {
            return List.of();
        }
        try {
            Object container = containerMethod.invoke(null, level);
            if (container == null) {
                return List.of();
            }
            Object all = allMethod.invoke(container);
            if (all instanceof Collection<?> subLevels) {
                return subLevels;
            }
        } catch (Throwable ignored) {
        }
        return List.of();
    }

    /**
     * Replays {@code BiomeTempModifier}'s point selection for a player ({@code Samples = 49},
     * a 7x7 grid with step 10 around the player, same Y) without changing Cold Sweat behaviour,
     * and aggregates the result instead of logging 49 lines.
     * <p>
     * Each point uses the biome source Cold Sweat uses ({@code BiomeManager.getBiome}), the
     * Earth Platform base at that point and {@code EarthTemperature.coldSweatDiurnal}'s wet/dry
     * amplitude. The precipitation flag from {@code BiomeWeather.biomeAt} (Create: Atmospherics)
     * is recorded separately for comparison.
     * <p>
     * The grid composition ({@code wetSamples}/{@code drySamples}/{@code precipitationMismatch})
     * is always computed from each sample's own biome. The applied diurnal statistics use the
     * central reference flag when it is available (which is what Cold Sweat now receives through
     * {@link DiurnalSyncContext}), falling back to the sample's own flag otherwise.
     */
    private static ColdSweatBiomeStats sampleColdSweatBiome(
            ServerLevel level, ServerPlayer player, long dayTime, List<TempModifier> worldModifiers,
            Boolean referenceWet) {
        ColdSweatBiomeStats stats = new ColdSweatBiomeStats();
        if (!CompatState.hasColdSweat()) {
            return stats;
        }
        int samples = 49;
        for (TempModifier modifier : worldModifiers) {
            if (modifier instanceof BiomeTempModifier biomeModifier) {
                CompoundTag nbt = biomeModifier.getNBT();
                if (nbt != null && nbt.contains("Samples")) {
                    int value = nbt.getInt("Samples");
                    if (value > 0) {
                        samples = value;
                    }
                }
                break;
            }
        }
        BlockPos center;
        List<BlockPos> points;
        try {
            center = WorldHelper.sublevelToWorld(level, player.blockPosition());
            points = level.dimensionType().hasCeiling()
                    ? WorldHelper.getPositionCube(center, (int) Math.sqrt(samples), 10)
                    : WorldHelper.getPositionGrid(center, samples, 10);
        } catch (Throwable ignored) {
            return stats;
        }
        if (points == null) {
            return stats;
        }
        stats.gridPoints = points.size();
        Map<Holder<Biome>, BiomeTempData> biomeTemps;
        try {
            biomeTemps = ConfigSettings.BIOME_TEMPS.get(level.registryAccess());
        } catch (Throwable ignored) {
            biomeTemps = Map.of();
        }
        if (biomeTemps == null) {
            biomeTemps = Map.of();
        }
        double sumBase = 0.0;
        double sumWet = 0.0;
        double sumDry = 0.0;
        double sumApplied = 0.0;
        double sumFinal = 0.0;
        List<String> wetCoords = new ArrayList<>();
        for (BlockPos samplePos : points) {
            Holder<Biome> biomeCs = level.getBiomeManager().getBiome(samplePos);
            if (biomeCs.is(Tags.Biomes.IS_UNDERGROUND) || biomeCs.unwrapKey().isEmpty()) {
                continue;
            }
            BiomeTempData data = biomeTemps.get(biomeCs);
            if (data != null && data.isDisabled()) {
                continue;
            }
            Holder<Biome> biomeAw = BiomeWeather.biomeAt(level, samplePos);
            double epBase = EarthPlatformBridge.celsius(level, samplePos.getX(), samplePos.getY(), samplePos.getZ());
            if (!Double.isFinite(epBase)) {
                stats.nanSamples++;
                continue;
            }
            boolean wetCs = biomeCs.value().hasPrecipitation();
            boolean wetAw = biomeAw.value().hasPrecipitation();
            double diurnalWet = EarthPlatformBridge.diurnalDeltaC(epBase, dayTime, true);
            double diurnalDry = EarthPlatformBridge.diurnalDeltaC(epBase, dayTime, false);
            // The flag Cold Sweat's Earth Platform hook will actually use for this sample:
            // the central reference flag when the scoped context is active, otherwise the
            // sample's own biome flag.
            boolean appliedWet = referenceWet != null ? referenceWet : wetCs;
            double diurnalApplied = EarthPlatformBridge.diurnalDeltaC(epBase, dayTime, appliedWet);
            if (!Double.isFinite(diurnalApplied) || !Double.isFinite(diurnalWet) || !Double.isFinite(diurnalDry)) {
                stats.nanSamples++;
                continue;
            }
            stats.samples++;
            if (wetCs) {
                stats.wetSamples++;
                if (wetCoords.size() < 8) {
                    wetCoords.add(pos(samplePos) + ":" + biomeId(biomeCs));
                }
            } else {
                stats.drySamples++;
            }
            if (wetAw) {
                stats.awWetSamples++;
            }
            if (wetCs != wetAw) {
                stats.precipitationMismatch++;
            }
            if (appliedWet) {
                stats.appliedWetSamples++;
            } else {
                stats.appliedDrySamples++;
            }
            sumBase += epBase;
            sumWet += diurnalWet;
            sumDry += diurnalDry;
            sumApplied += diurnalApplied;
            // The value Cold Sweat actually feeds into its average for this point:
            // Earth Platform base plus the applied diurnal swing.
            sumFinal += epBase + diurnalApplied;
        }
        if (stats.samples > 0) {
            stats.averageBase = sumBase / stats.samples;
            stats.averageWetDiurnal = sumWet / stats.samples;
            stats.averageDryDiurnal = sumDry / stats.samples;
            stats.averageAppliedDiurnal = sumApplied / stats.samples;
            stats.averageFinal = sumFinal / stats.samples;
        }
        stats.wetCoords = wetCoords.isEmpty() ? "none" : String.join(", ", wetCoords);
        return stats;
    }

    /**
     * The biome Create: Atmospherics falls back to when {@code ServerChunkCache.getChunkNow}
     * returns null: the generator's noise biome, without the {@code BiomeManager} zoom. Kept
     * separate from {@code BiomeWeather.biomeAt} so the log can show whether the two paths agree.
     */
    private static Holder<Biome> safeUncachedNoiseBiome(Level level, BlockPos pos) {
        try {
            return level.getUncachedNoiseBiome(
                    QuartPos.fromBlock(pos.getX()),
                    QuartPos.fromBlock(pos.getY()),
                    QuartPos.fromBlock(pos.getZ()));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String biomeId(Holder<Biome> biome) {
        if (biome == null) {
            return "n/a";
        }
        return biome.unwrapKey().map(key -> key.location().toString()).orElse("unregistered");
    }

    private static String precip(Holder<Biome> biome) {
        return biome == null ? "n/a" : String.valueOf(biome.value().hasPrecipitation());
    }

    private static ThermometerSearch findNearestThermometer(ServerLevel level, ServerPlayer player) {
        ThermometerSearch result = new ThermometerSearch();
        Class<?> type = thermometerClass();
        if (type == null) {
            result.reason = "class_not_found";
            return result;
        }

        // Search around the projected player position; when the player is not in a Sable
        // sublevel this is identical to the player's own position.
        Vec3 searchCenter = SableProjection.projectOutOfSubLevel(level, new Vec3(player.getX(), player.getY(), player.getZ()));
        BlockPos centerBlock = BlockPos.containing(searchCenter);
        int centerChunkX = centerBlock.getX() >> 4;
        int centerChunkZ = centerBlock.getZ() >> 4;
        double px = searchCenter.x;
        double py = searchCenter.y;
        double pz = searchCenter.z;

        BlockPos best = null;
        double bestDistanceSq = Double.MAX_VALUE;

        // Vanilla chunk block entities (kept for non-cubic / vanilla chunk storage).
        for (int cx = centerChunkX - THERMOMETER_RADIUS_CHUNKS; cx <= centerChunkX + THERMOMETER_RADIUS_CHUNKS; cx++) {
            for (int cz = centerChunkZ - THERMOMETER_RADIUS_CHUNKS; cz <= centerChunkZ + THERMOMETER_RADIUS_CHUNKS; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                result.loadedChunks++;
                for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                    result.blockEntities++;
                    if (!type.isInstance(entry.getValue())) {
                        continue;
                    }
                    BlockPos pos = entry.getKey();
                    Vec3 projected = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(pos));
                    double distanceSq = projected.distanceToSqr(px, py, pz);
                    if (distanceSq < bestDistanceSq) {
                        bestDistanceSq = distanceSq;
                        best = pos;
                    }
                }
            }
        }

        // Earth Platform cubic stores block entities in CubeWorld cubes, not in LevelChunk
        // block entity maps (CubicLevelMixin redirects Level.getBlockEntity/setBlockEntity).
        // cubesWithBlockEntities() only contains cubes that actually hold block entities, and
        // cubes outside the chunk radius are skipped before touching their block entity map.
        try {
            CubeWorld cubeWorld = CubicLevel.of(level);
            if (cubeWorld != null) {
                for (Cube cube : cubeWorld.cubesWithBlockEntities()) {
                    BlockPos cubeOrigin = cube.origin();
                    int cubeChunkX = cubeOrigin.getX() >> 4;
                    int cubeChunkZ = cubeOrigin.getZ() >> 4;
                    if (Math.abs(cubeChunkX - centerChunkX) > THERMOMETER_RADIUS_CHUNKS
                            || Math.abs(cubeChunkZ - centerChunkZ) > THERMOMETER_RADIUS_CHUNKS) {
                        continue;
                    }
                    result.cubeWorldCubes++;
                    for (Map.Entry<BlockPos, BlockEntity> entry : cube.blockEntities().entrySet()) {
                        result.cubeWorldBlockEntities++;
                        if (!type.isInstance(entry.getValue())) {
                            continue;
                        }
                        BlockPos pos = entry.getKey();
                        Vec3 projected = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(pos));
                        double distanceSq = projected.distanceToSqr(px, py, pz);
                        if (distanceSq < bestDistanceSq) {
                            bestDistanceSq = distanceSq;
                            best = pos;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Sable sublevels: their block entities live in separate plot chunks. Only sublevels
        // whose projected plot center is within the search radius (+ plot half diagonal) are
        // inspected, and only their already loaded chunks are visited.
        Collection<?> subLevels = sableSubLevels(level);
        result.subLevels = subLevels.size();
        double maxDistance = THERMOMETER_RADIUS_CHUNKS * 16.0;
        for (Object subLevel : subLevels) {
            if (subLevel == null) {
                continue;
            }
            Object plot;
            try {
                plot = sableGetPlotMethod.invoke(subLevel);
            } catch (Throwable ignored) {
                continue;
            }
            if (plot == null) {
                continue;
            }
            double plotReach = 0.0;
            try {
                Object minObj = sableGetPlotChunkMinMethod.invoke(plot);
                Object maxObj = sableGetPlotChunkMaxMethod.invoke(plot);
                if (minObj instanceof ChunkPos min && maxObj instanceof ChunkPos max) {
                    double halfX = ((max.x - min.x + 1) * 16.0) / 2.0;
                    double halfZ = ((max.z - min.z + 1) * 16.0) / 2.0;
                    plotReach = Math.sqrt(halfX * halfX + halfZ * halfZ);
                }
            } catch (Throwable ignored) {
            }
            try {
                BlockPos plotCenter = (BlockPos) sableGetPlotCenterBlockMethod.invoke(plot);
                Vec3 projectedCenter = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(plotCenter));
                if (projectedCenter.distanceTo(searchCenter) > maxDistance + plotReach) {
                    continue;
                }
            } catch (Throwable ignored) {
            }
            Object loaded;
            try {
                loaded = sableGetPlotLoadedChunksMethod.invoke(plot);
            } catch (Throwable ignored) {
                continue;
            }
            if (!(loaded instanceof Collection<?> holders)) {
                continue;
            }
            for (Object holder : holders) {
                if (holder == null) {
                    continue;
                }
                Object chunkObj;
                try {
                    chunkObj = sableGetChunkMethod.invoke(holder);
                } catch (Throwable ignored) {
                    continue;
                }
                if (!(chunkObj instanceof LevelChunk chunk)) {
                    continue;
                }
                for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                    result.subLevelBlockEntities++;
                    if (!type.isInstance(entry.getValue())) {
                        continue;
                    }
                    BlockPos pos = entry.getKey();
                    Vec3 projected = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(pos));
                    double distanceSq = projected.distanceToSqr(px, py, pz);
                    if (distanceSq < bestDistanceSq) {
                        bestDistanceSq = distanceSq;
                        best = pos;
                    }
                }
            }
        }

        result.pos = best;
        if (best != null) {
            result.reason = "found";
        } else if (result.loadedChunks == 0 && result.cubeWorldCubes == 0 && result.subLevels == 0) {
            result.reason = "no_loaded_chunks_or_sublevels";
        } else if (result.blockEntities == 0 && result.cubeWorldBlockEntities == 0
                && result.subLevelBlockEntities == 0) {
            result.reason = "no_block_entities";
        } else {
            result.reason = "no_thermometer_in_range";
        }
        return result;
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
