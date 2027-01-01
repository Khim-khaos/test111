package com.climatesync.mixin;

import com.climatesync.compat.coldsweat.ClimateSyncTempModifier;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.momosoftworks.coldsweat.api.util.Temperature;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Supplies the unified ClimateSync WORLD temperature when Cold Sweat runs with
 * {@code ADVANCED_ENTITY_TEMPERATURE = false}.
 * <p>
 * In that mode Cold Sweat registers only {@code EntityClimateTempModifier}, whose WORLD branch
 * adds {@code WorldHelper.getRoughTemperatureAt(level, pos, 1)}. The mixin wraps exactly that
 * call in a server-side cubic level and returns the same
 * {@link ClimateSyncTempModifier#computeExternal(ServerLevel, BlockPos)} value that
 * {@link ClimateSyncTempModifier} uses in advanced mode, converted to Cold Sweat units
 * (1 MC = 25 C). All other traits, dimensions and the client keep the original call.
 */
@Pseudo
@Mixin(targets = "com.momosoftworks.coldsweat.api.temperature.modifier.EntityClimateTempModifier", remap = false)
public abstract class EntityClimateTempModifierMixin {
    @WrapOperation(
            method = "calculate(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/momosoftworks/coldsweat/util/world/WorldHelper;getRoughTemperatureAt(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;I)D"
            ),
            remap = false,
            require = 1
    )
    private double climatesync$unifiedWorldTemperature(
            Level level, BlockPos pos, int flags, Operation<Double> original,
            @Local(argsOnly = true) LivingEntity entity,
            @Local(argsOnly = true) Temperature.Trait trait) {
        if (trait == Temperature.Trait.WORLD
                && level instanceof ServerLevel serverLevel
                && ClimateSyncTempModifier.isUnifiedWorldTemperatureEnabled(serverLevel)) {
            ClimateSyncTempModifier.ExternalTemperature external =
                    ClimateSyncTempModifier.computeExternal(serverLevel, entity.blockPosition());
            if (external != null && Double.isFinite(external.valueMc())) {
                return external.valueMc();
            }
        }
        return original.call(level, pos, flags);
    }
}
