package com.climatesync.compat;

import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Entry points called from the Create: Atmospherics mixin.
 * <p>
 * This class is only reachable through the {@code WindsSim$Simulation} mixin, which is
 * applied exclusively when Create: Atmospherics is present.
 */
public final class ClimateSyncHooks {
    // --- Mixin interception counters (diagnostics only, never affect the temperature) ---
    // A counter above zero proves that the mixin was applied AND that the wrapped instruction
    // actually matched at runtime (require = 0 alone would not prove it).
    private static final AtomicLong AIR_C_SERVER_REPLACED = new AtomicLong();
    private static final AtomicLong AIR_C_SERVER_ORIGINAL = new AtomicLong();
    private static final AtomicLong AIR_C_CLIENT_ORIGINAL = new AtomicLong();
    private static final AtomicLong ALT_SERVER_REPLACED = new AtomicLong();
    private static final AtomicLong ALT_SERVER_ORIGINAL = new AtomicLong();
    private static final AtomicLong ALT_CLIENT_ORIGINAL = new AtomicLong();
    private static final AtomicLong SAMPLE_WIND_SERVER_REPLACED = new AtomicLong();
    private static final AtomicLong SAMPLE_WIND_SERVER_ORIGINAL = new AtomicLong();
    private static final AtomicLong SAMPLE_WIND_CLIENT_ORIGINAL = new AtomicLong();
    private static final AtomicLong SAMPLE_TEMP_SERVER_REPLACED = new AtomicLong();
    private static final AtomicLong SAMPLE_TEMP_SERVER_ORIGINAL = new AtomicLong();
    private static final AtomicLong SAMPLE_TEMP_CLIENT_ORIGINAL = new AtomicLong();
    private static final AtomicLong WIND_TO_SERVER_REPLACED = new AtomicLong();
    private static final AtomicLong WIND_TO_SERVER_ORIGINAL = new AtomicLong();
    private static final AtomicLong WIND_TO_CLIENT_ORIGINAL = new AtomicLong();
    private static final AtomicLong WEATHER_DELTA_SUPPRESSED = new AtomicLong();
    private static volatile boolean lastWithSeasonSeen;
    private static volatile boolean lastWithSeason;

    private ClimateSyncHooks() {
    }

    /** @return {@code true} only for {@code earthplatform:cubic} */
    public static boolean isCubic(Level level) {
        return level != null && CompatState.CUBIC_DIMENSION.equals(level.dimension().location().toString());
    }

    /**
     * @return {@code true} when Create: Atmospherics should use Earth Platform's climate in
     *         this level: the dimension is {@code earthplatform:cubic} and an Earth Platform
     *         generator actually backs it (on the client the generator is not available)
     */
    public static boolean shouldUseEarthClimate(Level level) {
        return isCubic(level) && CompatState.hasEarthPlatform() && EarthPlatformBridge.hasEarth(level);
    }

    /**
     * Replaces {@code BiomeClimate.airC(season, day)} in {@code earthplatform:cubic}.
     * <p>
     * Returns the absolute air temperature before weather and before the local
     * {@code HeatField.driftC} term, all of which Create: Atmospherics adds afterwards:
     * <ul>
     *   <li>Earth Platform {@code EarthTemperature.celsius} — geographic climate, already
     *       including Earth Platform's own altitude lapse rate;</li>
     *   <li>Earth Platform diurnal swing, taken from the very same
     *       {@code EarthTemperature.coldSweatDiurnal} formula Cold Sweat uses;</li>
     *   <li>Cold Sweat's Serene Seasons offset when {@code withSeason} is set. The weather
     *       delta ({@code weatherDeltaC} with {@code withSeason = false}, as used by
     *       {@code ClimateTempModifier}) therefore never contains the season twice.</li>
     * </ul>
     * The altitude offset of Create: Atmospherics is removed separately in the mixin.
     *
     * @return the replacement temperature in Celsius, or {@code NaN} to keep the original
     */
    public static double airC(Level level, double x, double y, double z, boolean withSeason) {
        // Delegates to the single AtmosphereEngine component method (non-recursive: it does
        // not request a snapshot, so Create: Atmospherics' own weatherDeltaC call chain cannot
        // re-enter snapshot computation). The seasonal offset comes from the single season
        // provider (Serene Seasons calendar + Cold Sweat/ClimateSync curve), not only from Cold
        // Sweat.
        return com.climatesync.atmosphere.AtmosphereEngine.airCWithoutWeather(level, x, y, z, withSeason);
    }

    // --- Mixin interception counters (diagnostics only) ---

    /**
     * Records that the {@code BiomeClimate.airC} wrap ran for a cubic level.
     *
     * @param replaced {@code true} when the Earth Platform replacement was returned,
     *                 {@code false} when the original Create: Atmospherics value was kept
     */
    public static void noteAirC(Level level, boolean withSeason, boolean replaced) {
        if (level == null || !isCubic(level)) {
            return;
        }
        lastWithSeason = withSeason;
        lastWithSeasonSeen = true;
        if (level.isClientSide) {
            // The Earth Platform generator is server-side only, so the client always keeps the
            // original value here; counting it proves the mixin also applied on the client.
            AIR_C_CLIENT_ORIGINAL.incrementAndGet();
        } else if (replaced) {
            AIR_C_SERVER_REPLACED.incrementAndGet();
        } else {
            AIR_C_SERVER_ORIGINAL.incrementAndGet();
        }
    }

