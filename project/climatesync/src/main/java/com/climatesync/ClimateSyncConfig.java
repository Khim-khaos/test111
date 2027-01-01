package com.climatesync;

import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Common configuration of ClimateSync.
 * <p>
 * All settings have safe defaults. Diagnostics are disabled by default and never affect the
 * simulation result. Values are read defensively: before FML loads the config file the
 * getters fall back to the defaults instead of throwing.
 */
public final class ClimateSyncConfig {
    public static final ModConfigSpec SPEC;

    // integration
    public static final ModConfigSpec.BooleanValue INTEGRATION_ENABLED;
    public static final ModConfigSpec.BooleanValue INTEGRATION_EARTH_PLATFORM;
    public static final ModConfigSpec.BooleanValue INTEGRATION_SERENE_SEASONS;
    public static final ModConfigSpec.BooleanValue INTEGRATION_PROJECT_ATMOSPHERE;
    public static final ModConfigSpec.BooleanValue INTEGRATION_ATMOSPHERICS;
    public static final ModConfigSpec.BooleanValue INTEGRATION_COLD_SWEAT;
    public static final ModConfigSpec.BooleanValue INTEGRATION_SIMPLE_CLOUDS;

    // weather
    public static final ModConfigSpec.ConfigValue<String> WEATHER_PROVIDER;
    public static final ModConfigSpec.IntValue WEATHER_CACHE_TTL_TICKS;
    public static final ModConfigSpec.IntValue WEATHER_REGION_SIZE;

    // wind
    public static final ModConfigSpec.ConfigValue<String> WIND_PROVIDER;
    public static final ModConfigSpec.IntValue WIND_CACHE_TTL_TICKS;
    public static final ModConfigSpec.BooleanValue WIND_PROFILE_ENABLED;
    public static final ModConfigSpec.DoubleValue WIND_PROFILE_SURFACE_FRACTION;
    public static final ModConfigSpec.IntValue WIND_PROFILE_FLOOR_Y;
    public static final ModConfigSpec.IntValue WIND_PROFILE_CEILING_Y;
    public static final ModConfigSpec.DoubleValue WIND_SMOOTHING;
    public static final ModConfigSpec.BooleanValue WIND_TERRAIN_ENABLED;
    public static final ModConfigSpec.DoubleValue WIND_TERRAIN_ROUGHNESS;
    public static final ModConfigSpec.DoubleValue WIND_TERRAIN_EXPOSURE_STRENGTH;
    public static final ModConfigSpec.DoubleValue WIND_TERRAIN_SHELTER_STRENGTH;

    // temperature
    public static final ModConfigSpec.DoubleValue TEMPERATURE_EXTRA_LAPSE_RATE;
    public static final ModConfigSpec.ConfigValue<String> TEMPERATURE_SEASON_SOURCE;
    public static final ModConfigSpec.BooleanValue TEMPERATURE_DIURNAL_ENABLED;

    // cold sweat
    public static final ModConfigSpec.BooleanValue COLD_SWEAT_USE_CLIMATESYNC_WORLD_TEMPERATURE;

    // simple clouds
    public static final ModConfigSpec.BooleanValue SIMPLE_CLOUDS_RESPECT_EXTERNAL_CONTROL;

    // sync
    public static final ModConfigSpec.BooleanValue SYNC_ENABLED;
    public static final ModConfigSpec.IntValue SYNC_INTERVAL_TICKS;

