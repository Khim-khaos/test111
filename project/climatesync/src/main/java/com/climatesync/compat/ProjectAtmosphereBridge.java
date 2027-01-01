package com.climatesync.compat;

import com.climatesync.ClimateSync;
import com.climatesync.atmosphere.GeoClimateSample;
import com.climatesync.atmosphere.PaForecastResult;
import com.climatesync.atmosphere.PaSampleInput;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.Gabou.projectatmosphere.modules.core.WindVector;
import net.Gabou.projectatmosphere.modules.pressure.PressureGenerator;
import net.Gabou.projectatmosphere.modules.region.ForecastRegion;
import net.Gabou.projectatmosphere.modules.region.RegionBiomeSample;
import net.Gabou.projectatmosphere.util.RegionInstanceKey;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Bridge to Project Atmosphere 0.9.1.2 forecast containers.
 * <p>
 * Only loaded after {@link CompatState#hasProjectAtmosphere()} returned {@code true}.
 * <p>
 * Project Atmosphere's live simulation and its global region registries are Overworld-only
 * and keyed by {@code RegionInstanceKey(regionX, regionZ, regionSize)} without a dimension, so
 * ClimateSync must not generate cubic regions into PA's global maps and never calls
 * {@code ForecastOrchestrator.tick()}. Instead this bridge builds a <b>private</b>
 * {@link ForecastRegion} — a forecast container, <b>not</b> a live simulation — using:
 * <ul>
 *   <li>{@code PressureGenerator} at the single reference height
 *       {@code AtmosphereEngine.PA_REFERENCE_Y} (64). PA's generator is biome-independent
 *       except for the seed hash; a neutral {@code climatesync:geo_region} id is used so no
 *       vanilla biome data enters PA. No PA altitude factor is applied.</li>
 *   <li>ClimateSync weekly humidity and wind curves derived from the geographic
 *       {@link GeoClimateSample} (CHELSA normals / documented estimates). PA's biome-bound
 *       {@code HumidityGenerator} and {@code WindGenerator} (which both read vanilla biomes and
 *       the latter applies its own altitude factor) are deliberately not used.</li>
 *   <li>ClimateSync temperature week produced by {@code AtmosphereEngine}.</li>
 * </ul>
 * The forecast cache key is dimension + region X/Z + region size; Y is intentionally absent
 * because the forecast is generated at the fixed reference height and the ClimateSync height
 * profile is applied once afterwards by {@code AtmosphereEngine}.
 */
public final class ProjectAtmosphereBridge {
    private static final int DUMMY_REGION_SIZE = 512;
    private static final long REBUILD_INTERVAL_TICKS = 6000L;
    private static final int MAX_CACHE_ENTRIES = 256;
    /** Neutral, non-vanilla seed id used only for PA's deterministic pressure seed. */
    private static final ResourceLocation NEUTRAL_SEED_ID =
            ResourceLocation.fromNamespaceAndPath("climatesync", "geo_region");
    /** Documented gust ratio (gust / mean wind speed) for the ClimateSync regional wind curve. */
    private static final float GUST_RATIO = 1.6f;

    private static final Map<String, CachedRegion> CACHE = new ConcurrentHashMap<>();
    private static volatile boolean failureLogged;

    private ProjectAtmosphereBridge() {
    }

    private record CachedRegion(ForecastRegion region, long builtTick, long day, String seasonStamp) {
    }

    /**
     * Samples the private Project Atmosphere forecast for the given ClimateSync region.
     *
     * @return pressure at the reference height, humidity fraction, wind base speed/angle/gust,
     *         or {@code null} when PA could not build the forecast (caller uses the ClimateSync
     *         fallback)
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
                if (CACHE.size() >= MAX_CACHE_ENTRIES) {
                    evict(gameTime, day, seasonStamp);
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
            return new PaForecastResult(pressure, clamp(humidity, 0.0, 1.0), Math.max(0.0, speed), angle, Math.max(0.0, gust));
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
        List<ForecastRegion.GeneratedSample> samples = new ArrayList<>(inputs.size());
        for (PaSampleInput input : inputs) {
            if (input == null || input.pos() == null || input.temperatureWeek() == null || input.geoClimate() == null) {
                continue;
            }
            GeoClimateSample geo = input.geoClimate();
            RegionBiomeSample sample = new RegionBiomeSample(
                    NEUTRAL_SEED_ID, input.pos(), Math.max(1, input.weight()));
            float[][] temperature = input.temperatureWeek();
            float[][] humidity = humidityWeek(geo, temperature);
            float[][] pressure = PressureGenerator.generateWeekForecast(sample, temperature, humidity, day);
            WindVector[] wind = windWeek(geo);
            samples.add(new ForecastRegion.GeneratedSample(sample, temperature, humidity, pressure, wind));
        }
        if (samples.isEmpty()) {
            return null;
        }
        RegionInstanceKey dummyKey = new RegionInstanceKey(0, 0, DUMMY_REGION_SIZE);
        return ForecastRegion.aggregate(dummyKey, center, samples, new float[0]);
    }

    /**
     * ClimateSync weekly relative-humidity curve (percent, {@code [0]=cooler part},
     * {@code [1]=warmer part}) derived from the climatological normal: the daily swing grows
     * with the temperature range. Documented estimate; no PA biome generator is involved.
     */
    private static float[][] humidityWeek(GeoClimateSample geo, float[][] temperature) {
        float base = (float) clamp(geo.typicalHumidity() * 100.0, 0.0, 100.0);
        float[][] week = new float[7][2];
        for (int d = 0; d < 7; d++) {
            float range = temperature != null && temperature.length > d && temperature[d] != null
                    && temperature[d].length >= 2 ? temperature[d][1] - temperature[d][0] : 0.0f;
            float swing = (float) clamp(range * 2.0, 4.0, 25.0);
            week[d][0] = (float) clamp(base - swing * 0.5f, 0.0, 100.0);
            week[d][1] = (float) clamp(base + swing * 0.5f, 0.0, 100.0);
        }
        return week;
    }

    /**
     * ClimateSync weekly base-wind curve from the geographic normal (speed m/s, angle the wind
     * blows towards in radians, gust m/s). The height profile is NOT applied here: the base
     * vector is height-independent and {@code AtmosphereEngine} applies the single ClimateSync
     * height profile afterwards.
     */
    private static WindVector[] windWeek(GeoClimateSample geo) {
        double baseSpeed = clamp(geo.typicalWindSpeedMps(), 0.0, 60.0);
        double baseAngle = geo.prevailingWindAngleRad();
        double phase = Math.toRadians(geo.latitude() + geo.longitude());
        WindVector[] week = new WindVector[7];
        for (int d = 0; d < 7; d++) {
            double dayFactor = 0.9 + 0.1 * Math.cos(phase + d * 0.6);
            double speed = clamp(baseSpeed * dayFactor, 0.0, 60.0);
            double angle = baseAngle + 0.15 * Math.sin(phase * 0.5 + d * 0.9);
            double gust = clamp(speed * GUST_RATIO, 0.0, 75.0);
            week[d] = new WindVector((float) speed, (float) angle, (float) gust);
        }
        return week;
    }

    /** Size-bounded eviction: stale entries first, then the oldest forecasts. */
    private static void evict(long gameTime, long day, String seasonStamp) {
        CACHE.entrySet().removeIf(entry -> {
            CachedRegion region = entry.getValue();
            return region.day() != day
                    || !region.seasonStamp().equals(seasonStamp)
                    || gameTime < region.builtTick()
                    || gameTime - region.builtTick() >= REBUILD_INTERVAL_TICKS * 4L;
        });
        if (CACHE.size() < MAX_CACHE_ENTRIES) {
            return;
        }
        List<Map.Entry<String, CachedRegion>> entries = new ArrayList<>(CACHE.entrySet());
        entries.sort(Comparator.comparingLong(e -> e.getValue().builtTick()));
        int toRemove = Math.max(1, entries.size() / 10);
        for (int i = 0; i < toRemove && i < entries.size(); i++) {
            CACHE.remove(entries.get(i).getKey(), entries.get(i).getValue());
        }
    }

    /** Clears the private forecast cache (for example on server stop). */
    public static void clearCache() {
        CACHE.clear();
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }
}
