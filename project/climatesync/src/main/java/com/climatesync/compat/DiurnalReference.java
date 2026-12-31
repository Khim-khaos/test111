package com.climatesync.compat;

import com.enzonic.aeronauticswinds.weather.BiomeWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;

/**
 * Canonical precipitation reference for the unified diurnal term in {@code earthplatform:cubic}.
 * <p>
 * Create: Atmospherics evaluates the diurnal term at the player's central block after
 * {@code Sable.HELPER.projectOutOfSubLevel} and takes the precipitation flag from
 * {@code BiomeWeather.biomeAt(level, pos)}. Cold Sweat must use the same position and the same
 * source, while still averaging Earth Platform's base temperature over all 49 grid samples.
 * <p>
 * Only loaded after {@link CompatState#hasAtmospherics()} returned {@code true}: this class
 * references Create: Atmospherics classes directly.
 */
public final class DiurnalReference {
    private DiurnalReference() {
    }

    /**
     * The central block position used by Create: Atmospherics: the player's block centre
     * projected out of any Sable sublevel.
     */
    public static BlockPos referencePosition(Level level, BlockPos centerBlock) {
        if (level == null || centerBlock == null) {
            return centerBlock;
        }
        Vec3 projected = SableProjection.projectOutOfSubLevel(level, Vec3.atCenterOf(centerBlock));
        return BlockPos.containing(projected);
    }

    /**
     * The biome Create: Atmospherics would use for its diurnal term at the central position,
     * or {@code null} when it cannot be resolved.
     */
    public static Holder<Biome> referenceBiome(Level level, BlockPos centerBlock) {
        BlockPos reference = referencePosition(level, centerBlock);
        if (level == null || reference == null) {
            return null;
        }
        try {
            return BiomeWeather.biomeAt(level, reference);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * @return the central precipitation flag, or {@code null} when it cannot be resolved
     *         (the caller must then leave the diurnal term untouched)
     */
    public static Boolean centralPrecipitation(Level level, BlockPos centerBlock) {
        Holder<Biome> biome = referenceBiome(level, centerBlock);
        if (biome == null) {
            return null;
        }
        try {
            return biome.value().hasPrecipitation();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
