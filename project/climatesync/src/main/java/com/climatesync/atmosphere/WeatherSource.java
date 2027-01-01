package com.climatesync.atmosphere;

/** Origin of the regional weather fields (pressure, humidity, wind base). */
public enum WeatherSource {
    /** Project Atmosphere forecast generators (private ClimateSync region, no PA global state). */
    PROJECT_ATMOSPHERE,
    /** ClimateSync fallback weather model. */
    CLIMATESYNC_FALLBACK
}
