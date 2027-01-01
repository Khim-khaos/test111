package com.climatesync.compat.coldsweat;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.ColdSweatSeasonBridge;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.DiurnalReference;
import com.climatesync.compat.DiurnalSyncContext;
import com.climatesync.compat.EarthPlatformBridge;
import com.mojang.datafixers.util.Pair;
import com.momosoftworks.coldsweat.api.temperature.modifier.BiomeTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.common.capability.handler.EntityTempManager;
import com.momosoftworks.coldsweat.config.ConfigSettings;
import com.momosoftworks.coldsweat.data.codec.configuration.BiomeTempData;
import com.momosoftworks.coldsweat.data.codec.configuration.DimensionTempData;
import com.momosoftworks.coldsweat.data.tag.ModEntityTags;
import com.momosoftworks.coldsweat.util.math.CSMath;
import com.momosoftworks.coldsweat.util.world.WorldHelper;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.neoforged.neoforge.common.Tags;

/**
 * Cold Sweat WORLD temperature modifier that supplies the external air temperature from
 * ClimateSync's single model in {@code earthplatform:cubic}.
 * <p>
 * It is registered through the official {@code DefaultTempModifiersEvent} and replaces only the
 * external (biome + altitude) source: the Earth Platform climate base with its own altitude
 * lapse, the shared diurnal swing (central precipitation flag via {@link DiurnalSyncContext}),
 * the Serene Seasons offset (single calendar) and the Cold Sweat datapack overrides for
 * structures, dimensions and biome temperatures. Weather delta, greenhouse bonus and thermal
 * fluid stay in Create: Atmospherics' {@code ClimateTempModifier}; wind chill is neutralised
 * there for cubic. Cold Sweat body temperature, clothing/insulation, Curios, wetness, heating
 * and cooling blocks, local microclimate, thermometer, UI and datapack data are untouched.
 * <p>
 * The modifier returns an additive function in Cold Sweat units (1 MC = 25 C), exactly like
 * {@code BiomeTempModifier}. Outside {@code earthplatform:cubic}, on the client, for non-WORLD
 * traits or when disabled in the config it returns the identity function.
 */
public class ClimateSyncTempModifier extends TempModifier {
    private static final double CELSIUS_PER_MC = 25.0;

    /**
     * @return {@code true} when this modifier must take over the external WORLD temperature for
     *         the given entity: server side, {@code earthplatform:cubic} backed by an Earth
     *         Platform generator, integration and config enabled, and Cold Sweat's advanced
     *         entity temperature active (otherwise Cold Sweat uses its own
     *         {@code EntityClimateTempModifier} path)
     */
    public static boolean isActive(LivingEntity entity, Temperature.Trait trait) {
        if (entity == null || trait != Temperature.Trait.WORLD) {
            return false;
        }
        if (!ClimateSyncConfig.integrationEnabled()
                || !ClimateSyncConfig.coldSweatEnabled()
                || !ClimateSyncConfig.useClimateSyncWorldTemperature()) {
            return false;
        }
        if (!CompatState.hasColdSweat() || !CompatState.hasEarthPlatform()) {
            return false;
        }
        Level level = entity.level();
        if (!(level instanceof ServerLevel) || level.isClientSide) {
            return false;
        }
        if (!com.climatesync.compat.ClimateSyncHooks.shouldUseEarthClimate(level)) {
            return false;
        }
        if (!Boolean.TRUE.equals(ConfigSettings.ADVANCED_ENTITY_TEMPERATURE.get())
                && EntityTempManager.hasClimateData(entity)) {
            // Cold Sweat uses EntityClimateTempModifier alone in this mode.
            return false;
        }
        return true;
    }

    @Override
    public Function<Double, Double> calculate(LivingEntity entity, Temperature.Trait trait) {
        if (!isActive(entity, trait)) {
            return temp -> temp;
        }
        Level level = entity.level();
        try {
            BlockPos entPos = WorldHelper.sublevelToWorld(level, entity.blockPosition());
            double timeMultiplier = WorldHelper.getTimeMultiplier(level);

            Pair<Double, Double> structureTemp = BiomeTempModifier.getStructureTemp(level, entPos);
            if (structureTemp.getFirst() != null) {
                // Same override semantics as BiomeTempModifier: an absolute structure temperature.
                double absolute = structureTemp.getFirst();
                return temp -> absolute;
            }

            DimensionTempData dimTempOverride = ConfigSettings.DIMENSION_TEMPS.get(level.registryAccess())
                    .get(level.dimensionTypeRegistration());
            if (dimTempOverride != null) {
                double blend = CSMath.blend(dimTempOverride.getMinTemp(), dimTempOverride.getMaxTemp(),
                        timeMultiplier, -1.0, 1.0);
                return temp -> temp + blend;
            }

            DimensionTempData dimTempOffset = ConfigSettings.DIMENSION_OFFSETS.get(level.registryAccess())
                    .get(level.dimensionTypeRegistration());
            double dimOffset = dimTempOffset != null
                    ? CSMath.blend(dimTempOffset.getMinTemp(), dimTempOffset.getMaxTemp(),
                            timeMultiplier, -1.0, 1.0)
                    : 0.0;

            int samples = entity instanceof Player ? 49
                    : (entity.getType().is(ModEntityTags.TEMPERATURE_SENSITIVE) ? 16 : 9);
            Boolean centralWet = DiurnalReference.centralPrecipitation(level, entity.blockPosition());
            Boolean previous = centralWet != null ? DiurnalSyncContext.push(centralWet) : null;
            double worldTemp;
            try {
                double sum = 0.0;
                int biomeCount = 0;
                for (BlockPos blockPos : WorldHelper.getPositionGrid(entPos, samples, 10)) {
                    Holder<Biome> holder = level.getBiomeManager().getBiome(blockPos);
                    if (holder.is(Tags.Biomes.IS_UNDERGROUND) || holder.unwrapKey().isEmpty()) {
                        continue;
                    }
                    BiomeTempData biomeTempData = ConfigSettings.BIOME_TEMPS.get(level.registryAccess()).get(holder);
                    if (biomeTempData != null && biomeTempData.isDisabled()) {
                        continue;
                    }
                    double celsius = EarthPlatformBridge.celsius(level, blockPos.getX(), blockPos.getY(), blockPos.getZ());
                    if (!Double.isFinite(celsius)) {
                        continue;
                    }
                    double diurnal = EarthPlatformBridge.diurnalDeltaC(
                            celsius, level.getDayTime(), holder.value().hasPrecipitation());
                    sum += (celsius + diurnal) / CELSIUS_PER_MC;
                    biomeCount++;
                }
                if (biomeCount == 0) {
                    worldTemp = (ConfigSettings.MIN_TEMP.get() + ConfigSettings.MAX_TEMP.get()) / 2.0;
                } else {
                    worldTemp = sum / biomeCount;
                }
            } finally {
                if (centralWet != null) {
                    DiurnalSyncContext.restore(previous);
                }
            }
            worldTemp += structureTemp.getSecond();

            double seasonMc = 0.0;
            if (ClimateSyncConfig.sereneSeasonsEnabled() && CompatState.hasSereneSeasons()) {
                seasonMc = ColdSweatSeasonBridge.seasonOffsetC(level) / CELSIUS_PER_MC;
            }
            double external = worldTemp + seasonMc + dimOffset;
            if (!Double.isFinite(external)) {
                return temp -> temp;
            }
            return temp -> temp + external;
        } catch (Throwable ignored) {
            return temp -> temp;
        }
    }
}
