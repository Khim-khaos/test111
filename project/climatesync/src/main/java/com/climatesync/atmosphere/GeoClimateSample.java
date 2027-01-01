package com.climatesync.atmosphere;

/**
 * Normalized geographic + climatological sample for one cubic column.
 * <p>
 * It deliberately separates <b>climate normals</b> (latitude, longitude, elevation, CHELSA mean
 * temperature / annual precipitation / Koppen class, typical humidity, regional prevailing wind
 * direction and speed) from the <b>current weather</b> held by {@link AtmosphereSnapshot}
 * (current temperature, humidity, pressure, wind, gusts, cloud cover, precipitation, storms).
 * A climate normal is never interpreted as a current rain intensity.
 * <p>
 * Project Atmosphere 0.9.1.2 has no API that accepts geographic climate parameters: its
 * {@code HumidityGenerator} and {@code WindGenerator} read vanilla biomes. ClimateSync therefore
 * derives the weekly humidity and wind forecast curves itself from this sample (documented
 * estimates with {@link #origin()} and {@link #confidence()}) and only reuses the
 * biome-independent {@code PressureGenerator} for pressure.
 *
 * @param latitude latitude in degrees
 * @param longitude longitude in degrees
 * @param terrainElevationMeters EP rough terrain elevation in metres (NOT a block Y)
 * @param surfaceY local surface block Y (EP height top, or {@code Integer.MIN_VALUE} if unknown)
 * @param chelsaMeanTemperatureC CHELSA climate-normal mean temperature in Celsius
 * @param chelsaPrecipitationMm CHELSA climate-normal annual precipitation in mm/year
 * @param koppen CHELSA Koppen code (see {@code ClimateSource}, 0 = no data)
 * @param typicalHumidity estimated typical relative humidity in {@code 0..1}
 * @param typicalWindSpeedMps estimated regional typical wind speed in m/s
 * @param prevailingWindAngleRad estimated prevailing wind direction the wind blows towards (radians)
 * @param origin provenance of the values, e.g. {@code earthplatform_chelsa},
 *               {@code earthplatform_geography_estimate}, {@code fallback_estimate}
 * @param confidence 0..1 confidence of the estimated climate normal
 */
public record GeoClimateSample(
        double latitude,
        double longitude,
        double terrainElevationMeters,
        int surfaceY,
        double chelsaMeanTemperatureC,
        double chelsaPrecipitationMm,
        int koppen,
        double typicalHumidity,
        double typicalWindSpeedMps,
        double prevailingWindAngleRad,
        String origin,
        double confidence) {

    public static final String ORIGIN_CHELSA = "earthplatform_chelsa";
    public static final String ORIGIN_GEOGRAPHY_ESTIMATE = "earthplatform_geography_estimate";
    public static final String ORIGIN_FALLBACK = "fallback_estimate";

    public GeoClimateSample {
        latitude = clamp(finite(latitude, 0.0), -90.0, 90.0);
        longitude = clamp(finite(longitude, 0.0), -180.0, 180.0);
        terrainElevationMeters = finite(terrainElevationMeters, 0.0);
        chelsaMeanTemperatureC = finite(chelsaMeanTemperatureC, 0.0);
        chelsaPrecipitationMm = Math.max(0.0, finite(chelsaPrecipitationMm, 0.0));
        koppen = Math.max(0, koppen);
        typicalHumidity = clamp(finite(typicalHumidity, 0.5), 0.0, 1.0);
        typicalWindSpeedMps = Math.max(0.0, finite(typicalWindSpeedMps, 0.0));
        prevailingWindAngleRad = finite(prevailingWindAngleRad, 0.0);
        origin = origin == null ? ORIGIN_FALLBACK : origin;
        confidence = clamp(finite(confidence, 0.0), 0.0, 1.0);
    }

    /** @return {@code true} when real CHELSA climate normals were available for this column */
    public boolean hasChelsaNormal() {
        return ORIGIN_CHELSA.equals(origin);
    }

    private static double finite(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }
}
