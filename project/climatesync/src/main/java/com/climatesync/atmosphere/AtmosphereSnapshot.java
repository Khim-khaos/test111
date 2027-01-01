package com.climatesync.atmosphere;

import net.minecraft.core.BlockPos;

/**
 * Immutable, mod-independent atmospheric snapshot for one sample position in
 * {@code earthplatform:cubic}.
 * <p>
 * Physical units: temperatures in Celsius, wind in metres per second (vector X/Z + vertical,
 * gust speed as magnitude), pressure in hPa, humidity / cloud cover / precipitation / storm
 * intensity as fractions in {@code 0..1}, latitude/longitude in degrees, elevation in metres.
 * {@link #airTemperatureC()} is the physical air temperature and never contains wind chill.
 * <p>
 * The record is self-validating: non-finite numbers are replaced with safe defaults and all
 * fractional values are clamped, so a corrupted provider or a network payload cannot inject
 * NaN/Inf into the temperature or wind pipeline.
 */
public record AtmosphereSnapshot(
        String dimension,
        BlockPos samplePosition,
        long sampledGameTick,
        double latitude,
        double longitude,
        double elevationMeters,
        double baselineTemperatureC,
        double seasonalDeltaC,
        double diurnalDeltaC,
        double weatherTemperatureDeltaC,
        double airTemperatureC,
        double relativeHumidity,
        double pressureHpa,
        double windX,
        double windZ,
        double windVertical,
        double windGustSpeed,
        double cloudCover,
        double precipitationIntensity,
        PrecipitationType precipitationType,
        double stormIntensity,
        ProviderStatus providerStatus,
        WeatherSource weatherSource,
        WindSource windSource,
        String fallbackReason,
        ProviderStatus weatherStatus,
        ProviderStatus windStatus,
        String weatherOwner,
        String seasonCurveSource,
        boolean seasonalTropical,
        String geoOrigin,
        double geoConfidence,
        double windBaseSpeedMps,
        double windHeightFactor,
        double windTerrainFactor,
        double heightAboveSurface,
        int surfaceY,
        String providerDetail) {

    public AtmosphereSnapshot {
        dimension = dimension == null ? "" : dimension;
        samplePosition = samplePosition == null ? BlockPos.ZERO : samplePosition.immutable();
        latitude = clamp(finite(latitude, 0.0), -90.0, 90.0);
        longitude = clamp(finite(longitude, 0.0), -180.0, 180.0);
        elevationMeters = finite(elevationMeters, 0.0);
        baselineTemperatureC = clampTemperature(finite(baselineTemperatureC, 0.0));
        seasonalDeltaC = clampDelta(finite(seasonalDeltaC, 0.0));
        diurnalDeltaC = clampDelta(finite(diurnalDeltaC, 0.0));
        weatherTemperatureDeltaC = clampDelta(finite(weatherTemperatureDeltaC, 0.0));
        airTemperatureC = clampTemperature(finite(airTemperatureC, baselineTemperatureC));
        relativeHumidity = clamp(finite(relativeHumidity, 0.0), 0.0, 1.0);
        pressureHpa = clamp(finite(pressureHpa, 1013.25), 800.0, 1100.0);
        windX = finite(windX, 0.0);
        windZ = finite(windZ, 0.0);
        windVertical = finite(windVertical, 0.0);
        windGustSpeed = Math.max(0.0, finite(windGustSpeed, 0.0));
        cloudCover = clamp(finite(cloudCover, 0.0), 0.0, 1.0);
        precipitationIntensity = clamp(finite(precipitationIntensity, 0.0), 0.0, 1.0);
        precipitationType = precipitationType == null ? PrecipitationType.NONE : precipitationType;
        stormIntensity = clamp(finite(stormIntensity, 0.0), 0.0, 1.0);
        providerStatus = providerStatus == null ? ProviderStatus.FALLBACK : providerStatus;
        weatherSource = weatherSource == null ? WeatherSource.CLIMATESYNC_FALLBACK : weatherSource;
        windSource = windSource == null ? WindSource.CLIMATESYNC_LOCAL : windSource;
        fallbackReason = fallbackReason == null ? "" : fallbackReason;
        weatherStatus = weatherStatus == null ? ProviderStatus.FALLBACK : weatherStatus;
        windStatus = windStatus == null ? ProviderStatus.FALLBACK : windStatus;
        weatherOwner = weatherOwner == null ? "unknown" : weatherOwner;
        seasonCurveSource = seasonCurveSource == null ? "none" : seasonCurveSource;
        geoOrigin = geoOrigin == null ? "unavailable" : geoOrigin;
        geoConfidence = clamp(finite(geoConfidence, 0.0), 0.0, 1.0);
        windBaseSpeedMps = Math.max(0.0, finite(windBaseSpeedMps, 0.0));
        windHeightFactor = Math.max(0.0, finite(windHeightFactor, 1.0));
        windTerrainFactor = Math.max(0.0, finite(windTerrainFactor, 1.0));
        heightAboveSurface = finite(heightAboveSurface, 0.0);
        providerDetail = providerDetail == null ? "" : providerDetail;
    }

    private static double finite(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static double clampTemperature(double value) {
        return clamp(value, -150.0, 100.0);
    }

    private static double clampDelta(double value) {
        return clamp(value, -120.0, 120.0);
    }

    public WindState wind() {
        return new WindState(windX, windZ, windVertical, windGustSpeed);
    }

    public boolean isFresh(long now, int ttlTicks) {
        long age = now - sampledGameTick;
        return age >= 0L && age <= Math.max(1, ttlTicks);
    }

    public long ageTicks(long now) {
        return Math.max(0L, now - sampledGameTick);
    }
}
