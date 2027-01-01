package com.climatesync.atmosphere;

/**
 * Values sampled from Project Atmosphere's regional forecast for one ClimateSync region.
 * Pressure in hPa, humidity in fraction {@code 0..1}, wind in m/s and radians.
 */
public record PaForecastResult(
        double pressureHpa,
        double relativeHumidity,
        double windBaseSpeedMps,
        double windAngleRadians,
        double windGustSpeedMps) {
}
