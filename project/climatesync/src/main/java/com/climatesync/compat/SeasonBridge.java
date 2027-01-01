package com.climatesync.compat;

import com.climatesync.ClimateSyncConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import sereneseasons.api.season.ISeasonState;
import sereneseasons.api.season.Season;
import sereneseasons.api.season.SeasonHelper;
import sereneseasons.init.ModConfig;

/**
 * Thin wrapper around the Serene Seasons 10.1.0.9 calendar API.
 * <p>
 * Only loaded after {@link CompatState#hasSereneSeasons()} returned {@code true}.
 * <p>
 * Responsibilities are split explicitly:
 * <ul>
 *   <li><b>Calendar:</b> Serene Seasons supplies the season phase (season, sub-season, day,
 *       durations, dimension whitelist).</li>
 *   <li><b>Temperature curve:</b> Cold Sweat's configured seasonal ranges
 *       ({@code ConfigSettings.SPRING/SUMMER/AUTUMN/WINTER_TEMPS}) are used when Cold Sweat is
 *       installed and the curve source resolves to {@code cold_sweat}; otherwise ClimateSync's
 *       own safe configurable curve is used (amplitude default 0.0, no invented offsets).</li>
 *   <li><b>Tropical regions:</b> Serene Seasons reports {@code usesTropicalSeasons(biome)} and
 *       {@code getTropicalSeason()}; the temperate temperature curve is scaled by
 *       {@code temperature.seasonal.tropicalScale} (default 0.0) so tropical positions do not
 *       receive temperate winter cooling.</li>
 *   <li><b>Hemispheres:</b> the installed Serene Seasons API exposes no hemisphere flag, so
 *       opposite-hemisphere seasons are <b>not</b> claimed to be supported.</li>
 * </ul>
 * The seasonal offset is applied exactly once, by the single consumer of
 * {@link #seasonalDeltaC(Level, BlockPos)} / {@code AtmosphereEngine}.
 */
public final class SeasonBridge {
    public static final String CURVE_COLD_SWEAT = "cold_sweat";
    public static final String CURVE_CLIMATESYNC = "climatesync";
    public static final String CURVE_NONE = "none";

    private SeasonBridge() {
    }

    /** Immutable snapshot of the Serene Seasons calendar at a level/position. */
    public record SeasonInfo(
            Season season,
            Season.SubSeason subSeason,
            Season.TropicalSeason tropicalSeason,
            int day,
            int subSeasonDuration,
            int dayDuration,
            int seasonCycleTicks,
            int cycleDuration,
            boolean whitelisted,
            boolean tropical) {
    }

    /**
     * @return the current season state at a position, or {@code null} when Serene Seasons is
     *         unavailable
     */
    public static SeasonInfo info(Level level, BlockPos pos) {
        if (level == null || ModConfig.seasons == null) {
            return null;
        }
        boolean whitelisted = ModConfig.seasons.whitelistedDimensions != null
                && ModConfig.seasons.whitelistedDimensions.contains(level.dimension().location().toString());
        ISeasonState state;
        try {
            state = SeasonHelper.getSeasonState(level);
        } catch (Throwable ignored) {
            return null;
        }
        if (state == null) {
            return null;
        }
        boolean tropical = isTropical(level, pos);
        Season.TropicalSeason tropicalSeason = null;
        try {
            tropicalSeason = state.getTropicalSeason();
        } catch (Throwable ignored) {
            // informational only
        }
        return new SeasonInfo(
                state.getSeason(),
                state.getSubSeason(),
                tropicalSeason,
                state.getDay(),
                state.getSubSeasonDuration(),
                state.getDayDuration(),
                state.getSeasonCycleTicks(),
                state.getCycleDuration(),
                whitelisted,
                tropical);
    }

    /** Diagnostic variant using the world shared spawn position for the tropical flag. */
    public static SeasonInfo info(Level level) {
        if (level == null) {
            return null;
        }
        BlockPos reference = BlockPos.ZERO;
        try {
            reference = level.getSharedSpawnPos();
        } catch (Throwable ignored) {
            // keep origin
        }
        return info(level, reference);
    }

