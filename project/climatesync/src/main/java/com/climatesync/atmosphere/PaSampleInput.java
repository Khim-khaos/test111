package com.climatesync.atmosphere;

import net.minecraft.core.BlockPos;

/**
 * Mod-independent input sample for the Project Atmosphere forecast bridge.
 * <p>
 * The biome id is gone: Project Atmosphere's biome-bound generators are not used for cubic.
 * Each sample carries its reference-height position, the ClimateSync temperature week
 * ({@code float[7][2]} daily min/max in Celsius, built from the unified model) and the
 * geographic/climatological {@link GeoClimateSample} from which the weekly humidity and wind
 * curves are derived.
 */
public record PaSampleInput(BlockPos pos, float[][] temperatureWeek, GeoClimateSample geoClimate, int weight) {
}
