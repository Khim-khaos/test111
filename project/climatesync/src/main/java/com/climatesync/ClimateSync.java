package com.climatesync;

import com.climatesync.compat.CompatState;
import com.climatesync.diagnostics.ClimateDiagnostics;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(ClimateSync.MODID)
public class ClimateSync {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "climatesync";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();

    // The constructor for the mod class is the first code that is run when your mod is loaded.
    // FML will recognize some parameter types like IEventBus or ModContainer and pass them in automatically.
    public ClimateSync(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, ClimateSyncConfig.SPEC);

        // Diagnostics reference Earth Platform and Create: Atmospherics classes, so they are
        // only registered when both mods are present. The mixin itself is skipped by Mixin
        // when Create: Atmospherics is missing.
        if (CompatState.hasEarthPlatform() && CompatState.hasAtmospherics()) {
            NeoForge.EVENT_BUS.register(ClimateDiagnostics.class);
        }
    }
}
