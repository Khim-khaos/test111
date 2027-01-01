package com.climatesync.atmosphere;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.AtmosphericsBridge;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.EarthPlatformBridge;
import com.climatesync.compat.ProjectAtmosphereBridge;
import com.climatesync.compat.SeasonBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

/**
 * Server-side authoritative atmosphere engine for {@code earthplatform:cubic}.
 * <p>
 * One snapshot per weather cell (region cell in X/Z, vertical layer in Y) and TTL; the cache
 * never holds references to levels, chunks or entities. All computations run on the server
 * thread; the client receives compact snapshots via {@code AtmosphereSync}.
 * <p>
 * Data flow: Earth Platform geography + CHELSA base (already contains EP's altitude lapse),
 * Earth Platform diurnal swing, Serene Seasons seasonal offset, Create: Atmospherics dynamic
 * weather delta, Project Atmosphere forecast generators for pressure/humidity/base wind
 * (private region, no PA global state) and a ClimateSync fallback estimator for cloud cover,
 * precipitation and storm intensity (PA's live simulation is Overworld-only).
 */
public final class AtmosphereEngine {
    private static final int CELL_SIZE = 32;
    private static final int PA_GRID_STEP = 96;
    private static final int PA_GRID_RADIUS = 1;
    private static final float[] PA_SAMPLE_TICKS = {21000.0f, 6000.0f, 9000.0f, 12000.0f, 18000.0f};

    private record CellKey(String dimension, int cellX, int cellY, int cellZ) {
    }

    private record CachedSnapshot(AtmosphereSnapshot snapshot, String seasonStamp) {
    }

    private record WindKey(String dimension, int regionX, int regionZ, int regionSize) {
    }

    private static final class SmoothedWind {
        double x;
        double z;
        double gust;
        long updatedTick;
        boolean initialized;
    }

    private static final Map<CellKey, CachedSnapshot> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final Map<WindKey, SmoothedWind> REGION_WIND = new ConcurrentHashMap<>();

    private static final AtomicLong SNAPSHOTS_COMPUTED = new AtomicLong();
    private static final AtomicLong SNAPSHOT_CACHE_HITS = new AtomicLong();
    private static final AtomicLong PA_FORECAST_HITS = new AtomicLong();
    private static final AtomicLong FALLBACK_WEATHER_HITS = new AtomicLong();
    private static final AtomicLong WIND_PA_HITS = new AtomicLong();
    private static final AtomicLong WIND_LOCAL_HITS = new AtomicLong();

    private AtmosphereEngine() {
    }

    /** @return {@code true} when the ClimateSync adapter is active for this server level */
    public static boolean isActive(ServerLevel level) {
        return level != null
                && ClimateSyncConfig.integrationEnabled()
                && ClimateSyncConfig.earthPlatformEnabled()
                && ClimateSyncHooks.shouldUseEarthClimate(level);
    }

    /**
     * Returns the cached or freshly computed snapshot for a block position.
     *
     * @return the snapshot, or {@code null} when the adapter is inactive or Earth Platform
     *         cannot provide a climate value for this position
     */
    public static AtmosphereSnapshot getSnapshot(ServerLevel level, BlockPos pos) {
        if (!isActive(level) || pos == null) {
            return null;
        }
        String dimension = level.dimension().location().toString();
        int cellX = Math.floorDiv(pos.getX(), CELL_SIZE);
        int cellY = Math.floorDiv(pos.getY(), CELL_SIZE);
        int cellZ = Math.floorDiv(pos.getZ(), CELL_SIZE);
        CellKey key = new CellKey(dimension, cellX, cellY, cellZ);
        long now = level.getGameTime();
        String seasonStamp = seasonStamp(level);
        CachedSnapshot cached = SNAPSHOTS.get(key);
        if (cached != null) {
            AtmosphereSnapshot snapshot = cached.snapshot();
            // The snapshot carries both weather and wind, so the shorter of the two TTLs
            // decides when it must be recomputed.
            int ttl = Math.max(1, Math.min(
                    ClimateSyncConfig.weatherCacheTtlTicks(),
                    ClimateSyncConfig.windCacheTtlTicks()));
            if (snapshot.isFresh(now, ttl)
                    && cached.seasonStamp().equals(seasonStamp)) {
                SNAPSHOT_CACHE_HITS.incrementAndGet();
                return snapshot;
            }
        }
        AtmosphereSnapshot computed = compute(level, pos.immutable(), now, seasonStamp);
        if (computed == null) {
            return null;
        }
        if (SNAPSHOTS.size() > 4096) {
            SNAPSHOTS.clear();
        }
        SNAPSHOTS.put(key, new CachedSnapshot(computed, seasonStamp));
        SNAPSHOTS_COMPUTED.incrementAndGet();
        return computed;
    }

