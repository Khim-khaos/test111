package com.climatesync.atmosphere;

/** Origin of the base wind vector. Only one source is ever active at a time. */
public enum WindSource {
    /** Project Atmosphere regional wind forecast (WindVector: speed, angle, gust). */
    PROJECT_ATMOSPHERE,
    /** ClimateSync local fallback (Create: Atmospherics native wind field when available, else calm). */
    CLIMATESYNC_LOCAL
}