    // diagnostics
    public static final ModConfigSpec.BooleanValue DIAGNOSTICS;
    public static final ModConfigSpec.IntValue DIAGNOSTIC_INTERVAL_TICKS;
    public static final ModConfigSpec.BooleanValue DIAG_PROVIDERS;
    public static final ModConfigSpec.BooleanValue DIAG_GEOCLIMATE;
    public static final ModConfigSpec.BooleanValue DIAG_SEASON;
    public static final ModConfigSpec.BooleanValue DIAG_WEATHER;
    public static final ModConfigSpec.BooleanValue DIAG_WIND;
    public static final ModConfigSpec.BooleanValue DIAG_COLDSWEAT;
    public static final ModConfigSpec.BooleanValue DIAG_ATMOSPHERICS;
    public static final ModConfigSpec.BooleanValue DIAG_SIMPLECLOUDS;
    public static final ModConfigSpec.BooleanValue DIAG_FALLBACK;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.push("integration");
        INTEGRATION_ENABLED = builder
                .comment("Master switch for the ClimateSync atmospheric adapter in earthplatform:cubic.")
                .define("enabled", true);
        INTEGRATION_EARTH_PLATFORM = builder
                .comment("Use Earth Platform geography/climate (latitude, longitude, elevation, CHELSA temperature).")
                .define("earthPlatform", true);
        INTEGRATION_SERENE_SEASONS = builder
                .comment("Use Serene Seasons as the single seasonal calendar.")
                .define("sereneSeasons", true);
        INTEGRATION_PROJECT_ATMOSPHERE = builder
                .comment("Use Project Atmosphere forecast generators for pressure, humidity and base wind.")
                .define("projectAtmosphere", true);
        INTEGRATION_ATMOSPHERICS = builder
                .comment("Redirect Create: Atmospherics temperature and wind sampling to ClimateSync in cubic.")
                .define("atmospherics", true);
        INTEGRATION_COLD_SWEAT = builder
                .comment("Supply Cold Sweat WORLD external temperature from ClimateSync in cubic.")
                .define("coldSweat", true);
        INTEGRATION_SIMPLE_CLOUDS = builder
                .comment("Read Simple Clouds weather-control ownership for diagnostics (never takes over clouds).")
                .define("simpleClouds", true);
        builder.pop();

        builder.push("weather");
        WEATHER_PROVIDER = builder
                .comment("Weather provider for cubic: 'project_atmosphere' or 'climatesync_fallback'.")
                .defineInList("provider", "project_atmosphere", List.of("project_atmosphere", "climatesync_fallback"));
        WEATHER_CACHE_TTL_TICKS = builder
                .comment("Maximum age in game ticks of a cached AtmosphereSnapshot weather cell (20 ticks = 1 s).")
                .defineInRange("cacheTtlTicks", 40, 1, 1200);
        WEATHER_REGION_SIZE = builder
                .comment("Side length in blocks of a regional weather cell used for caching and PA forecasts.")
                .defineInRange("regionSize", 256, 64, 2000);
        builder.pop();

        builder.push("wind");
        WIND_PROVIDER = builder
                .comment("Wind provider for cubic: 'project_atmosphere' or 'climatesync_local'.")
                .defineInList("provider", "project_atmosphere", List.of("project_atmosphere", "climatesync_local"));
        WIND_CACHE_TTL_TICKS = builder
                .comment("Maximum age in game ticks of a cached regional base wind.")
                .defineInRange("cacheTtlTicks", 20, 1, 1200);
        builder.push("profile");
        WIND_PROFILE_ENABLED = builder
                .comment("Apply the ClimateSync height profile to the Project Atmosphere surface wind.")
                .define("enabled", true);
        WIND_PROFILE_SURFACE_FRACTION = builder
                .comment("Fraction of the surface wind below floorY (0..1).")
                .defineInRange("surfaceFraction", 0.35, 0.0, 1.0);
        WIND_PROFILE_FLOOR_Y = builder
                .comment("World Y below which the surface fraction applies.")
                .defineInRange("floorY", 64, -512, 512);
        WIND_PROFILE_CEILING_Y = builder
                .comment("World Y at which the wind reaches 100% of the base speed.")
                .defineInRange("ceilingY", 320, -256, 1024);
        WIND_SMOOTHING = builder
                .comment("Exponential smoothing factor between consecutive regional wind refreshes (0 = frozen, 1 = no smoothing).")
                .defineInRange("smoothing", 0.35, 0.0, 1.0);
        builder.pop();
        builder.push("terrain");
        WIND_TERRAIN_ENABLED = builder
                .comment("Apply terrain exposure/shelter and roughness to the ClimateSync wind field.")
                .define("enabled", true);
        WIND_TERRAIN_ROUGHNESS = builder
                .comment("Terrain roughness multiplier (0 = smooth water/ice, 1 = very rough).")
                .defineInRange("roughness", 0.35, 0.0, 1.0);
        WIND_TERRAIN_EXPOSURE_STRENGTH = builder
                .comment("How strongly open sky increases the local wind (0..1).")
                .defineInRange("exposureStrength", 0.15, 0.0, 1.0);
        WIND_TERRAIN_SHELTER_STRENGTH = builder
                .comment("How strongly blocked sky / terrain shelter reduces the local wind (0..1).")
                .defineInRange("shelterStrength", 0.45, 0.0, 1.0);
        builder.pop();
        builder.pop();

