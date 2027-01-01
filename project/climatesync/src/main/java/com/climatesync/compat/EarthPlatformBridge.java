package com.climatesync.compat;

import com.climatesync.atmosphere.GeoClimateSample;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.ClimateSource;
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
        double elevation = roughMetres(earth, point.latitude(), point.longitude());
        return new GeoInfo(point.latitude(), point.longitude(), elevation);
    }

    private static double roughMetres(EarthGenerator earth, double latitude, double longitude) {
        try {
            // roughMetres expects latitude/longitude degrees (it projects them to block coordinates itself).
            double elevation = earth.roughMetres(latitude, longitude);
            return Double.isFinite(elevation) ? elevation : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /**
     * Local surface block Y of the cubic column (Earth Platform height top, no chunk load).
     *
     * @return surface block Y, or {@code Integer.MIN_VALUE} when Earth Platform cannot provide it
     */
    public static int surfaceBlockY(Level level, int x, int y, int z) {
        if (level == null || !hasEarth(level)) {
            return Integer.MIN_VALUE;
        }
        try {
            int depth = EarthTemperature.depthBelowSurface(level, x, y, z);
            return y + depth;
        } catch (Throwable ignored) {
            return Integer.MIN_VALUE;
        }
    }

    /**
     * Geographic + climatological sample for one cubic column.
     * <p>
     * Climate normals come from Earth Platform's CHELSA source ({@code climateIfLoaded}) when
     * the tiles for this column are loaded; otherwise a documented estimate derived from EP
     * latitude/elevation is returned with a low confidence and an explicit origin. EP does not
     * expose wind normals, relative humidity or distance to coast, so those fields are
     * documented approximations (see {@link GeoClimateSample}).
     */
    public static GeoClimateSample geoClimate(Level level, int x, int y, int z) {
        if (level == null) {
            return fallbackSample(0.0, 0.0, 0.0, Integer.MIN_VALUE);
        }
        CubeWorld cubeWorld = CubicLevel.of(level);
        if (!(cubeWorld instanceof ServerCubeWorld serverWorld)
                || !(serverWorld.generator() instanceof EarthGenerator earth)) {
            return fallbackSample(0.0, 0.0, 0.0, Integer.MIN_VALUE);
        }
        GeoPoint point = null;
        try {
            point = earth.grid().tryGeographic(x + 0.5, z + 0.5);
        } catch (Throwable ignored) {
            // handled below
        }
        if (point == null) {
            return fallbackSample(0.0, 0.0, 0.0, Integer.MIN_VALUE);
        }
        double latitude = point.latitude();
        double longitude = point.longitude();
        double elevation = roughMetres(earth, latitude, longitude);
        int surfaceY = surfaceBlockY(level, x, y, z);

        ClimateSource.Climate climate = null;
        try {
            climate = earth.climateIfLoaded(x + 0.5, y, z + 0.5);
        } catch (Throwable ignored) {
            // CHELSA tile not loaded yet
        }

        double typicalWindSpeed = estimateTypicalWindSpeed(latitude);
        double prevailingAngle = estimatePrevailingAngle(latitude);

        if (climate != null) {
            double precip = Math.max(0.0, climate.precipitation());
            double meanC = Double.isFinite(climate.meanTemperature()) ? climate.meanTemperature() : Double.NaN;
            if (Double.isFinite(meanC)) {
                double humidity = estimateHumidity(climate.koppen(), precip, meanC);
                return new GeoClimateSample(
                        latitude, longitude, elevation, surfaceY,
                        meanC, precip, climate.koppen(),
                        humidity, typicalWindSpeed, prevailingAngle,
                        GeoClimateSample.ORIGIN_CHELSA, 0.55);
            }
        }

        // CHELSA climate normals are not loaded: use EP's own analytic temperature fallback if
        // possible and mark the humidity as a low-confidence estimate.
        double meanC = Double.NaN;
        try {
            meanC = EarthTemperature.celsius(level, x, y, z);
        } catch (Throwable ignored) {
            // keep NaN
        }
        if (!Double.isFinite(meanC)) {
            return fallbackSample(latitude, longitude, elevation, surfaceY);
        }
        double humidity = clamp(0.35 + 0.25 * Math.cos(Math.toRadians(latitude)), 0.20, 0.75);
        return new GeoClimateSample(
                latitude, longitude, elevation, surfaceY,
                meanC, 0.0, 0,
                humidity, typicalWindSpeed, prevailingAngle,
                GeoClimateSample.ORIGIN_GEOGRAPHY_ESTIMATE, 0.30);
    }

    private static GeoClimateSample fallbackSample(double latitude, double longitude, double elevation, int surfaceY) {
        return new GeoClimateSample(
                latitude, longitude, elevation, surfaceY,
                0.0, 0.0, 0,
                0.5, 4.0, estimatePrevailingAngle(latitude),
                GeoClimateSample.ORIGIN_FALLBACK, 0.10);
    }

    /**
     * Documented estimate of typical relative humidity from CHELSA annual precipitation and
     * Koppen class (EP exposes no relative-humidity field). Confidence is low (0.55).
     */
    private static double estimateHumidity(int koppen, double precipitationMm, double meanTemperatureC) {
        if (koppen >= 5 && koppen <= 8) {
            // arid / semi-arid classes: BWK, BWH, BSK, BSH
            return clamp(0.22 + 0.25 * clamp(precipitationMm / 600.0, 0.0, 1.0), 0.15, 0.55);
        }
        double humidity = clamp(0.20 + 0.70 * Math.sqrt(clamp(precipitationMm / 2400.0, 0.0, 1.0)), 0.20, 0.90);
        if (meanTemperatureC < -5.0) {
            humidity *= 0.85;
        }
        return clamp(humidity, 0.15, 0.90);
    }

    /**
     * Documented latitudinal wind-speed estimate (m/s): trade-wind belt 4.5, westerlies 5.5,
     * polar easterlies 4.0. EP provides no wind normal, confidence is low (0.25).
     */
    private static double estimateTypicalWindSpeed(double latitude) {
        double abs = Math.abs(latitude);
        if (abs < 30.0) {
            return 4.5;
        }
        if (abs < 60.0) {
            return 5.5;
        }
        return 4.0;
    }

    /**
     * Documented prevailing wind direction (angle the wind blows towards, radians): trade winds
     * blow towards the west (PI), westerlies towards the east (0), polar easterlies towards the
     * west (PI). Southern hemisphere differences are not modelled (EP/SS provide no such data).
     */
    private static double estimatePrevailingAngle(double latitude) {
        double abs = Math.abs(latitude);
        if (abs < 30.0) {
            return Math.PI;
        }
        if (abs < 60.0) {
            return 0.0;
        }
        return Math.PI;
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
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
            if (!level.hasChunkAt(new net.minecraft.core.BlockPos(x, 0, z))) {
                return level.getSeaLevel();
            }
            return level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }
}
