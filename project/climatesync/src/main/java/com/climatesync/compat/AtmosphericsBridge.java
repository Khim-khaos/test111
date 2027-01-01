package com.climatesync.compat;

import com.climatesync.atmosphere.WindState;
import com.enzonic.aeronauticswinds.WindsSim;
import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;

/**
 * Bridge to Create: Atmospherics 2.1.1 ({@code aeronauticswinds}) wind and weather delta.
 * <p>
 * Only loaded after {@link CompatState#hasAtmospherics()} returned {@code true}.
 */
public final class AtmosphericsBridge {
    private AtmosphericsBridge() {
    }

    /**
     * Create: Atmospherics dynamic weather temperature delta in Celsius, without the season
     * term ({@code withSeason = false}). In cubic the season is owned by Serene Seasons /
     * ClimateSync, so the delta contains only heat field, rain, extreme weather and events.
     */
    public static double weatherDeltaC(Level level, double x, double y, double z) {
        if (level == null) {
            return 0.0;
        }
        try {
            WindsSim.Simulation simulation = WindsSim.forLevel(level);
            if (simulation == null) {
                return 0.0;
            }
            double delta = simulation.weatherDeltaC(level, x, y, z, false);
            return Double.isFinite(delta) ? delta : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /**
     * Precipitation flag from Create: Atmospherics' biome lookup, the same source the diurnal
     * term uses in {@code ClimateSyncHooks.airC}.
     */
    public static boolean biomePrecipitation(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        return BiomeWeather.biomeAt(level, pos).value().hasPrecipitation();
    }

    /**
     * Create: Atmospherics native wind field (synoptic flow, noise, gusts, altitude profile and
     * vertical thermals) sampled with the ClimateSync redirect bypassed. Used only as the
     * fallback base wind when Project Atmosphere is not selected/available, and for AW's
     * unique vertical thermal component when the base comes from Project Atmosphere.
     */
    public static WindState nativeWind(Level level, double x, double y, double z) {
        if (level == null) {
            return WindState.CALM;
        }
        Boolean previous = WindBypassContext.push();
        try {
            WindsSim.Simulation simulation = WindsSim.forLevel(level);
            if (simulation == null) {
                return WindState.CALM;
            }
            Vector3d wind = simulation.sampleWind(level, x, y, z);
            if (wind == null || !Double.isFinite(wind.x) || !Double.isFinite(wind.y) || !Double.isFinite(wind.z)) {
                return WindState.CALM;
            }
            double speed = Math.hypot(wind.x, wind.z);
            return new WindState(wind.x, wind.z, wind.y, speed);
        } catch (Throwable ignored) {
            return WindState.CALM;
        } finally {
            WindBypassContext.restore(previous);
        }
    }
}
