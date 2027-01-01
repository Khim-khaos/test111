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
                    .append(" cacheHits=").append(AtmosphereEngine.snapshotCacheHits());
        }

        if (ClimateSyncConfig.diagGeoclimate()) {
            out.append(" | geoclimate lat=").append(fmt(snapshot.latitude()))
                    .append(" lon=").append(fmt(snapshot.longitude()))
                    .append(" elevM=").append(fmt(snapshot.elevationMeters()))
                    .append(" baselineC=").append(fmt(snapshot.baselineTemperatureC()));
        }

        if (ClimateSyncConfig.diagSeason()) {
            out.append(" | season stamp=").append(AtmosphereEngine.seasonStamp(level))
                    .append(" deltaC=").append(fmt(snapshot.seasonalDeltaC()));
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
                    .append(" storm=").append(fmt(snapshot.stormIntensity()));
        }

        if (ClimateSyncConfig.diagWind()) {
            WindState wind = snapshot.wind();
            out.append(" | wind x=").append(fmt(wind.x()))
                    .append(" z=").append(fmt(wind.z()))
                    .append(" vertical=").append(fmt(wind.vertical()))
                    .append(" gust=").append(fmt(wind.gustSpeed()))
                    .append(" speed=").append(fmt(wind.speed()))
                    .append(" bearingDeg=").append(fmt(wind.bearingDegrees()))
                    .append(" paHits=").append(AtmosphereEngine.windPaHits())
                    .append(" localHits=").append(AtmosphereEngine.windLocalHits());
        }

        if (ClimateSyncConfig.diagColdSweat()) {
            out.append(" | coldsweat useClimateSyncWorldTemperature=")
                    .append(ClimateSyncConfig.useClimateSyncWorldTemperature());
            if (CompatState.hasColdSweat()) {
                try {
                    out.append(" worldTraitC=").append(fmt(ColdSweatBridge.worldTraitC(player)));
                    double raw = ColdSweatBridge.rawWorldC(ColdSweatBridge.worldModifiers(player));
                    out.append(" rawWorldC=").append(Double.isNaN(raw) ? "n/a" : fmt(raw));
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
                    .append(" windChillCubic=0");
        }

        if (ClimateSyncConfig.diagSimpleClouds()) {
            if (CompatState.hasSimpleClouds()) {
                try {
                    SimpleCloudsBridge.Ownership ownership = SimpleCloudsBridge.ownership(level);
                    out.append(" | simpleclouds api=").append(ownership.apiAvailable())
                            .append(" externalControl=").append(ownership.externalWeatherControl())
                            .append(" manager=").append(ownership.managerPresent())
                            .append(" generatorActive=").append(ownership.cloudGeneratorActive())
                            .append(" vanillaWeather=").append(ownership.usesVanillaWeather())
                            .append(" owner=").append(ownership.owner());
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
                    .append(" paForecastHits=").append(AtmosphereEngine.paForecastHits());
        }

        ClimateSync.LOGGER.info(out.toString());
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
