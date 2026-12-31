package com.climatesync.mixin;

import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.WindChillContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.momosoftworks.coldsweat.api.util.Temperature;
import java.util.function.Function;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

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
}