    /** @return {@code true} when Serene Seasons treats the biome at {@code pos} as tropical */
    public static boolean isTropical(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        try {
            Holder<Biome> biome = level.getBiome(pos);
            return biome != null && SeasonHelper.usesTropicalSeasons(biome);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Seasonal temperature offset in Celsius for this position.
     * <p>
     * Applied exactly once by the unified temperature model. Returns {@code 0.0} when Serene
     * Seasons is absent/not whitelisted, when the season source is disabled, when the curve is
     * unavailable, or for tropical positions with the default tropical scale (0.0).
     */
    public static double seasonalDeltaC(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return 0.0;
        }
        if (!CompatState.hasSereneSeasons() || !ClimateSyncConfig.sereneSeasonsEnabled()) {
            return 0.0;
        }
        String source = ClimateSyncConfig.seasonSource();
        if (!"serene_seasons".equalsIgnoreCase(source)) {
            return 0.0;
        }
        SeasonInfo info = info(level, pos);
        if (info == null || !info.whitelisted()) {
            return 0.0;
        }
        String curve = resolveCurveSource();
        double offsetC;
        if (CURVE_COLD_SWEAT.equals(curve)) {
            try {
                offsetC = ColdSweatSeasonBridge.seasonOffsetC(level);
            } catch (Throwable ignored) {
                offsetC = climatesyncCurveC(info);
            }
        } else if (CURVE_CLIMATESYNC.equals(curve)) {
            offsetC = climatesyncCurveC(info);
        } else {
            offsetC = 0.0;
        }
        if (info.tropical()) {
            offsetC *= ClimateSyncConfig.seasonalTropicalScale();
        }
        return Double.isFinite(offsetC) ? offsetC : 0.0;
    }

    /** Seasonal offset for a level using its shared spawn position (diagnostics/legacy callers). */
    public static double seasonalDeltaC(Level level) {
        if (level == null) {
            return 0.0;
        }
        BlockPos reference = BlockPos.ZERO;
        try {
            reference = level.getSharedSpawnPos();
        } catch (Throwable ignored) {
            // keep origin
        }
        return seasonalDeltaC(level, reference);
    }

    /** @return the curve source actually used: {@code cold_sweat}, {@code climatesync} or {@code none} */
    public static String resolveCurveSource() {
        String configured = ClimateSyncConfig.seasonCurve();
        if ("cold_sweat".equalsIgnoreCase(configured)) {
            return CompatState.hasColdSweatSeasons() ? CURVE_COLD_SWEAT : CURVE_NONE;
        }
        if ("climatesync".equalsIgnoreCase(configured)) {
            return CURVE_CLIMATESYNC;
        }
        // auto: prefer the Cold Sweat configured ranges when that mod is installed
        return CompatState.hasColdSweatSeasons() ? CURVE_COLD_SWEAT : CURVE_CLIMATESYNC;
    }

    /** @return the curve source used for a specific position (diagnostics) */
    public static String curveSource(Level level, BlockPos pos) {
        if (level == null || pos == null || !CompatState.hasSereneSeasons()
                || !ClimateSyncConfig.sereneSeasonsEnabled()
                || !"serene_seasons".equalsIgnoreCase(ClimateSyncConfig.seasonSource())) {
            return CURVE_NONE;
        }
        SeasonInfo info = info(level, pos);
        if (info == null || !info.whitelisted()) {
            return CURVE_NONE;
        }
        String curve = resolveCurveSource();
        if (CURVE_COLD_SWEAT.equals(curve) && info.tropical() && ClimateSyncConfig.seasonalTropicalScale() == 0.0) {
            return CURVE_NONE;
        }
        return curve;
    }

    /**
     * ClimateSync's own seasonal curve: a documented sinusoidal model over the Serene Seasons
     * year with configurable amplitude in Celsius (default 0.0, so nothing is invented when Cold
     * Sweat is absent and the user did not configure an amplitude).
     */
    private static double climatesyncCurveC(SeasonInfo info) {
        double amplitude = ClimateSyncConfig.seasonalFallbackAmplitudeC();
        if (amplitude == 0.0 || info.cycleDuration() <= 0) {
            return 0.0;
        }
        double fraction = (double) Math.floorMod(info.seasonCycleTicks(), info.cycleDuration())
                / (double) info.cycleDuration();
        // peak in mid-summer (~0.375 of the Serene Seasons year)
        return amplitude * Math.sin(2.0 * Math.PI * (fraction - 0.125));
    }

    /** Stable identifier of the current season phase, used for cache invalidation. */
    public static String stamp(Level level) {
        SeasonInfo info = info(level);
        if (info == null) {
            return "none";
        }
        return info.season() + "/" + info.subSeason() + "/" + info.tropicalSeason() + "/"
                + info.day() + "/" + info.whitelisted();
    }
}
