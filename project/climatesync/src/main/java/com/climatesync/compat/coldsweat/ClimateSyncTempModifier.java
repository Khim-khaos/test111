package com.climatesync.compat.coldsweat;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.DiurnalReference;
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
import java.util.List;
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
 * ClimateSync's single {@link AtmosphereEngine} model in {@code earthplatform:cubic}.
 * <p>
 * <b>Single source:</b> every sample temperature comes from the cached
 * {@link AtmosphereSnapshot} (Earth Platform climate base + shared diurnal swing + single
 * seasonal offset + Create: Atmospherics weather delta). This modifier never recomputes the
 * Earth Platform model; it only applies Cold Sweat's datapack semantics on top of the snapshot
 * components and performs Cold Sweat's spatial averaging (49/16/9 samples, cube for ceiling
 * dimensions). The 49 samples map to a few cached cells, so no weather model is recomputed per
 * sample.
 * <p>
 * <b>No double weather delta:</b> the snapshot already contains the weather delta
 * ({@code AtmosphereEngine} calls AW's {@code weatherDeltaC(..., false)} once). A narrow mixin
 * on Create: Atmospherics' {@code ClimateTempModifier} zeroes only that modifier's own
 * {@code weatherDeltaC} term in cubic; its greenhouse bonus and thermal-fluid override are
 * kept, and wind chill is already neutralised by {@code WindChillContext}.
 * <p>
 * <b>Cold Sweat datapack rules preserved:</b>
 * <ul>
 *   <li>structure absolute temperature override ({@code STRUCTURE_TEMPS}) — absolute, as in
 *       {@code BiomeTempModifier}; structure offsets ({@code STRUCTURE_OFFSETS}) are added;</li>
 *   <li>dimension temperature override ({@code DIMENSION_TEMPS}) — additive blend with the
 *       Cold Sweat time multiplier, exactly like {@code BiomeTempModifier} (which returns
 *       {@code temp + blend} and no biome temperature in that case);</li>
 *   <li>dimension offsets ({@code DIMENSION_OFFSETS}) — additive blend;</li>
 *   <li>biome custom daily range ({@code BIOME_TEMPS} min/max, blended with the Cold Sweat day
 *       phase) replaces the base+diurnal part for that biome; biome offsets
 *       ({@code BIOME_OFFSETS} min/max) are added;</li>
 *   <li>disabled biome entries ({@code disable = true}) and underground biomes are skipped;
 *       when no sample remains the Cold Sweat {@code MIN_TEMP..MAX_TEMP} midpoint is used;</li>
 *   <li>ceiling dimensions use {@code WorldHelper.getPositionCube} like
 *       {@code BiomeTempModifier}.</li>
 * </ul>
 * <b>Advanced Entity Temperature:</b> when {@code ADVANCED_ENTITY_TEMPERATURE} is {@code false}
 * Cold Sweat uses {@code EntityClimateTempModifier} instead of this modifier;
 * {@code EntityClimateTempModifierMixin} wraps its {@code WorldHelper.getRoughTemperatureAt}
 * call in cubic and returns {@link #computeExternal(ServerLevel, BlockPos)} so both modes get
 * the same unified temperature.
 * <p>
 * Cold Sweat body temperature, clothing/insulation, Curios, wetness, heating/cooling blocks,
 * local microclimate, thermometer/HUD and Cold Sweat: Altitude bands are untouched.
 * 1 MC = 25 C.
 */
public class ClimateSyncTempModifier extends TempModifier {
    /** Cold Sweat unit conversion: 1 MC = 25 C. */
    public static final double CELSIUS_PER_MC = 25.0;
    /** Cold Sweat's own day phase divisor (same constant as {@code WorldHelper.getBiomeTemperature}). */
    private static final double CS_DAY_DIVISOR = 3819.7186342054883;

    /**
     * External WORLD temperature computed from the unified model, in Cold Sweat units (MC).
     *
     * @param valueMc            value in MC units (absolute, dimension-override additive, or additive)
     * @param absolute           {@code true} for an absolute structure temperature override
     * @param dimensionOverride  {@code true} when {@code DIMENSION_TEMPS} replaced the base temperature
     * @param averageBaseC       average Earth Platform base in Celsius (diagnostics)
     * @param averageDiurnalC    average diurnal swing in Celsius (diagnostics)
     * @param averageSeasonalC   average seasonal offset in Celsius (diagnostics)
     * @param averageWeatherC    average weather delta in Celsius (diagnostics)
     */
    public record ExternalTemperature(
            double valueMc,
            boolean absolute,
            boolean dimensionOverride,
            double averageBaseC,
            double averageDiurnalC,
            double averageSeasonalC,
            double averageWeatherC,
            int samples,
            int validSamples,
            long engineCacheHits,
            long engineComputedSnapshots) {
    }

    /**
     * @return {@code true} when the ClimateSync unified WORLD temperature is enabled for this
     *         server level (config, Cold Sweat + Earth Platform present, cubic dimension backed
     *         by an Earth Platform generator)
     */
    public static boolean isUnifiedWorldTemperatureEnabled(ServerLevel level) {
        if (level == null) {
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
        return ClimateSyncHooks.shouldUseEarthClimate(level);
    }

    /**
     * @return {@code true} when this modifier must take over the external WORLD temperature for
     *         the given entity. With {@code ADVANCED_ENTITY_TEMPERATURE = false} Cold Sweat
     *         uses {@code EntityClimateTempModifier} alone; that path is handled by
     *         {@code EntityClimateTempModifierMixin} instead of registering a second modifier.
     */
    public static boolean isActive(LivingEntity entity, Temperature.Trait trait) {
        if (entity == null || trait != Temperature.Trait.WORLD) {
            return false;
        }
        Level level = entity.level();
        if (!(level instanceof ServerLevel serverLevel) || level.isClientSide) {
            return false;
        }
        if (!isUnifiedWorldTemperatureEnabled(serverLevel)) {
            return false;
        }
        if (!Boolean.TRUE.equals(ConfigSettings.ADVANCED_ENTITY_TEMPERATURE.get())
                && EntityTempManager.hasClimateData(entity)) {
            return false;
        }
        return true;
    }

    @Override
    public Function<Double, Double> calculate(LivingEntity entity, Temperature.Trait trait) {
        if (!isActive(entity, trait)) {
            return temp -> temp;
        }
        try {
            ServerLevel level = (ServerLevel) entity.level();
            ExternalTemperature external = computeExternal(level, entity);
            if (external == null || !Double.isFinite(external.valueMc())) {
                return temp -> temp;
            }
            if (external.absolute()) {
                // Same override semantics as BiomeTempModifier: an absolute structure temperature.
                double absolute = external.valueMc();
                return temp -> absolute;
            }
            double value = external.valueMc();
            return temp -> temp + value;
        } catch (Throwable ignored) {
            return temp -> temp;
        }
    }

    /**
     * Computes the unified Cold Sweat WORLD external temperature for an entity position.
     * <p>
     * Public so {@code EntityClimateTempModifierMixin} can supply the same value when Cold
     * Sweat runs with {@code ADVANCED_ENTITY_TEMPERATURE = false}.
     *
     * @return the result, or {@code null} when the unified engine is inactive
     */
    public static ExternalTemperature computeExternal(ServerLevel level, BlockPos entityBlockPos) {
        if (!isUnifiedWorldTemperatureEnabled(level) || entityBlockPos == null) {
            return null;
        }
        BlockPos entPos = WorldHelper.sublevelToWorld(level, entityBlockPos);
        double timeMultiplier = WorldHelper.getTimeMultiplier(level);

        Pair<Double, Double> structureTemp = BiomeTempModifier.getStructureTemp(level, entPos);
        if (structureTemp.getFirst() != null) {
            return new ExternalTemperature(structureTemp.getFirst(), true, false,
                    0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0);
        }

        DimensionTempData dimTempOverride = ConfigSettings.DIMENSION_TEMPS.get(level.registryAccess())
                .get(level.dimensionTypeRegistration());
        if (dimTempOverride != null) {
            // Same semantics as Cold Sweat's BiomeTempModifier: additive daily blend only.
            double blend = CSMath.blend(dimTempOverride.getMinTemp(), dimTempOverride.getMaxTemp(),
                    timeMultiplier, -1.0, 1.0);
            return new ExternalTemperature(blend, false, true,
                    0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0);
        }

        DimensionTempData dimTempOffset = ConfigSettings.DIMENSION_OFFSETS.get(level.registryAccess())
                .get(level.dimensionTypeRegistration());
        double dimOffset = dimTempOffset != null
                ? CSMath.blend(dimTempOffset.getMinTemp(), dimTempOffset.getMaxTemp(),
                        timeMultiplier, -1.0, 1.0)
                : 0.0;

        int requestedSamples = 9;
        // entity type based sample count is applied by the caller only when it has an entity;
        // computeExternal(entityBlockPos) keeps the smallest grid for non-entity callers.
        return computeGrid(level, entityBlockPos, entPos, requestedSamples, structureTemp.getSecond(), dimOffset);
    }

    /**
     * Entity-aware variant used by {@link #calculate}: keeps Cold Sweat's 49 (player) / 16
     * (temperature-sensitive) / 9 (other) sample counts.
     */
    public static ExternalTemperature computeExternal(ServerLevel level, LivingEntity entity) {
        if (entity == null || !isUnifiedWorldTemperatureEnabled(level)) {
            return null;
        }
        BlockPos entityBlockPos = entity.blockPosition();
        BlockPos entPos = WorldHelper.sublevelToWorld(level, entityBlockPos);
        double timeMultiplier = WorldHelper.getTimeMultiplier(level);

        Pair<Double, Double> structureTemp = BiomeTempModifier.getStructureTemp(level, entPos);
        if (structureTemp.getFirst() != null) {
            return new ExternalTemperature(structureTemp.getFirst(), true, false,
                    0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0);
        }
        DimensionTempData dimTempOverride = ConfigSettings.DIMENSION_TEMPS.get(level.registryAccess())
                .get(level.dimensionTypeRegistration());
        if (dimTempOverride != null) {
            double blend = CSMath.blend(dimTempOverride.getMinTemp(), dimTempOverride.getMaxTemp(),
                    timeMultiplier, -1.0, 1.0);
            return new ExternalTemperature(blend, false, true,
                    0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0);
        }
        DimensionTempData dimTempOffset = ConfigSettings.DIMENSION_OFFSETS.get(level.registryAccess())
                .get(level.dimensionTypeRegistration());
        double dimOffset = dimTempOffset != null
                ? CSMath.blend(dimTempOffset.getMinTemp(), dimTempOffset.getMaxTemp(),
                        timeMultiplier, -1.0, 1.0)
                : 0.0;
        int samples = entity instanceof Player ? 49
                : (entity.getType().is(ModEntityTags.TEMPERATURE_SENSITIVE) ? 16 : 9);
        return computeGrid(level, entityBlockPos, entPos, samples, structureTemp.getSecond(), dimOffset);
    }

    private static ExternalTemperature computeGrid(
            ServerLevel level, BlockPos entityBlockPos, BlockPos entPos,
            int samples, double structureOffsetMc, double dimOffsetMc) {
        long hitsBefore = AtmosphereEngine.snapshotCacheHits();
        long computedBefore = AtmosphereEngine.snapshotsComputed();
        boolean ceiling = level.dimensionType().hasCeiling();
        List<BlockPos> grid = ceiling
                ? WorldHelper.getPositionCube(entPos, (int) Math.sqrt(Math.max(1, samples)), 10)
                : WorldHelper.getPositionGrid(entPos, samples, 10);
        double dayPhase = Math.sin((double) level.dayTime() / CS_DAY_DIVISOR);
        Boolean centralWet = DiurnalReference.centralPrecipitation(level, entityBlockPos);

        double sumMc = 0.0;
        double sumBaseC = 0.0;
        double sumDiurnalC = 0.0;
        double sumSeasonalC = 0.0;
        double sumWeatherC = 0.0;
        int valid = 0;
        for (BlockPos blockPos : grid) {
            Holder<Biome> holder = level.getBiomeManager().getBiome(blockPos);
            if (holder.is(Tags.Biomes.IS_UNDERGROUND) || holder.unwrapKey().isEmpty()) {
                continue;
            }
            BiomeTempData biomeTempData = ConfigSettings.BIOME_TEMPS.get(level.registryAccess()).get(holder);
            if (biomeTempData != null && biomeTempData.isDisabled()) {
                continue;
            }
            AtmosphereSnapshot snapshot = AtmosphereEngine.getSnapshot(level, blockPos);
            if (snapshot == null || !Double.isFinite(snapshot.airTemperatureC())) {
                continue;
            }
            BiomeTempData offsetData = ConfigSettings.BIOME_OFFSETS.get(level.registryAccess()).get(holder);
            double offsetMc = 0.0;
            if (offsetData != null && !offsetData.isDisabled()) {
                offsetMc = CSMath.blend(offsetData.getMinTemp(), offsetData.getMaxTemp(), dayPhase, -1.0, 1.0);
            }
            double baseC;
            double diurnalC;
            double seasonC = snapshot.seasonalDeltaC();
            double weatherC = snapshot.weatherTemperatureDeltaC();
            double sampleMc;
            if (biomeTempData != null) {
                // Datapack custom daily range: replaces base + diurnal for this biome, while
                // season and weather still come from the unified snapshot.
                double rangeMc = CSMath.blend(biomeTempData.getMinTemp(), biomeTempData.getMaxTemp(),
                        dayPhase, -1.0, 1.0);
                baseC = rangeMc * CELSIUS_PER_MC;
                diurnalC = 0.0;
                sampleMc = rangeMc + offsetMc + (seasonC + weatherC) / CELSIUS_PER_MC;
            } else {
                baseC = snapshot.baselineTemperatureC();
                // Canonical central wet/dry reference for every sample (matches AW's central
                // position rule); fall back to the snapshot's own diurnal if unavailable.
                diurnalC = centralWet != null
                        ? AtmosphereEngine.diurnalDeltaC(level, baseC, centralWet)
                        : snapshot.diurnalDeltaC();
                sampleMc = (baseC + diurnalC + seasonC + weatherC) / CELSIUS_PER_MC + offsetMc;
            }
            if (!Double.isFinite(sampleMc)) {
                continue;
            }
            sumMc += sampleMc;
            sumBaseC += baseC;
            sumDiurnalC += diurnalC;
            sumSeasonalC += seasonC;
            sumWeatherC += weatherC;
            valid++;
        }
        double worldMc;
        if (valid == 0) {
            worldMc = (ConfigSettings.MIN_TEMP.get() + ConfigSettings.MAX_TEMP.get()) / 2.0;
        } else {
            worldMc = sumMc / valid;
        }
        worldMc += structureOffsetMc;
        double totalMc = worldMc + dimOffsetMc;
        double denom = valid == 0 ? 1.0 : valid;
        return new ExternalTemperature(
                totalMc,
                false,
                false,
                sumBaseC / denom,
                sumDiurnalC / denom,
                sumSeasonalC / denom,
                sumWeatherC / denom,
                samples,
                valid,
                AtmosphereEngine.snapshotCacheHits() - hitsBefore,
                AtmosphereEngine.snapshotsComputed() - computedBefore);
    }
}