    /** Convenience for wind consumers: the snapshot's wind vector at a block position. */
    public static WindState getWindState(ServerLevel level, double x, double y, double z) {
        BlockPos pos = BlockPos.containing(x, y, z);
        AtmosphereSnapshot snapshot = getSnapshot(level, pos);
        return snapshot == null ? null : snapshot.wind();
    }

    /**
     * Earth Platform CHELSA base temperature in Celsius at a position, including EP's own
     * altitude lapse rate and the optional additional lapse rate from the config (default 0).
     *
     * @return the baseline in Celsius, or {@code NaN} when Earth Platform is unavailable
     */
    public static double baselineCelsius(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return Double.NaN;
        }
        double celsius = EarthPlatformBridge.celsius(level, pos.getX(), pos.getY(), pos.getZ());
        if (!Double.isFinite(celsius)) {
            return Double.NaN;
        }
        double extra = ClimateSyncConfig.extraLapseRateCPerBlock();
        if (extra != 0.0 && pos.getY() > 62) {
            celsius += extra * (pos.getY() - 62);
        }
        return celsius;
    }

    /** Precipitation flag used for the diurnal swing (same source as Create: Atmospherics in cubic). */
    public static boolean precipitationFlag(Level level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        if (CompatState.hasAtmospherics() && ClimateSyncConfig.atmosphericsEnabled()) {
            try {
                return AtmosphericsBridge.biomePrecipitation(level, pos);
            } catch (Throwable ignored) {
                // fall through to the biome check
            }
        }
        try {
            Holder<Biome> biome = level.getBiomeManager().getBiome(pos);
            return biome != null && biome.value().hasPrecipitation();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Diurnal swing in Celsius at a position; {@code 0} when disabled. */
    public static double diurnalDeltaC(Level level, BlockPos pos, double celsius) {
        if (!ClimateSyncConfig.diurnalEnabled() || !Double.isFinite(celsius)) {
            return 0.0;
        }
        return EarthPlatformBridge.diurnalDeltaC(celsius, level.getDayTime(), precipitationFlag(level, pos));
    }

    /** Seasonal offset in Celsius from the single Serene Seasons calendar; {@code 0} when unavailable. */
    public static double seasonalDeltaC(Level level) {
        if (level == null || !ClimateSyncConfig.sereneSeasonsEnabled() || !CompatState.hasSereneSeasons()) {
            return 0.0;
        }
        try {
            return SeasonBridge.seasonalDeltaC(level);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /** Season stamp used for cache invalidation. */
    public static String seasonStamp(Level level) {
        if (level == null || !ClimateSyncConfig.sereneSeasonsEnabled() || !CompatState.hasSereneSeasons()) {
            return "none";
        }
        try {
            return SeasonBridge.stamp(level);
        } catch (Throwable ignored) {
            return "none";
        }
    }

    private static AtmosphereSnapshot compute(ServerLevel level, BlockPos pos, long now, String seasonStamp) {
        double x = pos.getX() + 0.5;
        double y = pos.getY();
        double z = pos.getZ() + 0.5;

        double celsius = baselineCelsius(level, pos);
        if (!Double.isFinite(celsius)) {
            return null;
        }
        double diurnal = diurnalDeltaC(level, pos, celsius);
        double season = seasonalDeltaC(level);
        double weatherDelta = CompatState.hasAtmospherics() && ClimateSyncConfig.atmosphericsEnabled()
                ? AtmosphericsBridge.weatherDeltaC(level, x, y, z)
                : 0.0;

        EarthPlatformBridge.GeoInfo geo = null;
        try {
            geo = EarthPlatformBridge.geography(level, pos.getX(), pos.getZ());
        } catch (Throwable ignored) {
            // geography is optional diagnostics/terrain information
        }
        double latitude = geo == null ? 0.0 : geo.latitude();
        double longitude = geo == null ? 0.0 : geo.longitude();
        double elevation = geo == null ? 0.0 : geo.elevationMeters();

        WeatherSource weatherSource = WeatherSource.CLIMATESYNC_FALLBACK;
        WindSource windSource = WindSource.CLIMATESYNC_LOCAL;
        ProviderStatus status = ProviderStatus.FALLBACK;
        String fallbackReason = "";
        double pressure = standardPressureHpa(y);
        double humidity = fallbackHumidity(level, pos);
        WindState wind = WindState.CALM;

        boolean paRequested = ClimateSyncConfig.useProjectAtmosphereWeather() || ClimateSyncConfig.useProjectAtmosphereWind();
        PaForecastResult pa = null;
        if (paRequested && CompatState.hasProjectAtmosphere()) {
            pa = sampleProjectAtmosphere(level, pos, now, seasonStamp, celsius, diurnal, season);
        }

        if (ClimateSyncConfig.useProjectAtmosphereWeather()) {
            if (pa != null) {
                pressure = pa.pressureHpa();
                humidity = pa.relativeHumidity();
                weatherSource = WeatherSource.PROJECT_ATMOSPHERE;
                PA_FORECAST_HITS.incrementAndGet();
                status = ProviderStatus.PARTIAL;
                fallbackReason = "project_atmosphere_live_simulation_overworld_only";
            } else {
                FALLBACK_WEATHER_HITS.incrementAndGet();
                fallbackReason = CompatState.hasProjectAtmosphere()
                        ? "project_atmosphere_forecast_unavailable"
                        : "project_atmosphere_absent";
                status = ProviderStatus.FALLBACK;
            }
        } else {
            FALLBACK_WEATHER_HITS.incrementAndGet();
            fallbackReason = "weather_provider_climatesync_fallback";
            status = ProviderStatus.FALLBACK;
        }

        if (ClimateSyncConfig.useProjectAtmosphereWind()) {
            if (pa != null) {
                wind = applyProjectAtmosphereWind(level, pos, pa, seasonStamp, now);
                windSource = WindSource.PROJECT_ATMOSPHERE;
                WIND_PA_HITS.incrementAndGet();
                if (status == ProviderStatus.FALLBACK) {
                    status = ProviderStatus.PARTIAL;
                }
            } else {
                wind = fallbackWind(level, x, y, z, pos);
                windSource = WindSource.CLIMATESYNC_LOCAL;
                WIND_LOCAL_HITS.incrementAndGet();
            }
        } else {
            wind = fallbackWind(level, x, y, z, pos);
            windSource = WindSource.CLIMATESYNC_LOCAL;
            WIND_LOCAL_HITS.incrementAndGet();
            if (fallbackReason.isEmpty()) {
                fallbackReason = "wind_provider_climatesync_local";
            }
        }

        double airTemperature = celsius + diurnal + season + weatherDelta;

        // Cloud cover, precipitation and storm are estimated locally because Project
        // Atmosphere's live state does not run in cubic (Overworld-only in PA 0.9.1.2).
        double lowPressure = clamp((1013.25 - pressure) / 40.0, 0.0, 1.0);
        double humidityTerm = clamp((humidity - 0.55) / 0.45, 0.0, 1.0);
        double cloudCover = clamp(humidityTerm * 0.7 + lowPressure * 0.5, 0.0, 1.0);
        double precipitation = cloudCover > 0.55
                ? clamp((cloudCover - 0.55) / 0.45 * (0.4 + 0.6 * humidityTerm), 0.0, 1.0)
                : 0.0;
        double windFactor = clamp(wind.speed() / 30.0, 0.0, 1.0);
        double storm = clamp((lowPressure * 0.5 + humidityTerm * 0.3 + windFactor * 0.2 - 0.45) * 2.0, 0.0, 1.0);
        PrecipitationType precipitationType = precipitation <= 0.02
                ? PrecipitationType.NONE
                : (airTemperature <= 0.0 ? PrecipitationType.SNOW
                        : (airTemperature <= 2.0 ? PrecipitationType.SLEET : PrecipitationType.RAIN));
        if (precipitation > 0.6 && storm > 0.8 && airTemperature > 5.0) {
            precipitationType = PrecipitationType.HAIL;
        }

        return new AtmosphereSnapshot(
                level.dimension().location().toString(),
                pos,
                now,
                latitude,
                longitude,
                elevation,
                celsius,
                season,
                diurnal,
                weatherDelta,
                airTemperature,
                humidity,
                pressure,
                wind.x(),
                wind.z(),
                wind.vertical(),
                wind.gustSpeed(),
                cloudCover,
                precipitation,
                precipitationType,
                storm,
                status,
                weatherSource,
                windSource,
                fallbackReason);
    }

    private static PaForecastResult sampleProjectAtmosphere(
            ServerLevel level, BlockPos pos, long now, String seasonStamp,
            double celsius, double diurnal, double season) {
        try {
            int regionSize = ClimateSyncConfig.weatherRegionSize();
            int regionX = Math.floorDiv(pos.getX(), regionSize);
            int regionZ = Math.floorDiv(pos.getZ(), regionSize);
            BlockPos center = new BlockPos(
                    regionX * regionSize + regionSize / 2,
                    pos.getY(),
                    regionZ * regionSize + regionSize / 2);
            List<PaSampleInput> inputs = new ArrayList<>();
            for (int gx = -PA_GRID_RADIUS; gx <= PA_GRID_RADIUS; gx++) {
                for (int gz = -PA_GRID_RADIUS; gz <= PA_GRID_RADIUS; gz++) {
                    BlockPos sp = new BlockPos(center.getX() + gx * PA_GRID_STEP, center.getY(), center.getZ() + gz * PA_GRID_STEP);
                    Holder<Biome> biome = level.getBiomeManager().getBiome(sp);
                    if (biome == null || biome.unwrapKey().isEmpty()) {
                        continue;
                    }
                    float sampleCelsius = (float) baselineCelsius(level, sp);
                    if (!Float.isFinite(sampleCelsius)) {
                        sampleCelsius = (float) celsius;
                    }
                    boolean wet = precipitationFlag(level, sp);
                    float[][] week = new float[7][2];
                    long dayBase = level.getDayTime() - (level.getDayTime() % 24000L);
                    for (int day = 0; day < 7; day++) {
                        float min = Float.POSITIVE_INFINITY;
                        float max = Float.NEGATIVE_INFINITY;
                        for (float tick : PA_SAMPLE_TICKS) {
                            long sampleTime = dayBase + day * 24000L + (long) tick;
                            double swing = ClimateSyncConfig.diurnalEnabled()
                                    ? EarthPlatformBridge.diurnalDeltaC(sampleCelsius, sampleTime, wet)
                                    : 0.0;
                            float value = (float) (sampleCelsius + swing + season);
                            min = Math.min(min, value);
                            max = Math.max(max, value);
                        }
                        week[day][0] = min;
                        week[day][1] = max;
                    }
                    inputs.add(new PaSampleInput(biome.unwrapKey().get().location(), sp, week, 1));
                }
            }
            if (inputs.isEmpty()) {
                return null;
            }
            return ProjectAtmosphereBridge.sample(level, center, pos, inputs, now, seasonStamp, regionSize);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static WindState applyProjectAtmosphereWind(
            ServerLevel level, BlockPos pos, PaForecastResult pa, String seasonStamp, long now) {
        int regionSize = ClimateSyncConfig.weatherRegionSize();
        int regionX = Math.floorDiv(pos.getX(), regionSize);
        int regionZ = Math.floorDiv(pos.getZ(), regionSize);
        WindKey key = new WindKey(level.dimension().location().toString(), regionX, regionZ, regionSize);

        double speed = pa.windBaseSpeedMps();
        double angle = pa.windAngleRadians();
        double newX = Math.cos(angle) * speed;
        double newZ = Math.sin(angle) * speed;
        double newGust = pa.windGustSpeedMps();

        // Exponential smoothing between consecutive refreshes of the same region.
        double alpha = clamp(ClimateSyncConfig.windSmoothing(), 0.0, 1.0);
        WindKey windKey = key;
        SmoothedWind smoothed = REGION_WIND.computeIfAbsent(windKey, ignored -> new SmoothedWind());
        double x;
        double z;
        double gust;
        synchronized (smoothed) {
            if (!smoothed.initialized) {
                smoothed.x = newX;
                smoothed.z = newZ;
                smoothed.gust = newGust;
                smoothed.initialized = true;
            } else {
                smoothed.x += (newX - smoothed.x) * alpha;
                smoothed.z += (newZ - smoothed.z) * alpha;
                smoothed.gust += (newGust - smoothed.gust) * alpha;
            }
            smoothed.updatedTick = now;
            x = smoothed.x;
            z = smoothed.z;
            gust = smoothed.gust;
        }

        // Blend across the border with an already cached neighbour region (smoothing between regions).
        int edge = Math.min(
                Math.floorMod(pos.getX(), regionSize),
                regionSize - 1 - Math.floorMod(pos.getX(), regionSize));
        int edgeZ = Math.min(
                Math.floorMod(pos.getZ(), regionSize),
                regionSize - 1 - Math.floorMod(pos.getZ(), regionSize));
        int edgeDistance = Math.min(edge, edgeZ);
        if (edgeDistance < 48) {
            int neighbourX = regionX + (edge <= edgeZ ? (Math.floorMod(pos.getX(), regionSize) == edge ? -1 : 1) : 0);
            int neighbourZ = regionZ + (edge > edgeZ ? (Math.floorMod(pos.getZ(), regionSize) == edgeZ ? -1 : 1) : 0);
            WindKey neighbourKey = new WindKey(key.dimension(), neighbourX, neighbourZ, regionSize);
            SmoothedWind neighbour = REGION_WIND.get(neighbourKey);
            if (neighbour != null) {
                double nx;
                double nz;
                double ng;
                synchronized (neighbour) {
                    nx = neighbour.x;
                    nz = neighbour.z;
                    ng = neighbour.gust;
                }
                double weight = (48.0 - edgeDistance) / 48.0 * 0.5;
                x = x * (1.0 - weight) + nx * weight;
                z = z * (1.0 - weight) + nz * weight;
                gust = gust * (1.0 - weight) + ng * weight;
            }
        }

        double horizontalFactor = heightFactor(pos.getY());
        double terrainFactor = terrainFactor(level, pos);
        x *= horizontalFactor * terrainFactor;
        z *= horizontalFactor * terrainFactor;
        gust *= horizontalFactor * terrainFactor;

        double vertical = 0.0;
        if (CompatState.hasAtmospherics() && ClimateSyncConfig.atmosphericsEnabled()) {
            // Keep AW's unique vertical thermal component without its horizontal base wind.
            vertical = AtmosphericsBridge.nativeWind(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5).vertical();
        }
        return new WindState(x, z, vertical, Math.max(gust, Math.hypot(x, z)));
    }

    private static WindState fallbackWind(ServerLevel level, double x, double y, double z, BlockPos pos) {
        if (!CompatState.hasAtmospherics() || !ClimateSyncConfig.atmosphericsEnabled()) {
            return WindState.CALM;
        }
        // Create: Atmospherics' own wind field is the single fallback base; its altitude
        // profile and thermals are already included, so only terrain shelter is applied here.
        WindState nativeWind = AtmosphericsBridge.nativeWind(level, x, y, z);
        double terrainFactor = terrainFactor(level, pos);
        return new WindState(
                nativeWind.x() * terrainFactor,
                nativeWind.z() * terrainFactor,
                nativeWind.vertical(),
                Math.max(nativeWind.gustSpeed() * terrainFactor, nativeWind.speed() * terrainFactor));
    }

    private static double heightFactor(double y) {
        if (!ClimateSyncConfig.windProfileEnabled()) {
            return 1.0;
        }
        double floor = ClimateSyncConfig.windFloorY();
        double ceiling = ClimateSyncConfig.windCeilingY();
        double surface = clamp(ClimateSyncConfig.windSurfaceFraction(), 0.0, 1.0);
        if (ceiling <= floor) {
            return 1.0;
        }
        if (y <= floor) {
            return surface;
        }
        if (y >= ceiling) {
            return 1.0;
        }
        double t = (y - floor) / (ceiling - floor);
        double smooth = t * t * (3.0 - 2.0 * t);
        return surface + (1.0 - surface) * smooth;
    }

    private static double terrainFactor(ServerLevel level, BlockPos pos) {
        if (!ClimateSyncConfig.windTerrainEnabled()) {
            return 1.0;
        }
        boolean exposed = true;
        try {
            // Never load a chunk just to sample wind: unloaded columns are treated as open.
            if (level.hasChunkAt(pos)) {
                exposed = level.canSeeSky(pos);
            }
        } catch (Throwable ignored) {
            exposed = true;
        }
        double roughness = clamp(ClimateSyncConfig.windRoughness(), 0.0, 1.0);
        double factor;
        if (exposed) {
            factor = 1.0 + ClimateSyncConfig.windExposureStrength() * roughness;
        } else {
            factor = 1.0 - ClimateSyncConfig.windShelterStrength();
        }
        // Rough terrain slightly increases surface turbulence losses.
        factor *= 1.0 - 0.15 * roughness;
        return clamp(factor, 0.1, 1.5);
    }

    private static double standardPressureHpa(double y) {
        double h = Math.max(-500.0, Math.min(20000.0, y));
        double p = 1013.25 * Math.pow(1.0 - 0.0065 * h / 288.15, 5.255932362359814);
        return Double.isFinite(p) ? clamp(p, 800.0, 1100.0) : 1013.25;
    }

    private static double fallbackHumidity(ServerLevel level, BlockPos pos) {
        try {
            Holder<Biome> biome = level.getBiomeManager().getBiome(pos);
            if (biome != null) {
                float downfall = biome.value().getModifiedClimateSettings().downfall();
                if (Float.isFinite(downfall)) {
                    return clamp(downfall, 0.0, 1.0);
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return 0.5;
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }

    /** Drops all cached snapshots and regional winds (server stop / config reload). */
    public static void clearAll() {
        SNAPSHOTS.clear();
        REGION_WIND.clear();
        if (CompatState.hasProjectAtmosphere()) {
            try {
                ProjectAtmosphereBridge.clearCache();
            } catch (Throwable ignored) {
                // bridge not initialized yet
            }
        }
    }

    /** Drops cached data for one dimension (for example when its season changes). */
    public static void invalidateDimension(String dimension) {
        if (dimension == null) {
            return;
        }
        SNAPSHOTS.keySet().removeIf(key -> key.dimension().equals(dimension));
        REGION_WIND.keySet().removeIf(key -> key.dimension().equals(dimension));
    }

    /** Drops cached snapshots only (for example when the season stamp changed). */
    public static void invalidateSnapshots(String dimension) {
        if (dimension == null) {
            SNAPSHOTS.clear();
            return;
        }
        SNAPSHOTS.keySet().removeIf(key -> key.dimension().equals(dimension));
    }

    public static long snapshotsComputed() {
        return SNAPSHOTS_COMPUTED.get();
    }

    public static long snapshotCacheHits() {
        return SNAPSHOT_CACHE_HITS.get();
    }

    public static long paForecastHits() {
        return PA_FORECAST_HITS.get();
    }

    public static long fallbackWeatherHits() {
        return FALLBACK_WEATHER_HITS.get();
    }

    public static long windPaHits() {
        return WIND_PA_HITS.get();
    }

    public static long windLocalHits() {
        return WIND_LOCAL_HITS.get();
    }
}
