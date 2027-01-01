package com.climatesync.mixin;

import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.DiurnalReference;
import com.climatesync.compat.DiurnalSyncContext;
import com.climatesync.compat.coldsweat.ClimateSyncTempModifier;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.momosoftworks.coldsweat.api.util.Temperature;
import java.util.function.Function;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Scopes Cold Sweat's {@code BiomeTempModifier} calculation to the central precipitation flag
 * of Create: Atmospherics in {@code earthplatform:cubic}.
 * <p>
 * {@code BiomeTempModifier.calculate(LivingEntity, Trait)} evaluates all 49 Earth Platform
 * samples (each sample's base temperature stays individual and is averaged by Cold Sweat
 * itself). Earth Platform's {@code ColdSweatBiomeTempMixin} calls
 * {@code EarthTemperature.coldSweatDiurnal(celsius, dayTime, biome.hasPrecipitation())} once
 * per sample. Wrapping the whole calculation lets ClimateSync push the central flag into
 * {@link DiurnalSyncContext} for exactly the duration of this call, so
 * {@code EarthTemperatureMixin} can replace the per-sample flag with the central one.
 * <p>
 * Only a Cold Sweat WORLD calculation in a server-side cubic level backed by an Earth
 * Platform generator activates the context; every other dimension, trait or side is left
 * untouched. The context is always restored in a {@code finally} block.
 */
@Pseudo
@Mixin(targets = "com.momosoftworks.coldsweat.api.temperature.modifier.BiomeTempModifier", remap = false)
public abstract class BiomeTempModifierMixin {
    @WrapMethod(
            method = "calculate(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;",
            remap = false,
            require = 1
    )
    private Function<Double, Double> climatesync$withCentralPrecipitation(
            LivingEntity entity, Temperature.Trait trait, Operation<Function<Double, Double>> original) {
        if (ClimateSyncTempModifier.isActive(entity, trait)) {
            // ClimateSyncTempModifier now owns the external temperature (Earth Platform base,
            // shared diurnal swing, Serene Seasons offset and Cold Sweat datapack overrides).
            // The biome modifier must not add a second external temperature.
            return temp -> temp;
        }
        boolean pushed = false;
        Boolean previous = null;
        if (entity != null && trait == Temperature.Trait.WORLD
                && CompatState.hasAtmospherics() && CompatState.hasEarthPlatform()) {
            Level level = entity.level();
            if (level != null && !level.isClientSide && ClimateSyncHooks.shouldUseEarthClimate(level)) {
                Boolean centralWet = DiurnalReference.centralPrecipitation(level, entity.blockPosition());
                if (centralWet != null) {
                    previous = DiurnalSyncContext.push(centralWet);
                    pushed = true;
                }
            }
        }
        try {
            return original.call(entity, trait);
        } finally {
            if (pushed) {
                DiurnalSyncContext.restore(previous);
            }
        }
    }
}
