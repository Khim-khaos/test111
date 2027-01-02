package com.climatesync.atmosphere;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.compat.AtmosphericsBridge;
import com.climatesync.compat.ClimateSyncHooks;
import com.climatesync.compat.CompatState;
import com.climatesync.compat.EarthPlatformBridge;
import com.climatesync.compat.ProjectAtmosphereBridge;
import com.climatesync.compat.SeasonBridge;
import com.climatesync.compat.SimpleCloudsBridge;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Server-side authoritative atmosphere engine for {@code earthplatform:cubic}.
 * <p>
 * <b>Single owner of atmospheric temperature and base wind.</b> Every consumer (Cold Sweat,
 * Create: Atmospherics, Twistermill, diagnostics) reads the same cached
 * {@link AtmosphereSnapshot}; no consumer recomputes Earth Platform temperatures or base wind.
 * <p>
 * One snapshot per weather cell (X/Z cell, vertical layer in Y) and TTL; the cache never holds
 * references to levels, chunks or entities. All computations run on the server thread; the
 * client receives compact snapshots via {@code AtmosphereSync}.
 * <p>
 * Ownership of each component in cubic:
 * <ul>
 *   <li><b>Geography and climate base:</b> Earth Platform (CHELSA / analytic fallback, already
 *       includes EP's altitude lapse rate). {@code extraLapseRateCPerBlock} is optional and 0 by
 *       default so EP's altitude term is never duplicated.</li>
 *   <li><b>Diurnal swing:</b> ClimateSync, using Earth Platform's own
 *       {@code EarthTemperature.coldSweatDiurnal} formula.</li>
 *   <li><b>Seasonal offset:</b> the single {@link SeasonBridge} (Serene Seasons calendar +
 *       Cold Sweat ranges or ClimateSync's own configurable curve), applied once.</li>
 *   <li><b>Dynamic weather delta:</b> Create: Atmospherics ({@code weatherDeltaC} without
 *       season), applied once here and not again in AW's Cold Sweat modifier (a narrow mixin
 *       zeroes only that term there).</li>
 *   <li><b>Pressure/humidity/base wind:</b> Project Atmosphere forecast curves built from
 *       {@link GeoClimateSample} at the single reference height {@link #PA_REFERENCE_Y} (a
 *       private region, never PA global state; this is a forecast, not a live simulation) or the
 *       ClimateSync fallback (Earth Platform geography + Create: Atmospherics native wind).</li>
 *   <li><b>Height profile, terrain/relief model:</b> ClimateSync, applied exactly once after
 *       the base wind.</li>
 *   <li><b>Cloud cover, precipitation, storm:</b> ClimateSync local estimate from pressure,
 *       humidity and wind; Simple Clouds / external control ownership is reported, never
 *       overridden.</li>
 * </ul>
 */
public final class AtmosphereEngine {
    /** Horizontal snapshot cell size in blocks. */
    private static final int CELL_SIZE = 32;
    /** Reference height at which the Project Atmosphere forecast is generated (no provider altitude factor). */
    public static final int PA_REFERENCE_Y = 64;
    /** Earth Platform sea level (blocks), used only for the coastal exposure term. */
    private static final int SEA_LEVEL_Y = 62;
    private static final int PA_GRID_STEP = 96;
    private static final int PA_GRID_RADIUS = 1;
    private static final float[] PA_SAMPLE_TICKS = {21000.0f, 6000.0f, 9000.0f, 12000.0f, 18000.0f};
    private static final int MAX_SNAPSHOT_ENTRIES = 8192;
    private static final int MAX_REGION_WIND_ENTRIES = 1024;
    private static final int NEIGHBOUR_BLEND_DISTANCE = 48;

    private record CellKey(String dimension, int cellX, int cellY, int cellZ) {
    }

    private record CachedSnapshot(AtmosphereSnapshot snapshot, String seasonStamp) {
    }

    private record WindKey(String dimension, int regionX, int regionZ, int regionSize) {
    }

    /**
     * Time-smoothed regional wind state. Smoothing uses elapsed game time, not the number of
     * {@code getSnapshot} calls: {@code alpha = 1 - exp(-dt / tauTicks)} where {@code dt} is the
     * game time since the previous evaluation. When the forecast target changes the transition
     * starts at that tick (previous state is kept as the starting point).
     */
    private static final class SmoothedWind {
        double targetX;
        double targetZ;
        double targetGust;
        double currentX;
        double currentZ;
        double currentGust;
        long lastEvaluationTick;
        boolean initialized;
    }

    /** Result of a spatial Cold Sweat temperature query; each sample comes from the cached snapshot. */
    public record SpatialTemperature(
            double averageC,
            int validSamples,
            int requestedSamples,
            long cacheHits,
            long computedSnapshots) {
    }

    /**
     * Diagnostic snapshot of the last wind computation on this thread. Recorded inside the real
     * wind path (never recomputed for diagnostics). Fields are read-only diagnostics; they never
     * influence the simulation.
     *
     * @param provider         "project_atmosphere" or "atmospherics_fallback"
     * @param providerAngleRad source wind angle in radians (the direction the wind blows towards,
     *                         standard math convention: 0 = +X/east)
     * @param providerAngleDeg source wind angle in degrees [0, 360)
     * @param providerSpeedMps source base speed before height/terrain factors (m/s)
     * @param providerX        source X component before height/terrain factors
     * @param providerZ        source Z component before height/terrain factors
     * @param heightFactor     applied height factor (0..1+)
     * @param terrainFactor    applied terrain factor (0.05..1.8)
     * @param finalX           final X component after all factors
     * @param finalZ           final Z component after all factors
     * @param finalSpeedMps    final horizontal speed (m/s)
     * @param finalGustMps     final gust speed (m/s)
     * @param heightAboveSurface blocks above local surface
     * @param toDeg            direction the wind blows TOWARDS, degrees [0, 360) (atan2(z, x))
     * @param fromDeg          compass bearing the wind comes FROM, degrees [0, 360)
     */
    public record WindDiag(
            String provider,
            double providerAngleRad,
            double providerAngleDeg,
            double providerSpeedMps,
            double providerX,
            double providerZ,
            double heightFactor,
            double terrainFactor,
            double finalX,
            double finalZ,
            double finalSpeedMps,
            double finalGustMps,
            double heightAboveSurface,
            double toDeg,
            double fromDeg) {
    }

    private static final ThreadLocal<WindDiag> LAST_WIND_DIAG = new ThreadLocal<>();

    /** @return the last wind diagnostic recorded on this thread, or {@code null} */
    public static WindDiag lastWindDiag() {
        return LAST_WIND_DIAG.get();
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
        if (SNAPSHOTS.size() >= MAX_SNAPSHOT_ENTRIES) {
            evictSnapshots(now);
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
     * Air temperature in Celsius at a block position from the single cached snapshot.
     *
     * @return temperature or {@code NaN} when the adapter is inactive/unavailable
     */
    public static double airTemperatureC(ServerLevel level, BlockPos pos) {
        AtmosphereSnapshot snapshot = getSnapshot(level, pos);
        return snapshot == null ? Double.NaN : snapshot.airTemperatureC();
    }

    /**
     * Spatial average of the unified air temperature over Cold Sweat's sample grid. Every point
     * is read through {@link #getSnapshot} so the cell cache absorbs the 49/16/9 samples (the
     * samples span only a few cells and no weather model is recomputed per sample).
     */
    public static SpatialTemperature averageAirTemperatureC(ServerLevel level, List<BlockPos> positions) {
        if (level == null || positions == null || positions.isEmpty()) {
            return new SpatialTemperature(Double.NaN, 0, 0, 0, 0);
        }
        long hitsBefore = SNAPSHOT_CACHE_HITS.get();
        long computedBefore = SNAPSHOTS_COMPUTED.get();
        double sum = 0.0;
        int valid = 0;
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            AtmosphereSnapshot snapshot = getSnapshot(level, pos);
            if (snapshot == null || !Double.isFinite(snapshot.airTemperatureC())) {
                continue;
            }
            sum += snapshot.airTemperatureC();
            valid++;
        }
        if (valid == 0) {
            return new SpatialTemperature(Double.NaN, 0, positions.size(),
                    SNAPSHOT_CACHE_HITS.get() - hitsBefore, SNAPSHOTS_COMPUTED.get() - computedBefore);
        }
        return new SpatialTemperature(sum / valid, valid, positions.size(),
                SNAPSHOT_CACHE_HITS.get() - hitsBefore, SNAPSHOTS_COMPUTED.get() - computedBefore);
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

    /**
     * Diurnal swing with an explicit precipitation flag (used by the Cold Sweat spatial
     * average, which keeps the canonical central wet/dry reference for every sample).
     */
    public static double diurnalDeltaC(Level level, double celsius, boolean wet) {
        if (level == null || !ClimateSyncConfig.diurnalEnabled() || !Double.isFinite(celsius)) {
            return 0.0;
        }
        return EarthPlatformBridge.diurnalDeltaC(celsius, level.getDayTime(), wet);
    }

    /**
     * Non-recursive temperature components used by the Create: Atmospherics
     * {@code BiomeClimate.airC} replacement: Earth Platform base + diurnal (+ season when
     * requested). Weather delta, heat field, rain and events are added by AW itself afterwards.
     */
    public static double airCWithoutWeather(Level level, double x, double y, double z, boolean withSeason) {
        BlockPos pos = BlockPos.containing(x, y, z);
        double celsius = baselineCelsius(level, pos);
        if (!Double.isFinite(celsius)) {
            return Double.NaN;
        }
        double diurnal = diurnalDeltaC(level, pos, celsius);
        double season = withSeason ? seasonalDeltaC(level, pos) : 0.0;
        return celsius + diurnal + season;
    }

    /** Seasonal offset in Celsius at a position from the single season provider; {@code 0} when unavailable. */
    public static double seasonalDeltaC(Level level, BlockPos pos) {
        if (level == null || pos == null || !ClimateSyncConfig.sereneSeasonsEnabled() || !CompatState.hasSereneSeasons()) {
            return 0.0;
        }
        try {
            return SeasonBridge.seasonalDeltaC(level, pos);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /** Seasonal offset for a level (shared spawn position); diagnostics/legacy callers. */
    public static double seasonalDeltaC(Level level) {
        if (level == null) {
            return 0.0;
        }
        return seasonalDeltaC(level, level.getSharedSpawnPos());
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
        double season = seasonalDeltaC(level, pos);
        double weatherDelta = CompatState.hasAtmospherics() && ClimateSyncConfig.atmosphericsEnabled()
                ? AtmosphericsBridge.weatherDeltaC(level, x, y, z)
                : 0.0;

        GeoClimateSample geo = EarthPlatformBridge.geoClimate(level, pos.getX(), pos.getY(), pos.getZ());
        double latitude = geo.latitude();
        double longitude = geo.longitude();
        double elevation = geo.terrainElevationMeters();
        int surfaceY = geo.surfaceY();
        if (surfaceY == Integer.MIN_VALUE) {
            double surface = EarthPlatformBridge.surfaceElevation(level, pos.getX(), pos.getZ());
            surfaceY = Double.isFinite(surface) && surface != 0.0 ? (int) Math.floor(surface) : pos.getY();
        }
        double heightAboveSurface = pos.getY() - surfaceY;

        String seasonCurveSource = "none";
        boolean seasonalTropical = false;
        if (CompatState.hasSereneSeasons() && ClimateSyncConfig.sereneSeasonsEnabled()) {
            try {
                seasonCurveSource = SeasonBridge.curveSource(level, pos);
                seasonalTropical = SeasonBridge.isTropical(level, pos);
            } catch (Throwable ignored) {
                seasonCurveSource = "none";
            }
        }

        WeatherSource weatherSource = WeatherSource.CLIMATESYNC_FALLBACK;
        WindSource windSource = WindSource.CLIMATESYNC_LOCAL;
        ProviderStatus weatherStatus = ProviderStatus.FALLBACK;
        ProviderStatus windStatus = ProviderStatus.FALLBACK;
        ProviderStatus status = ProviderStatus.FALLBACK;
        String fallbackReason = "";
        String providerDetail = "";
        double pressure = standardPressureHpa(y);
        double humidity = clamp(geo.typicalHumidity(), 0.0, 1.0);
        WindState wind = WindState.CALM;
        double windBaseSpeed = 0.0;
        double heightFactor = 1.0;
        double terrainFactor = 1.0;

        boolean paRequested = ClimateSyncConfig.useProjectAtmosphereWeather() || ClimateSyncConfig.useProjectAtmosphereWind();
        PaForecastResult pa = null;
        if (paRequested && CompatState.hasProjectAtmosphere()) {
            pa = sampleProjectAtmosphere(level, pos, now, seasonStamp, geo, celsius, diurnal, season);
        }

        if (ClimateSyncConfig.useProjectAtmosphereWeather()) {
            if (pa != null) {
                // Forecast curves generated at PA_REFERENCE_Y; convert pressure barometrically
                // to the sample height (no provider-side altitude factor is involved).
                double referencePressure = pa.referencePressureHpa();
                double refStandard = standardPressureHpa(PA_REFERENCE_Y);
                pressure = clamp(referencePressure * standardPressureHpa(y) / refStandard, 800.0, 1100.0);
                humidity = clamp(pa.relativeHumidity(), 0.0, 1.0);
                weatherSource = WeatherSource.PROJECT_ATMOSPHERE;
                weatherStatus = ProviderStatus.FORECAST;
                PA_FORECAST_HITS.incrementAndGet();
                providerDetail = "project_atmosphere_private_forecast_reference_y=" + PA_REFERENCE_Y;
            } else {
                FALLBACK_WEATHER_HITS.incrementAndGet();
                fallbackReason = CompatState.hasProjectAtmosphere()
                        ? "project_atmosphere_forecast_unavailable"
                        : "project_atmosphere_absent";
                weatherStatus = ProviderStatus.FALLBACK;
            }
        } else {
            FALLBACK_WEATHER_HITS.incrementAndGet();
            fallbackReason = "weather_provider_climatesync_fallback";
            weatherStatus = ProviderStatus.FALLBACK;
        }

        if (ClimateSyncConfig.useProjectAtmosphereWind()) {
            if (pa != null) {
                WindResult result = applyProjectAtmosphereWind(level, pos, pa, now, surfaceY, heightAboveSurface);
                wind = result.wind();
                windBaseSpeed = result.baseSpeed();
                heightFactor = result.heightFactor();
                terrainFactor = result.terrainFactor();
                windSource = WindSource.PROJECT_ATMOSPHERE;
                windStatus = ProviderStatus.FORECAST;
                WIND_PA_HITS.incrementAndGet();
            } else {
                WindResult result = fallbackWind(level, x, y, z, pos, surfaceY, heightAboveSurface);
                wind = result.wind();
                windBaseSpeed = result.baseSpeed();
                heightFactor = result.heightFactor();
                terrainFactor = result.terrainFactor();
                windSource = WindSource.CLIMATESYNC_LOCAL;
                windStatus = ProviderStatus.FALLBACK;
                WIND_LOCAL_HITS.incrementAndGet();
            }
        } else {
            WindResult result = fallbackWind(level, x, y, z, pos, surfaceY, heightAboveSurface);
            wind = result.wind();
            windBaseSpeed = result.baseSpeed();
            heightFactor = result.heightFactor();
            terrainFactor = result.terrainFactor();
            windSource = WindSource.CLIMATESYNC_LOCAL;
            windStatus = ProviderStatus.FALLBACK;
            WIND_LOCAL_HITS.incrementAndGet();
            if (fallbackReason.isEmpty()) {
                fallbackReason = "wind_provider_climatesync_local";
            }
        }

        if (weatherStatus == ProviderStatus.FORECAST || windStatus == ProviderStatus.FORECAST) {
            // PA supplies forecast pressure/humidity/wind only; cloud cover, precipitation and
            // storm intensity remain ClimateSync local estimates in cubic (PA's live simulation
            // is Overworld-only). A live simulation is never reported here.
            status = ProviderStatus.PARTIAL;
            if (fallbackReason.isEmpty()) {
                fallbackReason = "project_atmosphere_forecast_only_clouds_precipitation_local_fallback";
            }
        } else {
            status = ProviderStatus.FALLBACK;
        }

        String weatherOwner = resolveWeatherOwner(level);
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
                fallbackReason,
                weatherStatus,
                windStatus,
                weatherOwner,
                seasonCurveSource,
                seasonalTropical,
                geo.origin(),
                geo.confidence(),
                windBaseSpeed,
                heightFactor,
                terrainFactor,
                heightAboveSurface,
                surfaceY,
                providerDetail);
    }

    /**
     * Weather ownership in cubic. Project Atmosphere's cloud policy is Overworld-only, so in
     * cubic Simple Clouds owns weather when its generator is active (unless external weather
     * control is enabled and ClimateSync is configured to respect it); otherwise ClimateSync's
     * local estimate owns cloud cover/precipitation/storm.
     */
    private static String resolveWeatherOwner(ServerLevel level) {
        if (CompatState.hasSimpleClouds()) {
            try {
                SimpleCloudsBridge.Ownership ownership = SimpleCloudsBridge.ownership(level);
                if (ownership.externalWeatherControl()) {
                    return ClimateSyncConfig.respectSimpleCloudsExternalControl()
                            ? "external_weather_control" : "simpleclouds_or_dimension_default";
                }
                if (ownership.managerPresent() && !ownership.usesVanillaWeather() && ownership.cloudGeneratorActive()) {
                    return "simpleclouds";
                }
            } catch (Throwable ignored) {
                // keep the ClimateSync owner below
            }
        }
        return "climate_sync_cubic_local";
    }

    private static PaForecastResult sampleProjectAtmosphere(
            ServerLevel level, BlockPos pos, long now, String seasonStamp,
            GeoClimateSample centerGeo, double celsius, double diurnal, double season) {
        try {
            int regionSize = ClimateSyncConfig.weatherRegionSize();
            int regionX = Math.floorDiv(pos.getX(), regionSize);
            int regionZ = Math.floorDiv(pos.getZ(), regionSize);
            BlockPos center = new BlockPos(
                    regionX * regionSize + regionSize / 2,
                    PA_REFERENCE_Y,
                    regionZ * regionSize + regionSize / 2);
            List<PaSampleInput> inputs = new ArrayList<>();
            for (int gx = -PA_GRID_RADIUS; gx <= PA_GRID_RADIUS; gx++) {
                for (int gz = -PA_GRID_RADIUS; gz <= PA_GRID_RADIUS; gz++) {
                    BlockPos sp = new BlockPos(
                            center.getX() + gx * PA_GRID_STEP,
                            PA_REFERENCE_Y,
                            center.getZ() + gz * PA_GRID_STEP);
                    GeoClimateSample sampleGeo = gx == 0 && gz == 0 && centerGeo != null
                            ? centerGeo
                            : EarthPlatformBridge.geoClimate(level, sp.getX(), sp.getY(), sp.getZ());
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
                    inputs.add(new PaSampleInput(sp, week, sampleGeo, 1));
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

    private record WindResult(WindState wind, double baseSpeed, double heightFactor, double terrainFactor) {
    }

    private static WindResult applyProjectAtmosphereWind(
            ServerLevel level, BlockPos pos, PaForecastResult pa, long now,
            int surfaceY, double heightAboveSurface) {
        int regionSize = ClimateSyncConfig.weatherRegionSize();
        int regionX = Math.floorDiv(pos.getX(), regionSize);
        int regionZ = Math.floorDiv(pos.getZ(), regionSize);
        WindKey key = new WindKey(level.dimension().location().toString(), regionX, regionZ, regionSize);

        double speed = Math.max(0.0, pa.windBaseSpeedMps());
        double angle = pa.windAngleRadians();
        double targetX = Math.cos(angle) * speed;
        double targetZ = Math.sin(angle) * speed;
        double targetGust = Math.max(0.0, pa.windGustSpeedMps());

        if (REGION_WIND.size() >= MAX_REGION_WIND_ENTRIES) {
            evictRegionWind(now);
        }
        SmoothedWind smoothed = REGION_WIND.computeIfAbsent(key, ignored -> new SmoothedWind());
        double x;
        double z;
        double gust;
        synchronized (smoothed) {
            if (!smoothed.initialized) {
                smoothed.targetX = targetX;
                smoothed.targetZ = targetZ;
                smoothed.targetGust = targetGust;
                smoothed.currentX = targetX;
                smoothed.currentZ = targetZ;
                smoothed.currentGust = targetGust;
                smoothed.lastEvaluationTick = now;
                smoothed.initialized = true;
            } else {
                boolean targetChanged = Math.abs(targetX - smoothed.targetX) > 1e-6
                        || Math.abs(targetZ - smoothed.targetZ) > 1e-6
                        || Math.abs(targetGust - smoothed.targetGust) > 1e-4;
                long dt = now - smoothed.lastEvaluationTick;
                if (dt < 0) {
                    // Time went backwards (world reload): restart from the new forecast.
                    smoothed.currentX = targetX;
                    smoothed.currentZ = targetZ;
                    smoothed.currentGust = targetGust;
                    smoothed.lastEvaluationTick = now;
                } else if (targetChanged) {
                    // Start the transition at this tick from the previous state; the elapsed
                    // time belongs to the previous target and is not counted for the new one.
                    smoothed.lastEvaluationTick = now;
                } else if (dt > 0) {
                    int tau = ClimateSyncConfig.windSmoothingTimeTicks();
                    double alpha = tau <= 0 ? 1.0 : 1.0 - Math.exp(-(double) dt / (double) tau);
                    smoothed.currentX += (smoothed.targetX - smoothed.currentX) * alpha;
                    smoothed.currentZ += (smoothed.targetZ - smoothed.currentZ) * alpha;
                    smoothed.currentGust += (smoothed.targetGust - smoothed.currentGust) * alpha;
                    smoothed.lastEvaluationTick = now;
                }
                smoothed.targetX = targetX;
                smoothed.targetZ = targetZ;
                smoothed.targetGust = targetGust;
            }
            x = smoothed.currentX;
            z = smoothed.currentZ;
            gust = smoothed.currentGust;
        }

        // Blend across the border with a fresh neighbour region state only.
        int modX = Math.floorMod(pos.getX(), regionSize);
        int modZ = Math.floorMod(pos.getZ(), regionSize);
        int edgeX = Math.min(modX, regionSize - 1 - modX);
        int edgeZ = Math.min(modZ, regionSize - 1 - modZ);
        int edgeDistance = Math.min(edgeX, edgeZ);
        if (edgeDistance < NEIGHBOUR_BLEND_DISTANCE) {
            int neighbourX = regionX + (edgeX <= edgeZ ? (modX == edgeX ? -1 : 1) : 0);
            int neighbourZ = regionZ + (edgeX > edgeZ ? (modZ == edgeZ ? -1 : 1) : 0);
            WindKey neighbourKey = new WindKey(key.dimension(), neighbourX, neighbourZ, regionSize);
            SmoothedWind neighbour = REGION_WIND.get(neighbourKey);
            int windTtl = Math.max(1, ClimateSyncConfig.windCacheTtlTicks());
            if (neighbour != null) {
                double nx;
                double nz;
                double ng;
                boolean fresh;
                synchronized (neighbour) {
                    fresh = neighbour.initialized
                            && now >= neighbour.lastEvaluationTick
                            && now - neighbour.lastEvaluationTick <= Math.max(200L, windTtl * 4L);
                    nx = neighbour.currentX;
                    nz = neighbour.currentZ;
                    ng = neighbour.currentGust;
                }
                if (fresh) {
                    double weight = (NEIGHBOUR_BLEND_DISTANCE - edgeDistance) / (double) NEIGHBOUR_BLEND_DISTANCE * 0.5;
                    x = x * (1.0 - weight) + nx * weight;
                    z = z * (1.0 - weight) + nz * weight;
                    gust = gust * (1.0 - weight) + ng * weight;
                }
            }
        }

        double baseSpeed = Math.hypot(x, z);
        double height = heightFactor(heightAboveSurface);
        double terrain = terrainFactor(level, pos, x, z, surfaceY);
        x *= height * terrain;
        z *= height * terrain;
        gust *= height * terrain;

        double vertical = 0.0;
        if (CompatState.hasAtmospherics() && ClimateSyncConfig.atmosphericsEnabled()) {
            // Keep AW's unique vertical thermal component without its horizontal base wind.
            vertical = AtmosphericsBridge.nativeWind(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5).vertical();
        }
        WindState result = new WindState(x, z, vertical, Math.max(gust, Math.hypot(x, z)));
        recordWindDiag("project_atmosphere", angle, speed, Math.cos(angle) * speed, Math.sin(angle) * speed,
                height, terrain, result, heightAboveSurface);
        return new WindResult(result, baseSpeed, height, terrain);
    }

    private static WindResult fallbackWind(
            ServerLevel level, double x, double y, double z, BlockPos pos,
            int surfaceY, double heightAboveSurface) {
        if (!CompatState.hasAtmospherics() || !ClimateSyncConfig.atmosphericsEnabled()) {
            return new WindResult(WindState.CALM, 0.0, 1.0, 1.0);
        }
        // Create: Atmospherics' own wind field is the single fallback base; its altitude
        // profile and thermals are already included, so no second height profile is applied
        // here, only the terrain/relief model.
        WindState nativeWind = AtmosphericsBridge.nativeWind(level, x, y, z);
        double terrain = terrainFactor(level, pos, nativeWind.x(), nativeWind.z(), surfaceY);
        WindState result = new WindState(
                nativeWind.x() * terrain,
                nativeWind.z() * terrain,
                nativeWind.vertical(),
                Math.max(nativeWind.gustSpeed() * terrain, nativeWind.speed() * terrain));
        double nativeAngle = Math.atan2(nativeWind.z(), nativeWind.x());
        recordWindDiag("atmospherics_fallback", nativeAngle, nativeWind.speed(),
                nativeWind.x(), nativeWind.z(), 1.0, terrain, result, heightAboveSurface);
        return new WindResult(result, nativeWind.speed(), 1.0, terrain);
    }

    /** Records the wind diagnostic for the current thread (read-only; never affects simulation). */
    private static void recordWindDiag(
            String provider, double providerAngleRad, double providerSpeedMps,
            double providerX, double providerZ,
            double height, double terrain, WindState result, double heightAboveSurface) {
        double toDeg = Math.toDegrees(Math.atan2(result.z(), result.x())) % 360.0;
        if (toDeg < 0.0) {
            toDeg += 360.0;
        }
        double fromDeg = result.bearingDegrees();
        double providerAngleDeg = Math.toDegrees(providerAngleRad) % 360.0;
        if (providerAngleDeg < 0.0) {
            providerAngleDeg += 360.0;
        }
        LAST_WIND_DIAG.set(new WindDiag(
                provider, providerAngleRad, providerAngleDeg, providerSpeedMps,
                providerX, providerZ, height, terrain,
                result.x(), result.z(), result.speed(), result.gustSpeed(),
                heightAboveSurface, toDeg, fromDeg));
    }

    /**
     * Single ClimateSync height profile, expressed in height above the local surface:
     * {@code surfaceFraction + (1 - surfaceFraction) * transition(clamp(h / heightScaleBlocks, 0, 1))}.
     */
    private static double heightFactor(double heightAboveSurface) {
        if (!ClimateSyncConfig.windProfileEnabled()) {
            return 1.0;
        }
        double surface = clamp(ClimateSyncConfig.windSurfaceFraction(), 0.0, 1.0);
        double scale = Math.max(1, ClimateSyncConfig.windHeightScaleBlocks());
        double t = clamp(heightAboveSurface / scale, 0.0, 1.0);
        double shape;
        String transition = ClimateSyncConfig.windProfileTransition();
        if ("linear".equalsIgnoreCase(transition)) {
            shape = t;
        } else if ("logarithmic".equalsIgnoreCase(transition)) {
            shape = Math.log1p(9.0 * t) / Math.log(10.0);
        } else {
            shape = t * t * (3.0 - 2.0 * t);
        }
        return surface + (1.0 - surface) * shape;
    }

    /**
     * Local terrain/relief wind model. Keeps the original sky-exposure fallback and adds a
     * smooth, non-CFD relief model sampled upwind/crosswind:
     * <ul>
     *   <li>mountain barrier: terrain higher upwind shelters the position;</li>
     *   <li>valley channeling: local depression relative to crosswind terrain speeds the flow up;</li>
     *   <li>open elevated terrain (hill/ridge) exposure;</li>
     *   <li>coastal/water exposure near Earth Platform sea level (62);</li>
     *   <li>canopy/obstructed sky shelter from roughness.</li>
     * </ul>
     * All terms are ratios clamped to {@code 0..1} sampled over {@code reliefSampleDistance}
     * blocks, so neighbouring cells transition smoothly.
     */
    private static double terrainFactor(ServerLevel level, BlockPos pos, double dirX, double dirZ, int surfaceY) {
        if (!ClimateSyncConfig.windTerrainEnabled()) {
            return 1.0;
        }
        boolean exposed = true;
        boolean loaded = false;
        try {
            loaded = level.hasChunkAt(pos);
            if (loaded) {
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
            factor = 1.0 - ClimateSyncConfig.windShelterStrength()
                    - ClimateSyncConfig.windCanopyShelterStrength() * roughness;
        }
        // Rough terrain slightly increases surface turbulence losses.
        factor *= 1.0 - 0.15 * roughness;

        int localSurface = surfaceY;
        if (localSurface == Integer.MIN_VALUE) {
            localSurface = columnSurfaceY(level, pos.getX(), pos.getZ(), pos.getY());
        }
        if (localSurface != Integer.MIN_VALUE) {
            double directionLength = Math.hypot(dirX, dirZ);
            if (directionLength > 1e-6) {
                double dx = dirX / directionLength;
                double dz = dirZ / directionLength;
                int distance = Math.max(16, ClimateSyncConfig.windReliefSampleDistance());
                int near = distance / 2;

                int upNear = columnSurfaceY(level, pos.getX() + (int) Math.round(dx * near),
                        pos.getZ() + (int) Math.round(dz * near), pos.getY());
                int upFar = columnSurfaceY(level, pos.getX() + (int) Math.round(dx * distance),
                        pos.getZ() + (int) Math.round(dz * distance), pos.getY());
                double barrier = 0.0;
                if (upNear != Integer.MIN_VALUE) {
                    barrier = Math.max(barrier, clamp((upNear - localSurface) / (double) near, 0.0, 1.0));
                }
                if (upFar != Integer.MIN_VALUE) {
                    barrier = Math.max(barrier, clamp((upFar - localSurface) / (double) distance, 0.0, 1.0));
                }
                if (barrier > 0.0) {
                    factor *= 1.0 - ClimateSyncConfig.windReliefBarrierStrength() * barrier;
                }

                // Crosswind samples for valley/hill terms.
                int left = columnSurfaceY(level, pos.getX() + (int) Math.round(-dz * near),
                        pos.getZ() + (int) Math.round(dx * near), pos.getY());
                int right = columnSurfaceY(level, pos.getX() + (int) Math.round(dz * near),
                        pos.getZ() + (int) Math.round(-dx * near), pos.getY());
                if (left != Integer.MIN_VALUE && right != Integer.MIN_VALUE) {
                    double crossAverage = (left + right) * 0.5;
                    double valley = clamp((crossAverage - localSurface) / (double) near, 0.0, 1.0);
                    if (valley > 0.0) {
                        factor *= 1.0 + ClimateSyncConfig.windValleyChannelingStrength() * valley;
                    }
                    double surround = crossAverage;
                    if (upFar != Integer.MIN_VALUE) {
                        surround = (surround + upFar) * 0.5;
                    }
                    double hill = clamp((localSurface - surround) / (double) distance, 0.0, 1.0);
                    if (hill > 0.0) {
                        factor *= 1.0 + ClimateSyncConfig.windHillExposureStrength() * hill;
                    }
                }
            }
            // Coastal / open water exposure near sea level.
            double coastalT = clamp((SEA_LEVEL_Y + 6 - localSurface) / 6.0, 0.0, 1.0);
            if (coastalT > 0.0) {
                factor *= 1.0 + ClimateSyncConfig.windCoastalStrength() * coastalT;
            }
        }
        return clamp(factor, 0.05, 1.8);
    }

    private static int columnSurfaceY(ServerLevel level, int x, int z, int referenceY) {
        int surface = EarthPlatformBridge.surfaceBlockY(level, x, referenceY, z);
        if (surface != Integer.MIN_VALUE) {
            return surface;
        }
        try {
            BlockPos column = new BlockPos(x, 0, z);
            if (level.hasChunkAt(column)) {
                return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
            }
        } catch (Throwable ignored) {
            // unavailable column
        }
        return Integer.MIN_VALUE;
    }

    private static double standardPressureHpa(double y) {
        double h = Math.max(-500.0, Math.min(20000.0, y));
        double p = 1013.25 * Math.pow(1.0 - 0.0065 * h / 288.15, 5.255932362359814);
        return Double.isFinite(p) ? clamp(p, 800.0, 1100.0) : 1013.25;
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }

    /** Size-bounded eviction: expired entries first, then the oldest snapshots. */
    private static void evictSnapshots(long now) {
        int ttl = Math.max(1, Math.min(
                ClimateSyncConfig.weatherCacheTtlTicks(),
                ClimateSyncConfig.windCacheTtlTicks()));
        long maxAge = Math.max(200L, ttl * 8L);
        SNAPSHOTS.entrySet().removeIf(entry -> {
            AtmosphereSnapshot snapshot = entry.getValue().snapshot();
            return now >= snapshot.sampledGameTick() && now - snapshot.sampledGameTick() > maxAge;
        });
        if (SNAPSHOTS.size() < MAX_SNAPSHOT_ENTRIES) {
            return;
        }
        List<Map.Entry<CellKey, CachedSnapshot>> entries = new ArrayList<>(SNAPSHOTS.entrySet());
        entries.sort(Comparator.comparingLong(e -> e.getValue().snapshot().sampledGameTick()));
        int toRemove = Math.max(1, entries.size() / 10);
        for (int i = 0; i < toRemove && i < entries.size(); i++) {
            SNAPSHOTS.remove(entries.get(i).getKey(), entries.get(i).getValue());
        }
    }

    /** Size-bounded eviction for regional wind smoothing states. */
    private static void evictRegionWind(long now) {
        if (REGION_WIND.size() < MAX_REGION_WIND_ENTRIES) {
            return;
        }
        int ttl = Math.max(1, ClimateSyncConfig.windCacheTtlTicks());
        long maxAge = Math.max(1200L, ttl * 40L);
        REGION_WIND.entrySet().removeIf(entry -> {
            SmoothedWind state = entry.getValue();
            synchronized (state) {
                return now >= state.lastEvaluationTick && now - state.lastEvaluationTick > maxAge;
            }
        });
        if (REGION_WIND.size() < MAX_REGION_WIND_ENTRIES) {
            return;
        }
        List<Map.Entry<WindKey, SmoothedWind>> entries = new ArrayList<>(REGION_WIND.entrySet());
        entries.sort(Comparator.comparingLong(e -> {
            synchronized (e.getValue()) {
                return e.getValue().lastEvaluationTick;
            }
        }));
        int toRemove = Math.max(1, entries.size() / 10);
        for (int i = 0; i < toRemove && i < entries.size(); i++) {
            REGION_WIND.remove(entries.get(i).getKey(), entries.get(i).getValue());
        }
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

    /** Drops one region's wind smoothing state (used when a region forecast is rebuilt). */
    public static void invalidateRegionWind(String dimension, int regionX, int regionZ, int regionSize) {
        if (dimension == null) {
            return;
        }
        REGION_WIND.remove(new WindKey(dimension, regionX, regionZ, regionSize));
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

    /** @return number of cached snapshots (diagnostics) */
    public static int cachedSnapshotCount() {
        return SNAPSHOTS.size();
    }

    /** @return number of regional wind smoothing states (diagnostics) */
    public static int cachedRegionWindCount() {
        return REGION_WIND.size();
    }
}
