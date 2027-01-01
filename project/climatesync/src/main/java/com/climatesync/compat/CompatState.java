package com.climatesync.compat;

import net.neoforged.fml.ModList;

/**
 * Detects which optional integration partners are present.
 * <p>
 * Kept free of any references to third-party classes on purpose: it is the only
 * place that is allowed to be loaded when none of the supported mods is installed.
 */
public final class CompatState {
    /** The only dimension ClimateSync changes. */
    public static final String CUBIC_DIMENSION = "earthplatform:cubic";

    private static final boolean EARTH_PLATFORM = isLoaded("earthplatform");
    private static final boolean ATMOSPHERICS = isLoaded("aeronauticswinds");
    private static final boolean COLD_SWEAT = isLoaded("cold_sweat");
    private static final boolean SERENE_SEASONS = isLoaded("sereneseasons");
    private static final boolean PROJECT_ATMOSPHERE = isLoaded("projectatmosphere");
    private static final boolean TWISTERMILL = isLoaded("twistermill");
    private static final boolean SIMPLE_CLOUDS = isLoaded("simpleclouds");
    private static final boolean COLD_SWEAT_ALTITUDE = isLoaded("coldsweat_altitude");

    private CompatState() {
    }

    private static boolean isLoaded(String modId) {
        try {
            ModList list = ModList.get();
            return list != null && list.isLoaded(modId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasEarthPlatform() {
        return EARTH_PLATFORM;
    }

    public static boolean hasAtmospherics() {
        return ATMOSPHERICS;
    }

    public static boolean hasColdSweat() {
        return COLD_SWEAT;
    }

    public static boolean hasSereneSeasons() {
        return SERENE_SEASONS;
    }

    /** Cold Sweat only applies its Serene Seasons modifier when both mods are present. */
    public static boolean hasColdSweatSeasons() {
        return COLD_SWEAT && SERENE_SEASONS;
    }

    public static boolean hasProjectAtmosphere() {
        return PROJECT_ATMOSPHERE;
    }

    public static boolean hasTwistermill() {
        return TWISTERMILL;
    }

    public static boolean hasSimpleClouds() {
        return SIMPLE_CLOUDS;
    }

    public static boolean hasColdSweatAltitude() {
        return COLD_SWEAT_ALTITUDE;
    }

    /** Safe version string of an optional mod for diagnostics, or {@code "absent"}. */
    public static String versionOf(String modId) {
        try {
            ModList list = ModList.get();
            if (list == null) {
                return "unknown";
            }
            return list.getModContainerById(modId)
                    .map(container -> container.getModInfo().getVersion().toString())
                    .orElse("absent");
        } catch (Throwable ignored) {
            return "unknown";
        }
    }
}
