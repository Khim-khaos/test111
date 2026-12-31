package com.climatesync.mixin;

import com.climatesync.compat.DiurnalSyncContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Replaces the per-sample precipitation flag of Earth Platform's diurnal function with the
 * central flag while a {@link DiurnalSyncContext} is active.
 * <p>
 * Target: {@code EarthTemperature.coldSweatDiurnal(double celsius, long dayTime, boolean wet)}.
 * The method is unchanged when no context is active, so every call outside Cold Sweat's
 * {@code BiomeTempModifier} calculation (other traits, other dimensions, the client, other
 * integrations) keeps its original biome-based flag. The amplitude formula itself, the
 * {@code celsius} argument and the {@code dayTime} argument are not modified.
 */
@Pseudo
@Mixin(targets = "io.earthplatform.minecraft.cubic.compat.EarthTemperature", remap = false)
public abstract class EarthTemperatureMixin {
    @ModifyVariable(
            method = "coldSweatDiurnal(DJZ)D",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0,
            remap = false,
            require = 1
    )
    private static boolean climatesync$useCentralPrecipitation(boolean wet) {
        return DiurnalSyncContext.effectiveWet(wet);
    }
}
