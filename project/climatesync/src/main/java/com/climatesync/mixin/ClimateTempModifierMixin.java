package com.climatesync.mixin;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.WindChillContext;
import com.enzonic.aeronauticswinds.WindsSim;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.momosoftworks.coldsweat.api.util.Temperature;
import java.util.function.Function;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Scopes Create: Atmospherics' wind chill to a single Cold Sweat
 * {@code aeronauticswinds:climate} calculation in {@code earthplatform:cubic}.
 * <p>
 * Target: {@code com.enzonic.aeronauticswinds.compat.coldsweat.ClimateTempModifier#calculate}.
 * Wrapping the whole calculation lets ClimateSync activate {@link WindChillContext} for exactly
 * the duration of that call, so {@link WindsSimSimulationSampleWindMixin} can return a zero wind
 * vector for the one {@code sampleWind} call this modifier makes. The modifier's own function,
 * greenhouse bonus, thermal-fluid override and cached {@code weatherDeltaC} are not changed.
 * <p>
 * Only a Cold Sweat WORLD calculation on the server in a cubic level backed by an Earth Platform
 * generator activates the context; every other trait, dimension or side is left untouched and
 * the context is always restored in a {@code finally} block.
 */
@Pseudo
@Mixin(targets = "com.enzonic.aeronauticswinds.compat.coldsweat.ClimateTempModifier", remap = false)
public abstract class ClimateTempModifierMixin {
    @WrapMethod(
            method = "calculate(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;",
            remap = false,
            require = 1
    )
    private Function<Double, Double> climatesync$withoutWindChill(
            LivingEntity entity, Temperature.Trait trait, Operation<Function<Double, Double>> original) {
        boolean pushed = false;
        Boolean previous = null;
        if (entity != null && trait == Temperature.Trait.WORLD
                && CompatState.hasAtmospherics() && CompatState.hasColdSweat()) {
            Level level = entity.level();
            if (level != null && !level.isClientSide && ClimateSyncHooks.shouldUseEarthClimate(level)) {
                previous = WindChillContext.push();
                pushed = true;
            }
        }
        try {
            return original.call(entity, trait);
        } finally {
            if (pushed) {
                WindChillContext.restore(previous);
            }
        }
    }

    /**
     * Suppresses only the weather-delta component of Create: Atmospherics' Cold Sweat climate
     * modifier in cubic. The unified {@code AtmosphereSnapshot} already contains AW's
     * {@code weatherDeltaC(..., false)} exactly once (it is part of the external temperature
     * supplied by {@code ClimateSyncTempModifier}), so this modifier must not add it again.
     * <p>
     * The rest of the modifier is preserved: the greenhouse heat bonus is still added to
     * {@code addC}, the thermal-fluid override is returned unchanged, and the wind chill term
     * is neutralised separately by {@link WindChillContext}. Outside cubic or on the client
     * the original call is kept.
     */
    @WrapOperation(
            method = "climate(Lnet/minecraft/world/entity/LivingEntity;)Ljava/util/function/Function;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/enzonic/aeronauticswinds/WindsSim$Simulation;weatherDeltaC(Lnet/minecraft/world/level/Level;DDDZ)D"
            ),
            remap = false,
            require = 1
    )
    private static double climatesync$withoutDoubleWeatherDelta(
            WindsSim.Simulation simulation, Level level, double x, double y, double z, boolean withSeason,
            Operation<Double> original) {
        if (level != null && !level.isClientSide
                && ClimateSyncConfig.integrationEnabled()
                && ClimateSyncConfig.atmosphericsEnabled()
                && ClimateSyncHooks.shouldUseEarthClimate(level)) {
            ClimateSyncHooks.noteWeatherDeltaSuppressed(level);
            return 0.0;
        }
        return original.call(simulation, level, x, y, z, withSeason);
    }
}