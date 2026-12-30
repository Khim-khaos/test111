package com.climatesync.compat;

import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Entry points called from the Create: Atmospherics mixin.
 * <p>
 * This class is only reachable through the {@code WindsSim$Simulation} mixin, which is
 * applied exclusively when Create: Atmospherics is present.
 */
public final class ClimateSyncHooks {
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
        BlockPos pos = BlockPos.containing(x, y, z);
        double celsius = EarthPlatformBridge.celsius(level, pos.getX(), pos.getY(), pos.getZ());
        if (!Double.isFinite(celsius)) {
            return Double.NaN;
        }

        boolean precipitation = BiomeWeather.biomeAt(level, pos).value().hasPrecipitation();
        double diurnalC = EarthPlatformBridge.diurnalDeltaC(celsius, level.getDayTime(), precipitation);

        double seasonC = 0.0;
        if (withSeason && CompatState.hasColdSweatSeasons()) {
            seasonC = ColdSweatSeasonBridge.seasonOffsetC(level);
        }

        return celsius + diurnalC + seasonC;
    }
}
