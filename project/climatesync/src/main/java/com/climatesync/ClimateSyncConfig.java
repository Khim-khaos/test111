package com.climatesync;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Common configuration of ClimateSync.
 * <p>
 * The only setting is the optional diagnostics output; it is disabled by default and
 * never affects the temperature calculation itself.
 */
public final class ClimateSyncConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue DIAGNOSTICS;
    public static final ModConfigSpec.IntValue DIAGNOSTIC_INTERVAL_TICKS;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        builder.push("diagnostics");
        DIAGNOSTICS = builder
                .comment("Log the temperature components used for earthplatform:cubic.",
                        "Disabled by default. The log is written at most once per interval per player.")
                .define("enabled", false);
        DIAGNOSTIC_INTERVAL_TICKS = builder
                .comment("Minimum number of game ticks between two diagnostic lines for the same player.")
                .defineInRange("intervalTicks", 200, 20, 24000);
        builder.pop();
        SPEC = builder.build();
    }

    private ClimateSyncConfig() {
    }
}
