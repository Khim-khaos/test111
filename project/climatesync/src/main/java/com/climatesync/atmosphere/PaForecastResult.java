package com.climatesync.atmosphere;

/**
 * Values sampled from the Project Atmosphere regional forecast curves for one ClimateSync
 * region.
 * <p>
 * The forecast is generated at the single reference height
 * {@code AtmosphereEngine.PA_REFERENCE_Y} (64) so that the cache key does not depend on Y and
 * no provider-side altitude factor is applied. {@code referencePressureHpa} is the pressure at
 * that reference height; {@link AtmosphereEngine} converts it barometrically to the sample
 * height. Wind is in m/s and radians (angle the wind blows towards); the ClimateSync height and
 * terrain profiles are applied once afterwards.
 */
public record PaForecastResult(
        double referencePressureHpa,
        double relativeHumidity,
        double windBaseSpeedMps,
        double windAngleRadians,
        double windGustSpeedMps) {
}
