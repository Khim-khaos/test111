package com.climatesync.compat;

import com.climatesync.ClimateSync;
import com.climatesync.atmosphere.PaForecastResult;
import com.climatesync.atmosphere.PaSampleInput;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.Gabou.projectatmosphere.modules.core.WindVector;
import net.Gabou.projectatmosphere.modules.humidity.HumidityGenerator;
import net.Gabou.projectatmosphere.modules.pressure.PressureGenerator;
import net.Gabou.projectatmosphere.modules.region.ForecastRegion;
import net.Gabou.projectatmosphere.modules.region.RegionBiomeSample;
import net.Gabou.projectatmosphere.modules.wind.WindGenerator;
import net.Gabou.projectatmosphere.util.RegionInstanceKey;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Bridge to Project Atmosphere 0.9.1.2 public forecast generators.
 * <p>
 * Only loaded after {@link CompatState#hasProjectAtmosphere()} returned {@code true}.
 * <p>
 * Project Atmosphere's live simulation and its global region registries are Overworld-only
 * and keyed by {@code RegionInstanceKey(regionX, regionZ, regionSize)} without a dimension, so
 * ClimateSync must not generate cubic regions into PA's global maps. Instead this bridge builds
 * a <b>private</b> {@link ForecastRegion} from PA's public generators
 * ({@code HumidityGenerator}, {@code PressureGenerator}, {@code WindGenerator},
 * {@code ForecastRegion.aggregate}) using a throw-away region key that never enters PA's
 * registries. The temperature week fed into those generators is produced by ClimateSync from
 * Earth Platform's climate base, so PA's vanilla-biome temperature generator and its second
 * altitude lapse rate are not used.
 */
public final class ProjectAtmosphereBridge {
    private static final int DUMMY_REGION_SIZE = 512;
    private static final long REBUILD_INTERVAL_TICKS = 6000L;
    private static final int MAX_CACHE_ENTRIES = 256;

    private static final Map<String, CachedRegion> CACHE = new ConcurrentHashMap<>();
    private static volatile boolean failureLogged;

    private ProjectAtmosphereBridge() {
    }

    private record CachedRegion(ForecastRegion region, long builtTick, long day, String seasonStamp) {
    }

    /**
     * Samples PA's regional forecast for the given ClimateSync region.
     *
     * @return the sampled pressure/humidity/wind, or {@code null} when PA could not build the
     *         forecast (the caller then uses the ClimateSync fallback)
     */
    public static PaForecastResult sample(
            ServerLevel level,
            BlockPos center,
            BlockPos at,
            List<PaSampleInput> inputs,
            long gameTime,
            String seasonStamp,
            int regionSize) {
        if (level == null || center == null || at == null || inputs == null || inputs.isEmpty()) {
            return null;
        }
        try {
            String key = level.dimension().location() + "|" + Math.floorDiv(center.getX(), regionSize)
                    + "|" + Math.floorDiv(center.getZ(), regionSize) + "|" + regionSize;
            long day = level.getDayTime() / 24000L;
            CachedRegion cached = CACHE.get(key);
            if (cached == null || cached.day() != day || !cached.seasonStamp().equals(seasonStamp)
                    || gameTime - cached.builtTick() >= REBUILD_INTERVAL_TICKS
                    || gameTime < cached.builtTick()) {
                ForecastRegion region = build(level, center, inputs);
                if (region == null) {
                    return null;
                }
                if (CACHE.size() > MAX_CACHE_ENTRIES) {
                    CACHE.clear();
                }
                cached = new CachedRegion(region, gameTime, day, seasonStamp);
                CACHE.put(key, cached);
            }
            ForecastRegion region = cached.region();
            double pressure = region.samplePressure(gameTime);
            Vec3 samplePos = new Vec3(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            double humidity = region.sampleHumidity(samplePos, gameTime) / 100.0;
            WindVector wind = region.sampleWind(gameTime);
            double speed = wind == null ? 0.0 : wind.baseSpeed();
            double angle = wind == null ? 0.0 : wind.angleRadians();
            double gust = wind == null ? 0.0 : wind.gustSpeed();
            if (!Double.isFinite(pressure) || !Double.isFinite(humidity)
                    || !Double.isFinite(speed) || !Double.isFinite(angle) || !Double.isFinite(gust)) {
                return null;
            }
            return new PaForecastResult(pressure, humidity, Math.max(0.0, speed), angle, Math.max(0.0, gust));
        } catch (Throwable error) {
            if (!failureLogged) {
                failureLogged = true;
                ClimateSync.LOGGER.warn("[ClimateSync] Project Atmosphere forecast sampling failed; using ClimateSync fallback weather", error);
            }
            return null;
        }
    }

    private static ForecastRegion build(ServerLevel level, BlockPos center, List<PaSampleInput> inputs) {
        long day = level.getDayTime() / 24000L;
        List<ForecastRegion.GeneratedSample> partial = new ArrayList<>(inputs.size());
        for (PaSampleInput input : inputs) {
            if (input == null || input.biomeId() == null || input.pos() == null || input.temperatureWeek() == null) {
                continue;
            }
            RegionBiomeSample sample = new RegionBiomeSample(input.biomeId(), input.pos(), Math.max(1, input.weight()));
            float[][] temperature = input.temperatureWeek();
            float[][] humidity = HumidityGenerator.generateWeekForecast(level, sample, temperature, day);
            float[][] pressure = PressureGenerator.generateWeekForecast(sample, temperature, humidity, day);
            partial.add(new ForecastRegion.GeneratedSample(sample, temperature, humidity, pressure, null));
        }
        if (partial.isEmpty()) {
            return null;
        }
        List<ForecastRegion.GeneratedSample> withWind = WindGenerator.attachWindForecasts(partial);
        RegionInstanceKey dummyKey = new RegionInstanceKey(0, 0, DUMMY_REGION_SIZE);
        return ForecastRegion.aggregate(dummyKey, center, withWind, new float[0]);
    }

    /** Clears the private forecast cache (for example on server stop). */
    public static void clearCache() {
        CACHE.clear();
    }
}
