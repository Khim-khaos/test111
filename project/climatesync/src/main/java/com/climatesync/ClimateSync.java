package com.climatesync;

import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.coldsweat.ColdSweatModifierRegistration;
import com.climatesync.diagnostics.ClimateDiagnostics;
import com.mojang.logging.LogUtils;
import java.util.concurrent.atomic.AtomicBoolean;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(ClimateSync.MODID)
public class ClimateSync {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "climatesync";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicBoolean INIT_LOGGED = new AtomicBoolean();
    private static volatile boolean diagnosticsRegistered;

    // The constructor for the mod class is the first code that is run when your mod is loaded.
    // FML will recognize some parameter types like IEventBus or ModContainer and pass them in automatically.
    public ClimateSync(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, ClimateSyncConfig.SPEC);

        // Diagnostics reference Earth Platform and Create: Atmospherics classes, so they are
        // only registered when both mods are present. The mixin itself is skipped by Mixin
        // when Create: Atmospherics is missing.
        diagnosticsRegistered = CompatState.hasEarthPlatform() && CompatState.hasAtmospherics();
        if (diagnosticsRegistered) {
            NeoForge.EVENT_BUS.register(ClimateDiagnostics.class);
        }

        // Cold Sweat is optional: the modifier registration class references Cold Sweat API
        // classes, so it is only loaded when Cold Sweat is actually present.
        if (CompatState.hasColdSweat()) {
            ColdSweatModifierRegistration.register();
        }

        // Config values are only readable after FML has loaded the config file, so the one-time
        // startup message is written from the config loading event instead of the constructor.
        modEventBus.addListener(ClimateSync::onModConfigEvent);
    }

    private static void onModConfigEvent(ModConfigEvent event) {
        if (event.getConfig().getSpec() != ClimateSyncConfig.SPEC) {
            return;
        }
        if (event instanceof ModConfigEvent.Reloading) {
            // Configuration changed: drop all derived caches (snapshots, regional wind,
            // private PA forecasts). This is a rare event, so a full clear is appropriate here.
            try {
                AtmosphereEngine.clearAll();
            } catch (Throwable ignored) {
                // engine not initialized yet
            }
            LOGGER.info("[ClimateSync] config reloaded: atmospheric caches cleared");
            return;
        }
        if (!INIT_LOGGED.compareAndSet(false, true)) {
            return;
        }
        boolean enabled;
        int interval;
        try {
            enabled = ClimateSyncConfig.DIAGNOSTICS.get();
            interval = ClimateSyncConfig.DIAGNOSTIC_INTERVAL_TICKS.get();
        } catch (Throwable ignored) {
            LOGGER.info(
                    "[ClimateSync] init: diagnosticsRegistered={} diagnosticsEnabled=n/a intervalTicks=n/a configPath={} (config not readable yet)",
                    diagnosticsRegistered, event.getConfig().getFullPath());
            return;
        }
        LOGGER.info(
                "[ClimateSync] init: diagnosticsRegistered={} diagnosticsEnabled={} intervalTicks={} configPath={}",
                diagnosticsRegistered, enabled, interval, event.getConfig().getFullPath());
    }
}
