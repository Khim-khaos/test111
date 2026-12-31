package com.climatesync.mixin;

import com.climatesync.compat.WindChillContext;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses the wind vector that Create: Atmospherics' Cold Sweat climate modifier uses for its
 * wind chill, while a {@link WindChillContext} is active.
 * <p>
 * Target: {@code WindsSim$Simulation#sampleWind(Level, double, double, double)}
 * ({@code (Lnet/minecraft/world/level/Level;DDD)Lorg/joml/Vector3d;}). The context is only
 * active inside one {@code ClimateTempModifier.calculate} call
 * (see {@link ClimateTempModifierMixin}), so this returns a zero vector for that single
 * wind sample. Outside the context the method is not touched and every other consumer of the
 * wind (player body temperature, particles, sails, blocks, other dimensions, the client) keeps
 * the original value.
 * <p>
 * A head injection is used instead of {@code @WrapOperation}: the call site is the private
 * {@code ClimateTempModifier.climate} helper, and the required suppression is a whole-method
 * substitution rather than a transformation of one instruction.
 */
@Pseudo
@Mixin(targets = "com.enzonic.aeronauticswinds.WindsSim$Simulation", remap = false)
public abstract class WindsSimSimulationSampleWindMixin {
    /**
     * A fresh zero vector per call: the modifier only reads {@code wind.x} and {@code wind.z},
     * but a shared instance could be mutated by any future consumer of the sample.
     */
    @Inject(
            method = "sampleWind(Lnet/minecraft/world/level/Level;DDD)Lorg/joml/Vector3d;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false,
            require = 1
    )
    private void climatesync$suppressWindChill(
            net.minecraft.world.level.Level level, double x, double y, double z,
            CallbackInfoReturnable<Vector3d> cir) {
        if (WindChillContext.isActive()) {
            cir.setReturnValue(new Vector3d());
        }
    }
}