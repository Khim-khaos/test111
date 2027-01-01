package com.climatesync.mixin;

import com.climatesync.compat.TwistermillBridge;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.proventure.twistermill.weather.WindSample;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Narrow bridge to Create: Twistermill's Project Atmosphere wind provider.
 * <p>
 * Target: {@code com.proventure.twistermill.weather.AtmosphereWindProvider#sample(Level, BlockPos, Vec3)}.
 * Twistermill 0.2.0-beta.5 has no public API to register an alternative wind provider, and its
 * only Project Atmosphere backend explicitly rejects any dimension except the Overworld.
 * In a server-side cubic level the wrapper returns the unified ClimateSync {@link
 * com.climatesync.atmosphere.WindState} converted to Twistermill's {@code WindSample} format
 * (same conversion as the provider's own {@code fromRawWind}). Every other dimension, the
 * client side and the case when ClimateSync is inactive call the original method, so the
 * Project Atmosphere backend keeps working unchanged in the Overworld.
 */
@Pseudo
@Mixin(targets = "com.proventure.twistermill.weather.AtmosphereWindProvider", remap = false)
public abstract class TwistermillAtmosphereWindProviderMixin {
    @WrapMethod(
            method = "sample(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/Vec3;)Lcom/proventure/twistermill/weather/WindSample;",
            remap = false,
            require = 1
    )
    private WindSample climatesync$sampleCubic(Level level, BlockPos worldPos, Vec3 worldCenter,
                                               Operation<WindSample> original) {
        if (level instanceof ServerLevel serverLevel) {
            WindSample replaced = TwistermillBridge.sample(serverLevel, worldPos, worldCenter);
            if (replaced != null) {
                return replaced;
            }
        }
        return original.call(level, worldPos, worldCenter);
    }
}
