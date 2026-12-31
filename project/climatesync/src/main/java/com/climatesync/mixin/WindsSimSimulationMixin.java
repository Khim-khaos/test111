package com.climatesync.mixin;

import com.climatesync.compat.ClimateSyncHooks;
import com.enzonic.aeronauticswinds.ocean.waves.SeaLevel;
import com.enzonic.aeronauticswinds.season.BiomeClimate;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Rewires Create: Atmospherics' air temperature model for {@code earthplatform:cubic}.
 * <p>
 * The target is the private six-argument method
 * {@code WindsSim$Simulation.temperatureC(Level, double, double, double, boolean, boolean)},
 * the common body behind the public {@code temperatureC} and {@code weatherDeltaC}.
 * Everything outside {@code earthplatform:cubic} is left untouched because both hooks
 * delegate to the original call for every other dimension.
 * <p>
 * Only two expressions are wrapped:
 * <ul>
 *   <li>{@code SeaLevel.altitude(level, y)} — in cubic Earth Platform already owns the
 *       altitude lapse rate, so Create: Atmospherics' own altitude offset is neutralised
 *       by pinning the value it uses to 64 (the offset is zero at and below that height);</li>
 *   <li>{@code BiomeClimate.airC(season, day)} — the artificial vanilla-biome lookup table
 *       is replaced by Earth Platform's absolute temperature plus the shared diurnal and
 *       seasonal terms.</li>
 * </ul>
 * Weather, drift, caves, rain, extreme weather, seasonal and rare events are still computed
 * by the original code below those two calls.
 */
@Pseudo
@Mixin(targets = "com.enzonic.aeronauticswinds.WindsSim$Simulation", remap = false)
public abstract class WindsSimSimulationMixin {
    /**
     * Neutralises Create: Atmospherics' own altitude cooling in {@code earthplatform:cubic}.
     * {@code SeasonalClimate.altitudeTemperatureOffset(64.0)} is exactly {@code 0.0}.
     */
    @WrapOperation(
            method = "temperatureC(Lnet/minecraft/world/level/Level;DDDZZ)D",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/enzonic/aeronauticswinds/ocean/waves/SeaLevel;altitude(Lnet/minecraft/world/level/Level;D)D"
            ),
            require = 0,
            allow = 1
    )
    private double climatesync$altitude(Level level, double y, Operation<Double> original) {
        boolean useEarth = ClimateSyncHooks.shouldUseEarthClimate(level);
        ClimateSyncHooks.noteAltitude(level, useEarth);
        if (useEarth) {
            return 64.0;
        }
        return original.call(level, y);
    }

    /**
     * Replaces the vanilla-biome temperature lookup for {@code earthplatform:cubic}.
     */
    @WrapOperation(
            method = "temperatureC(Lnet/minecraft/world/level/Level;DDDZZ)D",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/enzonic/aeronauticswinds/season/BiomeClimate;airC(DD)D"
            ),
            require = 0,
            allow = 2
    )
    private double climatesync$airC(
            BiomeClimate climate,
            double season,
            double day,
            Operation<Double> original,
            @Local(argsOnly = true, ordinal = 0) Level level,
            @Local(argsOnly = true, ordinal = 0) double x,
            @Local(argsOnly = true, ordinal = 1) double y,
            @Local(argsOnly = true, ordinal = 2) double z,
            @Local(argsOnly = true, ordinal = 0) boolean withSeason
    ) {
        boolean useEarth = ClimateSyncHooks.shouldUseEarthClimate(level);
        double replacement = useEarth ? ClimateSyncHooks.airC(level, x, y, z, withSeason) : Double.NaN;
        boolean replaced = useEarth && !Double.isNaN(replacement);
        ClimateSyncHooks.noteAirC(level, withSeason, replaced);
        if (replaced) {
            return replacement;
        }
        return original.call(climate, season, day);
    }
}