        builder.push("temperature");
        TEMPERATURE_EXTRA_LAPSE_RATE = builder
                .comment("Optional extra temperature change in Celsius per block above Y=62.",
                        "Earth Platform already includes its own altitude lapse rate, so the safe default is 0.0.")
                .defineInRange("extraLapseRateCPerBlock", 0.0, -0.02, 0.02);
        TEMPERATURE_SEASON_SOURCE = builder
                .comment("Seasonal source: 'serene_seasons' (single calendar).")
                .defineInList("seasonSource", "serene_seasons", List.of("serene_seasons"));
        TEMPERATURE_DIURNAL_ENABLED = builder
                .comment("Include the Earth Platform diurnal swing in the unified snapshot.")
                .define("diurnal.enabled", true);
        builder.pop();

        builder.push("cold_sweat");
        COLD_SWEAT_USE_CLIMATESYNC_WORLD_TEMPERATURE = builder
                .comment("Supply Cold Sweat's WORLD external temperature from ClimateSync in earthplatform:cubic.")
                .define("useClimateSyncWorldTemperature", true);
        builder.pop();

        builder.push("simpleclouds");
        SIMPLE_CLOUDS_RESPECT_EXTERNAL_CONTROL = builder
                .comment("Only observe Simple Clouds' external weather control flag; ClimateSync never sets it.")
                .define("respectExternalWeatherControl", true);
        builder.pop();

        builder.push("sync");
        SYNC_ENABLED = builder
                .comment("Send server AtmosphereSnapshot updates to clients in earthplatform:cubic.")
                .define("enabled", true);
        SYNC_INTERVAL_TICKS = builder
                .comment("Ticks between two snapshot updates per player.")
                .defineInRange("intervalTicks", 20, 1, 1200);
        builder.pop();

        builder.push("diagnostics");
        DIAGNOSTICS = builder
                .comment("Log atmospheric diagnostics for earthplatform:cubic.",
                        "Disabled by default. The log is written at most once per interval per player.")
                .define("enabled", false);
        DIAGNOSTIC_INTERVAL_TICKS = builder
                .comment("Minimum number of game ticks between two diagnostic lines for the same player.")
                .defineInRange("intervalTicks", 200, 20, 24000);
        builder.push("categories");
        DIAG_PROVIDERS = builder.comment("Log detected mods, versions and selected providers.").define("providers", true);
        DIAG_GEOCLIMATE = builder.comment("Log latitude/longitude/elevation and EP climate base.").define("geoclimate", true);
        DIAG_SEASON = builder.comment("Log Serene Seasons phase and applied seasonal offset.").define("season", true);
        DIAG_WEATHER = builder.comment("Log the regional weather snapshot and its age.").define("weather", true);
        DIAG_WIND = builder.comment("Log base and final wind vectors, gusts and profile.").define("wind", true);
        DIAG_COLDSWEAT = builder.comment("Log Cold Sweat WORLD temperature and active modifiers.").define("coldsweat", true);
        DIAG_ATMOSPHERICS = builder.comment("Log Create: Atmospherics mixin hook counters.").define("atmospherics", true);
        DIAG_SIMPLECLOUDS = builder.comment("Log which mod currently owns external precipitation.").define("simpleclouds", true);
        DIAG_FALLBACK = builder.comment("Log reasons for fallback provider transitions.").define("fallback", true);
        builder.pop();
        builder.pop();

