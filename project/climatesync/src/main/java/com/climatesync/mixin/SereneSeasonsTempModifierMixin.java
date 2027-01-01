package com.climatesync.mixin;

import com.climatesync.compat.coldsweat.ClimateSyncTempModifier;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.momosoftworks.coldsweat.api.util.Temperature;
import java.util.function.Function;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Prevents Cold Sweat's Serene Seasons modifier from applying the seasonal offset a second time
 * in {@code earthplatform:cubic}.
 * <p>
 * {@link ClimateSyncTempModifier} already contains the Serene Seasons offset (from the single
 * {@code ColdSweatSeasonBridge} calendar), so in that mode this modifier returns the identity
 * function. Outside cubic, for other traits, on the client or when the ClimateSync modifier is
 * disabled the original Cold Sweat behaviour is preserved.
 */
@Pseudo
@Mixin(targets = "com.momosoftworks.coldsweat.api.temperature.modifier.compat.SereneSeasonsTempModifier", remap = false)
public abstract class SereneSeasonsTempModifierMixin {
    @WrapMethod(
            method = "calculate(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;",
            remap = false,
            require = 1
    )
    private Function<Double, Double> climatesync$seasonOwnedByClimateSync(
            LivingEntity entity, Temperature.Trait trait, Operation<Function<Double, Double>> original) {
        if (ClimateSyncTempModifier.isActive(entity, trait)) {
            return temp -> temp;
        }
        return original.call(entity, trait);
    }
}
