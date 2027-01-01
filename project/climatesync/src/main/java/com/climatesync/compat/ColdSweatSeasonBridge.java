package com.climatesync.compat;

import com.mojang.datafixers.util.Pair;
import com.momosoftworks.coldsweat.config.ConfigSettings;
import com.momosoftworks.coldsweat.data.codec.configuration.SeasonalTempData;
import com.momosoftworks.coldsweat.util.math.CSMath;
import net.minecraft.world.level.Level;
import sereneseasons.api.season.ISeasonState;
import sereneseasons.api.season.SeasonHelper;
import sereneseasons.init.ModConfig;

/**
 * Reproduces the seasonal temperature offset that Cold Sweat applies in
 * {@code SereneSeasonsTempModifier}, so Create: Atmospherics can use the exact same
 * value instead of its own {@code BiomeClimate.seasonFactor} curve.
 * <p>
 * The formula and the configuration source are the same as Cold Sweat's:
 * {@code ConfigSettings.SPRING_TEMPS / SUMMER_TEMPS / AUTUMN_TEMPS / WINTER_TEMPS}
 * (values in Minecraft temperature units), blended over the Serene Seasons sub-season,
 * and the Serene Seasons dimension whitelist is honoured. Only loaded after
 * {@link CompatState#hasColdSweatSeasons()} returned {@code true}.
 */
public final class ColdSweatSeasonBridge {
    /** Cold Sweat expresses absolute temperature in Minecraft units where 1 MC = 25 C. */
    private static final double CELSIUS_PER_MC = 25.0;

    private ColdSweatSeasonBridge() {
    }

    /**
     * Cold Sweat's configured seasonal ranges are only meaningful when Cold Sweat and its Serene
     * Seasons compatibility are installed.
     */
    public static boolean isAvailable() {
        return CompatState.hasColdSweatSeasons();
    }

    /**
     * @return the seasonal temperature offset in Celsius, or {@code 0.0} when the dimension is
     *         not whitelisted by Serene Seasons or the season data is unavailable
     */
    public static double seasonOffsetC(Level level) {
        if (level == null || ModConfig.seasons == null) {
            return 0.0;
        }
        if (!ModConfig.seasons.whitelistedDimensions.contains(level.dimension().location().toString())) {
            return 0.0;
        }

        ISeasonState season = SeasonHelper.getSeasonState(level);
        if (season == null) {
            return 0.0;
        }

        SeasonalTempData springTemps = ConfigSettings.SPRING_TEMPS.get();
        SeasonalTempData summerTemps = ConfigSettings.SUMMER_TEMPS.get();
        SeasonalTempData autumnTemps = ConfigSettings.AUTUMN_TEMPS.get();
        SeasonalTempData winterTemps = ConfigSettings.WINTER_TEMPS.get();
        if (springTemps == null || summerTemps == null || autumnTemps == null || winterTemps == null) {
            return 0.0;
        }

        Pair<Double, Double> startEndTemps = switch (season.getSubSeason()) {
            case EARLY_AUTUMN -> Pair.of(autumnTemps.getStartTemp(), autumnTemps.getMiddleTemp());
            case MID_AUTUMN -> Pair.of(autumnTemps.getMiddleTemp(), autumnTemps.getEndTemp());
            case LATE_AUTUMN -> Pair.of(autumnTemps.getEndTemp(), winterTemps.getStartTemp());
            case EARLY_WINTER -> Pair.of(winterTemps.getStartTemp(), winterTemps.getMiddleTemp());
            case MID_WINTER -> Pair.of(winterTemps.getMiddleTemp(), winterTemps.getEndTemp());
            case LATE_WINTER -> Pair.of(winterTemps.getEndTemp(), springTemps.getStartTemp());
            case EARLY_SPRING -> Pair.of(springTemps.getStartTemp(), springTemps.getMiddleTemp());
            case MID_SPRING -> Pair.of(springTemps.getMiddleTemp(), springTemps.getEndTemp());
            case LATE_SPRING -> Pair.of(springTemps.getEndTemp(), summerTemps.getStartTemp());
            case EARLY_SUMMER -> Pair.of(summerTemps.getStartTemp(), summerTemps.getMiddleTemp());
            case MID_SUMMER -> Pair.of(summerTemps.getMiddleTemp(), summerTemps.getEndTemp());
            case LATE_SUMMER -> Pair.of(summerTemps.getEndTemp(), autumnTemps.getStartTemp());
        };

        double startValue = startEndTemps.getFirst();
        double endValue = startEndTemps.getSecond();
        int subSeasonDays = Math.max(1, season.getSubSeasonDuration() / Math.max(1, season.getDayDuration()));
        int dayInSubSeason = season.getDay() % subSeasonDays;

        // Same blend and the same (float) cast Cold Sweat uses in SereneSeasonsTempModifier.
        double offsetMc = (double) ((float) CSMath.blend(startValue, endValue, (double) dayInSubSeason, 0.0, 8.0));
        return offsetMc * CELSIUS_PER_MC;
    }
}
