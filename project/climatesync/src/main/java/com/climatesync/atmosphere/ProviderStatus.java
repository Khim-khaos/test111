package com.climatesync.atmosphere;

/**
 * Availability state of the provider that produced a value in an {@link AtmosphereSnapshot}.
 * <p>
 * The distinction between {@link #LIVE}, {@link #FORECAST} and {@link #PARTIAL} is important:
 * Project Atmosphere's live simulation is Overworld-only, so in {@code earthplatform:cubic} its
 * private {@code ForecastRegion} curves are always a <b>forecast</b>, never a live simulation.
 */
public enum ProviderStatus {
    /** Full current simulation of the provider is running for this dimension (not available in cubic for PA 0.9.1.2). */
    LIVE,
    /** Provider forecast curves are used; this is not a live simulation. */
    FORECAST,
    /** Some parameters come from the provider (forecast), the rest from the documented ClimateSync fallback. */
    PARTIAL,
    /** The provider was unavailable or disabled; the fallback model produced the values. */
    FALLBACK,
    /** The provider cannot support this dimension/operation in the installed version. */
    UNSUPPORTED,
    /** The adapter is disabled by configuration. */
    DISABLED,
    /** The provider failed and the fallback model produced the values. */
    ERROR
}
