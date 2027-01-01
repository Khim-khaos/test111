package com.climatesync.compat;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.compat.EarthTemperature;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import net.minecraft.world.level.Level;

/**
 * Thin wrapper around Earth Platform's public temperature API.
 * <p>
 * Only loaded after {@link CompatState#hasEarthPlatform()} returned {@code true}.
 */
public final class EarthPlatformBridge {
    /** Cold Sweat expresses absolute temperature in Minecraft units where 1 MC = 25 C. */
    private static final double CELSIUS_PER_MC = 25.0;

    private EarthPlatformBridge() {
    }

    /**
     * @return {@code true} when this level is backed by an Earth Platform cubic generator,
     *         i.e. {@link EarthTemperature#celsius} can produce a real value here
     */
    public static boolean hasEarth(Level level) {
        return EarthTemperature.hasEarth(level);
    }

    /**
     * Absolute Earth Platform air temperature in Celsius at the given block position.
     * The value already includes the geographic CHELSA climate and Earth Platform's own
     * altitude lapse rate ({@code 0.0065 C per block above y=62}).
     *
     * @return the temperature, or {@code NaN} when no Earth Platform generator backs this level
     *         (for example on the client, where the generator is not available)
     */
    public static double celsius(Level level, int x, int y, int z) {
        return EarthTemperature.celsius(level, x, y, z);
    }

    /**
     * Diurnal part of Earth Platform's temperature, in Celsius.
     * <p>
     * This is exactly the same formula Cold Sweat receives through
     * {@code ColdSweatBiomeTempMixin}: {@link EarthTemperature#coldSweatDiurnal} returns
     * {@code celsius / 25 + swing * sin(dayTime * PI / 12000)}, with {@code swing = 0.45}
     * for dry biomes and {@code 0.28} for precipitating ones. Multiplying that result by
     * 25 gives the same value in Celsius, so phase, amplitude and the precipitation
     * dependency stay identical to Cold Sweat by construction.
     */
    public static double diurnalDeltaC(double celsius, long dayTime, boolean precipitation) {
        double withDiurnal = EarthTemperature.coldSweatDiurnal(celsius, dayTime, precipitation) * CELSIUS_PER_MC;
        return withDiurnal - celsius;
    }

    /** Geographic position and terrain elevation reported by Earth Platform. */
    public record GeoInfo(double latitude, double longitude, double elevationMeters) {
    }

    /**
     * Real geographic data of a cubic column: latitude/longitude from the Earth Platform
     * projection and the terrain elevation in metres.
     *
     * @return the geography, or {@code null} when no Earth Platform generator backs this level
     *         (including the client, where the generator is not available)
     */
    public static GeoInfo geography(Level level, int x, int z) {
        if (level == null) {
            return null;
        }
        CubeWorld cubeWorld = CubicLevel.of(level);
        if (!(cubeWorld instanceof ServerCubeWorld serverWorld)) {
            return null;
        }
        if (!(serverWorld.generator() instanceof EarthGenerator earth)) {
            return null;
        }
        GeoPoint point = earth.grid().tryGeographic(x + 0.5, z + 0.5);
        if (point == null) {
            return null;
        }
        double elevation = earth.roughMetres(x + 0.5, z + 0.5);
        if (!Double.isFinite(elevation)) {
            elevation = 0.0;
        }
        return new GeoInfo(point.latitude(), point.longitude(), elevation);
    }

    /**
     * Surface elevation in metres, used by the terrain wind model. Falls back to the world
     * height map when Earth Platform geography is not available.
     */
    public static double surfaceElevation(Level level, int x, int z) {
        GeoInfo info = geography(level, x, z);
        if (info != null) {
            return info.elevationMeters();
        }
        if (level == null) {
            return 0.0;
        }
        try {
            return level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }
}
