package com.climatesync.atmosphere;

/** Availability state of the provider that produced an {@link AtmosphereSnapshot}. */
public enum ProviderStatus {
    /** All requested values came from the selected providers. */
    OK,
    /** Some values came from the selected providers, the rest from the documented fallback. */
    PARTIAL,
    /** The provider was unavailable or disabled; the fallback model produced the snapshot. */
    FALLBACK,
    /** The adapter is disabled by configuration. */
    DISABLED,
    /** The required mod or data source is not installed. */
    UNAVAILABLE,
    /** The provider does not support this dimension (Project Atmosphere live simulation is Overworld-only). */
    UNSUPPORTED_DIMENSION,
    /** The provider failed and the fallback model produced the snapshot. */
    ERROR
}