    /**
     * Records that the {@code SeaLevel.altitude} wrap ran for a cubic level.
     *
     * @param replaced {@code true} when the altitude was pinned to 64 (Earth Platform climate),
     *                 {@code false} when the original altitude was kept
     */
    public static void noteAltitude(Level level, boolean replaced) {
        if (level == null || !isCubic(level)) {
            return;
        }
        if (level.isClientSide) {
            ALT_CLIENT_ORIGINAL.incrementAndGet();
        } else if (replaced) {
            ALT_SERVER_REPLACED.incrementAndGet();
        } else {
            ALT_SERVER_ORIGINAL.incrementAndGet();
        }
    }

    public static long airCServerReplaced() {
        return AIR_C_SERVER_REPLACED.get();
    }

    public static long airCServerOriginal() {
        return AIR_C_SERVER_ORIGINAL.get();
    }

    public static long airCClientOriginal() {
        return AIR_C_CLIENT_ORIGINAL.get();
    }

    public static long altitudeServerReplaced() {
        return ALT_SERVER_REPLACED.get();
    }

    public static long altitudeServerOriginal() {
        return ALT_SERVER_ORIGINAL.get();
    }

    public static long altitudeClientOriginal() {
        return ALT_CLIENT_ORIGINAL.get();
    }

    /** @return whether the {@code airC} wrap has observed any cubic call yet */
    public static boolean lastWithSeasonSeen() {
        return lastWithSeasonSeen;
    }

    /** @return the {@code withSeason} flag of the most recent cubic {@code airC} call */
    public static boolean lastWithSeason() {
        return lastWithSeason;
    }

    // --- Wind / sample counters (diagnostics only) ---

    /** Records that the {@code sample} wind redirect ran for a cubic level. */
    public static void noteSampleWind(Level level, boolean replaced) {
        if (level == null || !isCubic(level)) {
            return;
        }
        if (level.isClientSide) {
            SAMPLE_WIND_CLIENT_ORIGINAL.incrementAndGet();
        } else if (replaced) {
            SAMPLE_WIND_SERVER_REPLACED.incrementAndGet();
        } else {
            SAMPLE_WIND_SERVER_ORIGINAL.incrementAndGet();
        }
    }

    /** Records that the {@code sample} temperature redirect ran for a cubic level. */
    public static void noteSampleTemperature(Level level, boolean replaced) {
        if (level == null || !isCubic(level)) {
            return;
        }
        if (level.isClientSide) {
            SAMPLE_TEMP_CLIENT_ORIGINAL.incrementAndGet();
        } else if (replaced) {
            SAMPLE_TEMP_SERVER_REPLACED.incrementAndGet();
        } else {
            SAMPLE_TEMP_SERVER_ORIGINAL.incrementAndGet();
        }
    }

    /** Records that the {@code sampleWindTo} redirect ran for a cubic level. */
    public static void noteWindTo(Level level, boolean replaced) {
        if (level == null || !isCubic(level)) {
            return;
        }
        if (level.isClientSide) {
            WIND_TO_CLIENT_ORIGINAL.incrementAndGet();
        } else if (replaced) {
            WIND_TO_SERVER_REPLACED.incrementAndGet();
        } else {
            WIND_TO_SERVER_ORIGINAL.incrementAndGet();
        }
    }

    public static long sampleWindServerReplaced() {
        return SAMPLE_WIND_SERVER_REPLACED.get();
    }

    public static long sampleWindServerOriginal() {
        return SAMPLE_WIND_SERVER_ORIGINAL.get();
    }

    public static long sampleWindClientOriginal() {
        return SAMPLE_WIND_CLIENT_ORIGINAL.get();
    }

    public static long sampleTemperatureServerReplaced() {
        return SAMPLE_TEMP_SERVER_REPLACED.get();
    }

    public static long sampleTemperatureServerOriginal() {
        return SAMPLE_TEMP_SERVER_ORIGINAL.get();
    }

    public static long sampleTemperatureClientOriginal() {
        return SAMPLE_TEMP_CLIENT_ORIGINAL.get();
    }

    public static long windToServerReplaced() {
        return WIND_TO_SERVER_REPLACED.get();
    }

    public static long windToServerOriginal() {
        return WIND_TO_SERVER_ORIGINAL.get();
    }

    public static long windToClientOriginal() {
        return WIND_TO_CLIENT_ORIGINAL.get();
    }

    /** Records that AW's Cold Sweat climate modifier weather-delta term was suppressed in cubic. */
    public static void noteWeatherDeltaSuppressed(Level level) {
        if (level != null && isCubic(level)) {
            WEATHER_DELTA_SUPPRESSED.incrementAndGet();
        }
    }

    public static long weatherDeltaSuppressed() {
        return WEATHER_DELTA_SUPPRESSED.get();
    }
}
