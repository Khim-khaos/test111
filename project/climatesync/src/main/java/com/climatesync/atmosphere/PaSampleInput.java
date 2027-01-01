package com.climatesync.atmosphere;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

/**
 * Mod-independent input sample for the Project Atmosphere forecast bridge: the biome id and
 * position Project Atmosphere uses for one region sample, plus the ClimateSync temperature
 * week ({@code float[7][2]} of daily min/max in Celsius) built from Earth Platform climate.
 */
public record PaSampleInput(ResourceLocation biomeId, BlockPos pos, float[][] temperatureWeek, int weight) {
}