        SPEC = builder.build();
    }

    private ClimateSyncConfig() {
    }

    private static boolean bool(ModConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return value.get();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int integer(ModConfigSpec.IntValue value, int fallback) {
        try {
            return value.get();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static double number(ModConfigSpec.DoubleValue value, double fallback) {
        try {
            return value.get();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String text(ModConfigSpec.ConfigValue<String> value, String fallback) {
        try {
            String v = value.get();
            return v == null ? fallback : v;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static boolean integrationEnabled() {
        return bool(INTEGRATION_ENABLED, true);
    }

    public static boolean earthPlatformEnabled() {
        return integrationEnabled() && bool(INTEGRATION_EARTH_PLATFORM, true);
    }

    public static boolean sereneSeasonsEnabled() {
        return integrationEnabled() && bool(INTEGRATION_SERENE_SEASONS, true);
    }

    public static boolean projectAtmosphereEnabled() {
        return integrationEnabled() && bool(INTEGRATION_PROJECT_ATMOSPHERE, true);
    }

    public static boolean atmosphericsEnabled() {
        return integrationEnabled() && bool(INTEGRATION_ATMOSPHERICS, true);
    }

    public static boolean coldSweatEnabled() {
        return integrationEnabled() && bool(INTEGRATION_COLD_SWEAT, true);
    }

    public static boolean simpleCloudsEnabled() {
        return integrationEnabled() && bool(INTEGRATION_SIMPLE_CLOUDS, true);
    }

    public static boolean useProjectAtmosphereWeather() {
        return projectAtmosphereEnabled() && "project_atmosphere".equalsIgnoreCase(text(WEATHER_PROVIDER, "project_atmosphere"));
    }

    public static boolean useProjectAtmosphereWind() {
        return projectAtmosphereEnabled() && "project_atmosphere".equalsIgnoreCase(text(WIND_PROVIDER, "project_atmosphere"));
    }

    public static boolean diurnalEnabled() {
        return bool(TEMPERATURE_DIURNAL_ENABLED, true);
    }

    public static boolean useClimateSyncWorldTemperature() {
        return coldSweatEnabled() && bool(COLD_SWEAT_USE_CLIMATESYNC_WORLD_TEMPERATURE, true);
    }

    public static boolean syncEnabled() {
        return bool(SYNC_ENABLED, true);
    }

    public static boolean diagnosticsEnabled() {
        return bool(DIAGNOSTICS, false);
    }

    public static int diagnosticIntervalTicks() {
        return integer(DIAGNOSTIC_INTERVAL_TICKS, 200);
    }

    public static int weatherCacheTtlTicks() {
        return integer(WEATHER_CACHE_TTL_TICKS, 40);
    }

    public static int windCacheTtlTicks() {
        return integer(WIND_CACHE_TTL_TICKS, 20);
    }

    public static int weatherRegionSize() {
        return integer(WEATHER_REGION_SIZE, 256);
    }

    public static int syncIntervalTicks() {
        return integer(SYNC_INTERVAL_TICKS, 20);
    }

    public static boolean windProfileEnabled() {
        return bool(WIND_PROFILE_ENABLED, true);
    }

    public static double windSurfaceFraction() {
        return number(WIND_PROFILE_SURFACE_FRACTION, 0.35);
    }

    public static int windFloorY() {
        return integer(WIND_PROFILE_FLOOR_Y, 64);
    }

    public static int windCeilingY() {
        return integer(WIND_PROFILE_CEILING_Y, 320);
    }

    public static double windSmoothing() {
        return number(WIND_SMOOTHING, 0.35);
    }

    public static boolean windTerrainEnabled() {
        return bool(WIND_TERRAIN_ENABLED, true);
    }

    public static double windRoughness() {
        return number(WIND_TERRAIN_ROUGHNESS, 0.35);
    }

    public static double windExposureStrength() {
        return number(WIND_TERRAIN_EXPOSURE_STRENGTH, 0.15);
    }

    public static double windShelterStrength() {
        return number(WIND_TERRAIN_SHELTER_STRENGTH, 0.45);
    }

    public static double extraLapseRateCPerBlock() {
        return number(TEMPERATURE_EXTRA_LAPSE_RATE, 0.0);
    }

    public static boolean diagProviders() {
        return diagnosticsEnabled() && bool(DIAG_PROVIDERS, true);
    }

    public static boolean diagGeoclimate() {
        return diagnosticsEnabled() && bool(DIAG_GEOCLIMATE, true);
    }

    public static boolean diagSeason() {
        return diagnosticsEnabled() && bool(DIAG_SEASON, true);
    }

    public static boolean diagWeather() {
        return diagnosticsEnabled() && bool(DIAG_WEATHER, true);
    }

    public static boolean diagWind() {
        return diagnosticsEnabled() && bool(DIAG_WIND, true);
    }

    public static boolean diagColdSweat() {
        return diagnosticsEnabled() && bool(DIAG_COLDSWEAT, true);
    }

    public static boolean diagAtmospherics() {
        return diagnosticsEnabled() && bool(DIAG_ATMOSPHERICS, true);
    }

    public static boolean diagSimpleClouds() {
        return diagnosticsEnabled() && bool(DIAG_SIMPLECLOUDS, true);
    }

    public static boolean diagFallback() {
        return diagnosticsEnabled() && bool(DIAG_FALLBACK, true);
    }
}
