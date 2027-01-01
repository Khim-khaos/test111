package com.climatesync.compat;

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
 * Only loaded after {@link CompatState#hasSereneSeasons()} returned {@code true}. Serene
 * Seasons is the single seasonal calendar: the seasonal temperature delta is taken from
 * {@link ColdSweatSeasonBridge} (the exact curve Cold Sweat applies), so the season is applied
 * exactly once in every consumer.
 */
public final class SeasonBridge {
    private SeasonBridge() {
    }

    /** Immutable snapshot of the Serene Seasons calendar at a level. */
    public record SeasonInfo(
            Season season,
            Season.SubSeason subSeason,
            int day,
            int subSeasonDuration,
            int dayDuration,
            int seasonCycleTicks,
            boolean whitelisted,
            boolean tropical) {
    }

    /**
     * @return the current season state, or {@code null} when Serene Seasons is unavailable or
     *         the level is not whitelisted for seasonal effects
     */
    public static SeasonInfo info(Level level) {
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
        boolean tropical = false;
        try {
            Holder<Biome> biome = level.getBiome(level.getSharedSpawnPos());
            tropical = biome != null && SeasonHelper.usesTropicalSeasons(biome);
        } catch (Throwable ignored) {
            // tropical flag is informational only
        }
        return new SeasonInfo(
                state.getSeason(),
                state.getSubSeason(),
                state.getDay(),
                state.getSubSeasonDuration(),
                state.getDayDuration(),
                state.getSeasonCycleTicks(),
                whitelisted,
                tropical);
    }

    /**
     * Seasonal temperature offset in Celsius for this level, or {@code 0.0} when Serene
     * Seasons is not whitelisted, Cold Sweat is absent or the season data is unavailable.
     */
    public static double seasonalDeltaC(Level level) {
        if (level == null || !CompatState.hasColdSweatSeasons()) {
            return 0.0;
        }
        return ColdSweatSeasonBridge.seasonOffsetC(level);
    }

    /** Stable identifier of the current season phase, used for cache invalidation. */
    public static String stamp(Level level) {
        SeasonInfo info = info(level);
        if (info == null) {
            return "none";
        }
        return info.season() + "/" + info.subSeason() + "/" + info.day() + "/" + info.whitelisted();
    }
}
