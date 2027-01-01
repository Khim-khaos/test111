package com.climatesync.compat;

import java.lang.reflect.Method;
import net.minecraft.world.level.Level;

/**
 * Read-only view of Simple Clouds 0.7.3 weather ownership.
 * <p>
 * Only loaded after {@link CompatState#hasSimpleClouds()} returned {@code true}. ClimateSync
 * never calls {@code setExternalWeatherControl} and never touches cloud spawning or rain
 * levels: Simple Clouds remains the visual/local cloud layer and its existing pipeline with
 * Project Atmosphere is left untouched. The bridge only reports who owns external weather for
 * diagnostics.
 * <p>
 * The Simple Clouds API lives in a nested {@code jarjar} jar, so it is not on the compile
 * classpath; the few read-only calls are made through cached reflection and only from the
 * diagnostics (never on a per-tick or per-entity path).
 */
public final class SimpleCloudsBridge {
    private static volatile boolean resolved;
    private static volatile Object api;
    private static volatile Object hooks;
    private static volatile Method getCloudManager;
    private static volatile Method isExternalWeatherControlEnabled;
    private static volatile Method isCloudGeneratorActive;
    private static volatile Method shouldUseVanillaWeather;

    private SimpleCloudsBridge() {
    }

    /** Weather ownership as reported by the Simple Clouds API. */
    public record Ownership(
            boolean apiAvailable,
            boolean externalWeatherControl,
            boolean managerPresent,
            boolean cloudGeneratorActive,
            boolean usesVanillaWeather,
            String owner) {
    }

    public static Ownership ownership(Level level) {
        boolean apiAvailable = false;
        boolean external = false;
        boolean managerPresent = false;
        boolean generatorActive = false;
        boolean usesVanilla = true;
        try {
            resolve();
            if (hooks != null) {
                apiAvailable = true;
                if (isExternalWeatherControlEnabled != null) {
                    external = Boolean.TRUE.equals(isExternalWeatherControlEnabled.invoke(hooks));
                }
            }
            if (api != null && level != null && getCloudManager != null) {
                Object manager = getCloudManager.invoke(api, level);
                if (manager != null) {
                    managerPresent = true;
                    if (isCloudGeneratorActive != null) {
                        generatorActive = Boolean.TRUE.equals(isCloudGeneratorActive.invoke(manager));
                    }
                    if (shouldUseVanillaWeather != null) {
                        usesVanilla = Boolean.TRUE.equals(shouldUseVanillaWeather.invoke(manager));
                    }
                }
            }
        } catch (Throwable ignored) {
            // API not ready yet or absent: keep the conservative defaults
        }
        String owner;
        if (external) {
            owner = "external_weather_control";
        } else if (managerPresent && !usesVanilla) {
            owner = "simpleclouds";
        } else if (managerPresent) {
            owner = "vanilla_or_dimension_default";
        } else {
            owner = "none";
        }
        return new Ownership(apiAvailable, external, managerPresent, generatorActive, usesVanilla, owner);
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        synchronized (SimpleCloudsBridge.class) {
            if (resolved) {
                return;
            }
            try {
                Class<?> apiClass = Class.forName("dev.nonamecrackers2.simpleclouds.api.SimpleCloudsAPI");
                Method getApi = apiClass.getMethod("getApi");
                api = getApi.invoke(null);
                if (api != null) {
                    Method getHooks = apiClass.getMethod("getHooks");
                    hooks = getHooks.invoke(api);
                    if (hooks != null) {
                        isExternalWeatherControlEnabled = findMethod(hooks.getClass(), "isExternalWeatherControlEnabled");
                    }
                    getCloudManager = findMethod(apiClass, "getCloudManager", Level.class);
                    Class<?> managerClass = Class.forName(
                            "dev.nonamecrackers2.simpleclouds.api.common.world.ScAPICloudManager");
                    isCloudGeneratorActive = findMethod(managerClass, "isCloudGeneratorActive");
                    shouldUseVanillaWeather = findMethod(managerClass, "shouldUseVanillaWeather");
                }
            } catch (Throwable ignored) {
                api = null;
                hooks = null;
            } finally {
                resolved = true;
            }
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
