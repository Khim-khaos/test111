package com.climatesync.compat;

import com.momosoftworks.coldsweat.util.world.WorldHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Diagnostics-only access to Cold Sweat's final WORLD temperature.
 * <p>
 * Only loaded after {@link CompatState#hasColdSweat()} returned {@code true}.
 */
public final class ColdSweatBridge {
    /** Cold Sweat expresses absolute temperature in Minecraft units where 1 MC = 25 C. */
    private static final double CELSIUS_PER_MC = 25.0;

    private ColdSweatBridge() {
    }

    /**
     * @return Cold Sweat's ambient (WORLD trait) temperature in Celsius at {@code pos},
     *         converted from Cold Sweat's internal Minecraft units
     */
    public static double worldTemperatureC(Level level, BlockPos pos) {
        return WorldHelper.getTemperatureAt(level, pos) * CELSIUS_PER_MC;
    }
}
