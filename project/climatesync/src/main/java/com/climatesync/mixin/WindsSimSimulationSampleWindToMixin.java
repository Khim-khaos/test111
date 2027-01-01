package com.climatesync.mixin;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.atmosphere.WindState;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.WindBypassContext;
import com.climatesync.compat.WindChillContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Redirects the separate out-parameter wind path
 * {@code WindsSim$Simulation#sampleWindTo(Level, double, double, double, Vector3d)} to the
 * ClimateSync {@link WindState} in {@code earthplatform:cubic}.
 * <p>
 * {@code sampleWindTo} does not go through {@code sample}, so it needs its own hook: after the
 * original fills the destination vector, the horizontal components are replaced by the single
 * ClimateSync wind while the original vertical (thermal) component is preserved.
 * <p>
 * Bypassed for {@link WindBypassContext}, {@link WindChillContext}, the client and every
 * non-cubic dimension.
 */
@Pseudo
@Mixin(targets = "com.enzonic.aeronauticswinds.WindsSim$Simulation", remap = false)
public abstract class WindsSimSimulationSampleWindToMixin {
    @Inject(
            method = "sampleWindTo(Lnet/minecraft/world/level/Level;DDDLorg/joml/Vector3d;)V",
            at = @At("TAIL"),
            remap = false,
            require = 1
    )
    private void climatesync$sampleWindTo(
            Level level, double x, double y, double z, Vector3d dest, CallbackInfo ci) {
        if (dest == null || level == null) {
            return;
        }
        if (level.isClientSide || WindBypassContext.isActive() || WindChillContext.isActive()) {
            ClimateSyncHooks.noteWindTo(level, false);
            return;
        }
        boolean active = ClimateSyncConfig.integrationEnabled()
                && ClimateSyncConfig.atmosphericsEnabled()
                && ClimateSyncHooks.shouldUseEarthClimate(level);
        if (!active || !(level instanceof ServerLevel serverLevel)) {
            ClimateSyncHooks.noteWindTo(level, false);
            return;
        }
        AtmosphereSnapshot snapshot = AtmosphereEngine.getSnapshot(serverLevel, BlockPos.containing(x, y, z));
        if (snapshot == null) {
            ClimateSyncHooks.noteWindTo(level, false);
            return;
        }
        WindState wind = snapshot.wind();
        dest.x = wind.x();
        dest.z = wind.z();
        ClimateSyncHooks.noteWindTo(level, true);
    }
}
