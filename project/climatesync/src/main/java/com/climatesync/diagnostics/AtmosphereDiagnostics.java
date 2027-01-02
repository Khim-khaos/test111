package com.climatesync.diagnostics;

import com.climatesync.ClimateSync;
import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.atmosphere.WindState;
import com.climatesync.compat.ColdSweatBridge;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.SeasonBridge;
import com.climatesync.compat.SimpleCloudsBridge;
import com.climatesync.compat.TwistermillBridge;
import com.climatesync.compat.coldsweat.ClimateSyncTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Diagnostics for the ClimateSync atmospheric adapter.
 * <p>
 * Disabled by default ({@code diagnostics.enabled = false}) and never changes any calculation:
 * it only reads the already cached snapshot and the mixin interception counters. Each category
 * can be toggled independently through {@code diagnostics.categories.*}.
 */
public final class AtmosphereDiagnostics {
    private AtmosphereDiagnostics() {
    }

    public static void log(ServerLevel level, ServerPlayer player) {
        if (!ClimateSyncConfig.diagnosticsEnabled() || !AtmosphereEngine.isActive(level)) {
            return;
        }
        AtmosphereSnapshot snapshot = AtmosphereEngine.getSnapshot(level, player.blockPosition());
        if (snapshot == null) {
            return;
        }
        StringBuilder out = new StringBuilder("[ClimateSync][diag] player=")
                .append(player.getName().getString())
                .append(" pos=").append(snapshot.samplePosition().toShortString());

        if (ClimateSyncConfig.diagProviders()) {
            out.append(" | providers status=").append(snapshot.providerStatus())
                    .append(" weather=").append(snapshot.weatherSource())
                    .append(" wind=").append(snapshot.windSource())
                    .append(" ep=").append(CompatState.versionOf("earthplatform"))
                    .append(" aw=").append(CompatState.versionOf("aeronauticswinds"))
                    .append(" pa=").append(CompatState.versionOf("projectatmosphere"))
                    .append(" tm=").append(CompatState.versionOf("twistermill"))
                    .append(" sc=").append(CompatState.versionOf("simpleclouds"))
                    .append(" cs=").append(CompatState.versionOf("cold_sweat"))
                    .append(" ss=").append(CompatState.versionOf("sereneseasons"))
                    .append(" snapshots=").append(AtmosphereEngine.snapshotsComputed())
                    .append(" cacheHits=").append(AtmosphereEngine.snapshotCacheHits())
                    .append(" cachedSnapshots=").append(AtmosphereEngine.cachedSnapshotCount())
                    .append(" cachedRegionWinds=").append(AtmosphereEngine.cachedRegionWindCount());
        }

        if (ClimateSyncConfig.diagGeoclimate()) {
            out.append(" | geoclimate lat=").append(fmt(snapshot.latitude()))
                    .append(" lon=").append(fmt(snapshot.longitude()))
                    .append(" elevM=").append(fmt(snapshot.elevationMeters()))
                    .append(" baselineC=").append(fmt(snapshot.baselineTemperatureC()))
                    .append(" origin=").append(snapshot.geoOrigin())
                    .append(" confidence=").append(fmt(snapshot.geoConfidence()))
                    .append(" surfaceY=").append(snapshot.surfaceY())
                    .append(" heightAboveSurface=").append(fmt(snapshot.heightAboveSurface()));
        }

        if (ClimateSyncConfig.diagSeason()) {
            out.append(" | season stamp=").append(AtmosphereEngine.seasonStamp(level))
                    .append(" deltaC=").append(fmt(snapshot.seasonalDeltaC()))
                    .append(" curve=").append(snapshot.seasonCurveSource())
                    .append(" tropical=").append(snapshot.seasonalTropical());
            if (CompatState.hasSereneSeasons()) {
                try {
                    SeasonBridge.SeasonInfo info = SeasonBridge.info(level);
                    if (info != null) {
                        out.append(" whitelisted=").append(info.whitelisted())
                                .append(" tropical=").append(info.tropical())
                                .append(" subSeason=").append(info.subSeason())
                                .append(" day=").append(info.day());
                    }
                } catch (Throwable ignored) {
                    out.append(" ss=error");
                }
            }
        }

        if (ClimateSyncConfig.diagWeather()) {
            out.append(" | weather diurnalC=").append(fmt(snapshot.diurnalDeltaC()))
                    .append(" weatherDeltaC=").append(fmt(snapshot.weatherTemperatureDeltaC()))
                    .append(" airC=").append(fmt(snapshot.airTemperatureC()))
                    .append(" humidity=").append(fmt(snapshot.relativeHumidity()))
                    .append(" pressureHpa=").append(fmt(snapshot.pressureHpa()))
                    .append(" cloud=").append(fmt(snapshot.cloudCover()))
                    .append(" precip=").append(fmt(snapshot.precipitationIntensity()))
                    .append(" precipType=").append(snapshot.precipitationType())
                    .append(" storm=").append(fmt(snapshot.stormIntensity()))
                    .append(" weatherStatus=").append(snapshot.weatherStatus())
                    .append(" weatherOwner=").append(snapshot.weatherOwner())
                    .append(" detail=").append(snapshot.providerDetail());
        }

        if (ClimateSyncConfig.diagWind()) {
            WindState wind = snapshot.wind();
            out.append(" | wind provider=").append(snapshot.windStatus())
                    .append(" baseSpeedMps=").append(fmt(snapshot.windBaseSpeedMps()))
                    .append(" heightFactor=").append(fmt(snapshot.windHeightFactor()))
                    .append(" terrainFactor=").append(fmt(snapshot.windTerrainFactor()))
                    .append(" x=").append(fmt(wind.x()))
                    .append(" z=").append(fmt(wind.z()))
                    .append(" vertical=").append(fmt(wind.vertical()))
                    .append(" gust=").append(fmt(wind.gustSpeed()))
                    .append(" speed=").append(fmt(wind.speed()))
                    .append(" bearingDeg=").append(fmt(wind.bearingDegrees()))
                    .append(" toDeg=").append(fmt(windToDeg(wind)))
                    .append(" cacheAgeTicks=").append(snapshot.ageTicks(level.getGameTime()))
                    .append(" paHits=").append(AtmosphereEngine.windPaHits())
                    .append(" localHits=").append(AtmosphereEngine.windLocalHits());
            appendWindDiag(out);
        }

        if (ClimateSyncConfig.diagColdSweat()) {
            out.append(" | coldsweat useClimateSyncWorldTemperature=")
                    .append(ClimateSyncConfig.useClimateSyncWorldTemperature());
            if (CompatState.hasColdSweat()) {
                try {
                    // Read the WORLD modifier list exactly once per diagnostic line. The list and
                    // the recorded lastInput/lastOutput values are only read; no modifier is added,
                    // removed, recalculated or re-applied, and the atmospheric temperature is not
                    // recomputed for diagnostics.
                    List<TempModifier> worldModifiers = ColdSweatBridge.worldModifiers(player);
                    out.append(" worldTraitC=").append(fmt(ColdSweatBridge.worldTraitC(player)));
                    double raw = ColdSweatBridge.rawWorldC(worldModifiers);
                    out.append(" rawWorldC=").append(Double.isNaN(raw) ? "n/a" : fmt(raw))
                            .append(" modifiers=").append(worldModifiers.size())
                            .append(" modifierBreakdown=").append(ColdSweatBridge.modifierBreakdown(worldModifiers));
                    appendExternalSummary(out);
                } catch (Throwable ignored) {
                    out.append(" cs=error");
                }
            }
        }

        if (ClimateSyncConfig.diagAtmospherics()) {
            out.append(" | atmospherics airC replaced=").append(ClimateSyncHooks.airCServerReplaced())
                    .append(" original=").append(ClimateSyncHooks.airCServerOriginal())
                    .append(" altReplaced=").append(ClimateSyncHooks.altitudeServerReplaced())
                    .append(" sampleWindReplaced=").append(ClimateSyncHooks.sampleWindServerReplaced())
                    .append(" sampleWindOriginal=").append(ClimateSyncHooks.sampleWindServerOriginal())
                    .append(" sampleTempReplaced=").append(ClimateSyncHooks.sampleTemperatureServerReplaced())
                    .append(" windToReplaced=").append(ClimateSyncHooks.windToServerReplaced())
                    .append(" weatherDeltaSuppressed=").append(ClimateSyncHooks.weatherDeltaSuppressed())
                    .append(" windChillCubic=0");
        }

        if (ClimateSyncConfig.diagSimpleClouds()) {
            if (CompatState.hasSimpleClouds()) {
                try {
                    SimpleCloudsBridge.Ownership ownership = SimpleCloudsBridge.ownership(level);
                    SimpleCloudsBridge.Capabilities capabilities = SimpleCloudsBridge.capabilities();
                    out.append(" | simpleclouds api=").append(ownership.apiAvailable())
                            .append(" externalControl=").append(ownership.externalWeatherControl())
                            .append(" manager=").append(ownership.managerPresent())
                            .append(" generatorActive=").append(ownership.cloudGeneratorActive())
                            .append(" vanillaWeather=").append(ownership.usesVanillaWeather())
                            .append(" owner=").append(ownership.owner())
                            .append(" externalToggle=").append(capabilities.externalWeatherControlToggle())
                            .append(" regionSpawn=").append(capabilities.cloudRegionSpawn())
                            .append(" regionEvents=").append(capabilities.cloudRegionEvents())
                            .append(" localPrecipSetter=").append(capabilities.localPrecipitationIntensitySetter());
                } catch (Throwable ignored) {
                    out.append(" | simpleclouds error");
                }
            } else {
                out.append(" | simpleclouds absent");
            }
        }

        if (ClimateSyncConfig.diagFallback()) {
            out.append(" | fallback reason=").append(snapshot.fallbackReason())
                    .append(" fallbackHits=").append(AtmosphereEngine.fallbackWeatherHits())
                    .append(" paForecastHits=").append(AtmosphereEngine.paForecastHits())
                    .append(" twistermillCubicSamples=").append(TwistermillBridge.cubicSamples())
                    .append(" twistermillOriginalFallbacks=").append(TwistermillBridge.originalFallbacks());
        }

        ClimateSync.LOGGER.info(out.toString());
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    /**
     * Appends the {@code climate_sync} external-temperature source summary to the coldsweat
     * section. Reads the snapshot of the last real {@code computeExternal} computation recorded
     * by {@link ClimateSyncTempModifier}; never re-runs the computation, so no extra cache
     * pollution or statistics are introduced.
     * <p>
     * In unified mode the GRID branch uses {@code AtmosphereSnapshot.airTemperatureC()} directly
     * ({@code snapshotAirUsed=true}): that value already contains the Earth Platform baseline,
     * diurnal, seasonal delta and weather delta, so {@code gridSnapshotAverageC} equals
     * {@code gridEffectiveBaseC + gridDiurnalC + gridSeasonC + gridWeatherC} and
     * {@code externalValueC} equals {@code totalBeforeOffsetsC + structureOffsetC +
     * dimensionOffsetC}. Cold Sweat {@code BIOME_TEMPS} entries are ignored for the base
     * temperature ({@code biomeOverrideSamples=0}); {@code biomeTempsIgnored} counts the samples
     * whose biome carries such an entry.
     */
    private static void appendExternalSummary(StringBuilder out) {
        ClimateSyncTempModifier.ExternalTemperature external = ClimateSyncTempModifier.lastExternal();
        if (external == null) {
            out.append(" externalSource=none");
            return;
        }
        out.append(" externalSource=").append(external.source())
                .append(" externalValueC=").append(fmt(external.valueC()))
                .append(" absolute=").append(external.absolute())
                .append(" dimensionOverride=").append(external.dimensionOverride())
                .append(" snapshotAirUsed=").append(external.snapshotAirUsed())
                .append(" gridSamples=").append(external.validSamples()).append("/").append(external.samples())
                .append(" epSamples=").append(external.epBaselineSamples())
                .append(" biomeOverrideSamples=").append(external.biomeOverrideSamples())
                .append(" biomeTempsIgnored=").append(external.biomeTempsEntriesIgnored())
                .append(" gridSnapshotAverageC=").append(fmt(external.averageSnapshotAirC()))
                .append(" gridEffectiveBaseC=").append(fmt(external.averageBaselineC()))
                .append(" gridDiurnalC=").append(fmt(external.averageDiurnalC()))
                .append(" gridSeasonC=").append(fmt(external.averageSeasonalC()))
                .append(" gridWeatherC=").append(fmt(external.averageWeatherC()))
                .append(" biomeOffsetC=").append(fmt(external.averageBiomeOffsetC()))
                .append(" structureOffsetC=").append(fmt(external.structureOffsetMc() * ClimateSyncTempModifier.CELSIUS_PER_MC))
                .append(" dimensionOffsetC=").append(fmt(external.dimensionOffsetMc() * ClimateSyncTempModifier.CELSIUS_PER_MC))
                .append(" totalBeforeOffsetsC=").append(fmt(external.totalBeforeOffsetsMc() * ClimateSyncTempModifier.CELSIUS_PER_MC))
                .append(" skippedUnderground=").append(external.skippedUnderground())
                .append(" skippedUnmapped=").append(external.skippedUnmapped())
                .append(" skippedDisabled=").append(external.skippedDisabled())
                .append(" skippedNoSnapshot=").append(external.skippedNoSnapshot())
                .append(" skippedNonFinite=").append(external.skippedNonFinite());
        if (!external.biomeEntries().isEmpty()) {
            out.append(" biomes=").append(external.biomeEntries().stream()
                    .map(e -> e.biomeId() + "[min=" + fmt(e.minMc() * ClimateSyncTempModifier.CELSIUS_PER_MC)
                            + ",max=" + fmt(e.maxMc() * ClimateSyncTempModifier.CELSIUS_PER_MC)
                            + ",csEntry=" + e.hasBiomeTempsEntry() + ",n=" + e.sampleCount() + "]")
                    .reduce((a, b) -> a + "," + b).orElse(""));
        }
    }

    /** Direction the wind blows TOWARDS in degrees [0, 360), standard math convention (0 = east). */
    private static double windToDeg(WindState wind) {
        double deg = Math.toDegrees(Math.atan2(wind.z(), wind.x())) % 360.0;
        return deg < 0.0 ? deg + 360.0 : deg;
    }

    /**
     * Appends the detailed wind diagnostic recorded by the last wind computation on this thread.
     * This is read-only; it never recomputes wind or affects the simulation.
     */
    private static void appendWindDiag(StringBuilder out) {
        AtmosphereEngine.WindDiag diag = AtmosphereEngine.lastWindDiag();
        if (diag == null) {
            out.append(" | windDiag=none");
            return;
        }
        out.append(" | windDiag provider=").append(diag.provider())
                .append(" srcAngleRad=").append(fmt(diag.providerAngleRad()))
                .append(" srcAngleDeg=").append(fmt(diag.providerAngleDeg()))
                .append(" srcSpeed=").append(fmt(diag.providerSpeedMps()))
                .append(" srcX=").append(fmt(diag.providerX()))
                .append(" srcZ=").append(fmt(diag.providerZ()))
                .append(" heightFactor=").append(fmt(diag.heightFactor()))
                .append(" terrainFactor=").append(fmt(diag.terrainFactor()))
                .append(" finalX=").append(fmt(diag.finalX()))
                .append(" finalZ=").append(fmt(diag.finalZ()))
                .append(" finalSpeed=").append(fmt(diag.finalSpeedMps()))
                .append(" finalGust=").append(fmt(diag.finalGustMps()))
                .append(" heightAboveSurface=").append(fmt(diag.heightAboveSurface()))
                .append(" toDeg=").append(fmt(diag.toDeg()))
                .append(" fromDeg=").append(fmt(diag.fromDeg()));
    }
}
