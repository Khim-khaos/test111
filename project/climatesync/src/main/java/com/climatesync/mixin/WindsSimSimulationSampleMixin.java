package com.climatesync.mixin;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.atmosphere.WindState;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.WindBypassContext;
import com.climatesync.compat.WindChillContext;
import com.enzonic.aeronauticswinds.wind.WindSample;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Redirects Create: Atmospherics' wind and air temperature samples to ClimateSync's single
 * atmosphere model in {@code earthplatform:cubic}.
 * <p>
 * Target: {@code WindsSim$Simulation#sample(Level, double, double, double)} →
 * {@code (Lnet/minecraft/world/level/Level;DDD)Lcom/enzonic/aeronauticswinds/wind/WindSample;}.
 * This is the common entry point of every Create: Atmospherics wind consumer
 * ({@code sampleWind}, {@code sampleWorld}, {@code sampleWindWorld},
 * {@code sampleApparentLocalWind} and the player/particle/sail paths).
 * <p>
 * The original sample is still computed, so the unique Create: Atmospherics values
 * (pressure, weather type, weather intensity, extra, vertical thermal wind) are preserved.
 * Only the horizontal wind vector is replaced by the ClimateSync {@link WindState} (which
 * itself is either the Project Atmosphere forecast wind or Create: Atmospherics' own field as
 * fallback — never a sum of two base winds), and the sample temperature is replaced by the
 * snapshot's physical air temperature (no wind chill).
 * <p>
 * Bypassed when {@link WindBypassContext} is active (ClimateSync reading the native AW wind
 * field as fallback) or {@link WindChillContext} is active (the Cold Sweat climate modifier's
 * own wind chill suppression). The client keeps the original value because the Earth Platform
 * generator is server-side only.
 */
@Pseudo
@Mixin(targets = "com.enzonic.aeronauticswinds.WindsSim$Simulation", remap = false)
public abstract class WindsSimSimulationSampleMixin {
    @WrapMethod(
            method = "sample(Lnet/minecraft/world/level/Level;DDD)Lcom/enzonic/aeronauticswinds/wind/WindSample;",
            remap = false,
            require = 1
    )
    private WindSample climatesync$sample(Level level, double x, double y, double z, Operation<WindSample> original) {
        WindSample sample = original.call(level, x, y, z);
        if (sample == null || level == null) {
            return sample;
        }
        if (level.isClientSide || WindBypassContext.isActive() || WindChillContext.isActive()) {
            ClimateSyncHooks.noteSampleWind(level, false);
            return sample;
        }
        boolean active = ClimateSyncConfig.integrationEnabled()
                && ClimateSyncConfig.atmosphericsEnabled()
                && ClimateSyncHooks.shouldUseEarthClimate(level);
        if (!active || !(level instanceof ServerLevel serverLevel)) {
            ClimateSyncHooks.noteSampleWind(level, false);
            return sample;
        }
        AtmosphereSnapshot snapshot = AtmosphereEngine.getSnapshot(serverLevel, BlockPos.containing(x, y, z));
        if (snapshot == null) {
            ClimateSyncHooks.noteSampleWind(level, false);
            return sample;
        }
        WindState wind = snapshot.wind();
        Vector3d originalWind = sample.wind();
        double vertical = originalWind == null ? 0.0 : originalWind.y;
        Vector3d redirected = new Vector3d(wind.x(), vertical, wind.z());
        ClimateSyncHooks.noteSampleWind(level, true);
        ClimateSyncHooks.noteSampleTemperature(level, true);
        return new WindSample(
                redirected,
                sample.pressure(),
                snapshot.airTemperatureC(),
                sample.weather(),
                sample.intensity(),
                sample.extra());
    }
}
