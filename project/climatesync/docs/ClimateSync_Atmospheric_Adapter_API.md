# ClimateSync — атмосферный адаптер: API и архитектура

Документ описывает реализованный атмосферный адаптер ClimateSync для `earthplatform:cubic`
(MC 1.21.1 / NeoForge 21.1.269 / Java 21). Все сторонние моды опциональны: их классы
достигаются только из bridge-классов, которые загружаются после `CompatState.has*()`.
Runtime-совместимость не проверялась в игре (запуск игры в рамках задачи запрещён).

## 1. Поток данных

```text
сервер (earthplatform:cubic, ServerLevel)
  ├─ EP: geography(lat, lon, elevation) + CHELSA celsius (уже с высотной поправкой EP)
  ├─ EP: coldSweatDiurnal (та же формула, что у Cold Sweat / AW) → diurnalDeltaC
  ├─ SeasonBridge: SS-календарь + кривая (cold_sweat | climatesync) → seasonalDeltaC (один раз)
  ├─ AW: weatherDeltaC(level,x,y,z,false) → weatherTemperatureDeltaC (один раз, внутри snapshot)
  ├─ PA forecast (приватный ForecastRegion на биомно-независимых генераторах PA):
  │     pressureHpa (на опорной высоте 64), relativeHumidity
  │     (недельные кривые влажности и базового ветра ClimateSync строит из GeoClimateSample EP)
  ├─ GeoClimateSample EP: lat/lon, CHELSA mean/precip/koppen, оценки влажности и ветра
  └─ fallback ClimateSync: cloudCover, precipitationIntensity/Type, stormIntensity
        ↓
  AtmosphereEngine.getSnapshot(level, pos)  — кеш по ячейкам 32×32×32, TTL min(weather, wind)
        ↓
  AtmosphereSnapshot (SI-единицы, immutable, NaN/Inf-safe)
        ├─→ AtmosphereSyncServer → AtmosphereSyncPayload → клиент (ClientAtmosphereCache)
        ├─→ WindsSimSimulationSampleMixin / SampleWindToMixin (AW wind + WindSample.temperatureC)
        ├─→ ClimateSyncTempModifier (CS WORLD, абсолютная внешняя температура)
        ├─→ TwistermillBridge (ветер Twistermill в cubic)
        └─→ диагностика AtmosphereDiagnostics (по флагам категорий)
```

Клиент не обращается к серверному Earth Platform API: он получает снапшоты по сети
(`climatesync:atmosphere_sync`) и хранит их в `ClientAtmosphereCache`.

## 2. Ядро (`com.climatesync.atmosphere`)

| Класс | Назначение |
|---|---|
| `AtmosphereSnapshot` | record: `dimension`, `samplePosition`, `sampledGameTick`, `latitude`, `longitude`, `elevationMeters`, `baselineTemperatureC`, `seasonalDeltaC`, `diurnalDeltaC`, `weatherTemperatureDeltaC`, `airTemperatureC`, `relativeHumidity` (0..1), `pressureHpa`, `windX`, `windZ`, `windVertical`, `windGustSpeed`, `cloudCover` (0..1), `precipitationIntensity` (0..1), `precipitationType`, `stormIntensity` (0..1), `providerStatus`, `weatherSource`, `windSource`, `fallbackReason`, `weatherStatus`, `windStatus`, `weatherOwner`, `seasonCurveSource`, `seasonalTropical`, `geoOrigin`, `geoConfidence`, `windBaseSpeedMps`, `windHeightFactor`, `windTerrainFactor`, `heightAboveSurface`, `surfaceY`, `providerDetail`. Нормализует NaN/Inf и диапазоны. `airTemperatureC` — физическая температура воздуха, **без wind chill**. |
| `WindState` | record `(x, z, vertical, gustSpeed)` м/с; `CALM`, `speed()`, `directionRadians()`, `bearingDegrees()`, `isCalm()`, `scaledHorizontal()`, `fromSpeedAngle()`. |
| `GeoClimateSample` | record: `latitude`, `longitude`, `terrainElevationMeters`, `surfaceY`, `chelsaMeanTemperatureC`, `chelsaPrecipitationMm`, `koppen`, `typicalHumidity`, `typicalWindSpeedMps`, `prevailingWindAngleRad`, `origin`, `confidence`. Разделяет климатическую норму и текущую погоду; `hasChelsaNormal()`. |
| `PrecipitationType` | `NONE, RAIN, SNOW, SLEET, HAIL, UNKNOWN`. |
| `ProviderStatus` | `LIVE, FORECAST, PARTIAL, FALLBACK, UNSUPPORTED, DISABLED, ERROR`. `LIVE` — полноценная текущая симуляция (в cubic для PA 0.9.1.2 недостижима); `FORECAST` — прогноз без живой симуляции; `PARTIAL` — часть параметров PA, остальное fallback; `FALLBACK` — провайдер недоступен/выключен; `UNSUPPORTED` — интеграция невозможна в установленной версии. |
| `WeatherSource` | `PROJECT_ATMOSPHERE, CLIMATESYNC_FALLBACK`. |
| `WindSource` | `PROJECT_ATMOSPHERE, CLIMATESYNC_LOCAL`. |
| `PaSampleInput` / `PaForecastResult` | вход/выход PA-прогноза без зависимости от классов PA; `PaForecastResult` — давление на опорной высоте `AtmosphereEngine.PA_REFERENCE_Y = 64`. |
| `AtmosphereEngine` | **единственный владелец** расчёта атмосферной температуры и базового ветра в cubic: `isActive`, `getSnapshot`, `getWindState`, `airTemperatureC`, `averageAirTemperatureC`, `baselineCelsius`, `precipitationFlag`, `diurnalDeltaC`, `airCWithoutWeather`, `seasonalDeltaC`, `seasonStamp`, `clearAll`, `invalidateDimension`, `invalidateSnapshots`, `invalidateRegionWind`, счётчики (`snapshotsComputed`, `snapshotCacheHits`, `paForecastHits`, `fallbackWeatherHits`, `windPaHits`, `windLocalHits`, `cachedSnapshotCount`, `cachedRegionWindCount`). Кеш: ключ `(dimension, cellX, cellY, cellZ)`, TTL `min(weather.cacheTtlTicks, wind.cacheTtlTicks)`, инвалидация по смене сезона; eviction по возрасту и oldest-10% при достижении лимита (не `clear()`); ссылки на `Level`/чанки/сущности не удерживаются. |

### Ветер

- Единый порядок: **базовый региональный вектор** (PA `windWeek` из `GeoClimateSample` или
  fallback AW native) → **временное сглаживание** → **один высотный профиль**
  (`heightFactor(heightAboveSurface)`) → **рельефная/локальная поправка** (`terrainFactor`) →
  `WindState` → потребители. Второго независимого height profile нет.
- Отсчёт высоты: `heightAboveSurface = y - surfaceY` (`surfaceY` — EP `depthBelowSurface` /
  `level.getHeight(MOTION_BLOCKING_NO_LEAVES)`), НЕ абсолютный Y. Высота над уровнем моря
  (`SEA_LEVEL_Y = 62`) используется только в прибрежном термина.
- Высотный профиль: `surfaceFraction + (1 - surfaceFraction) * transition(clamp(h / heightScaleBlocks, 0, 1))`,
  переход `smoothstep` / `linear` / `logarithmic` (`wind.profile.*`).
- Рельеф/локальная модель (`wind.terrain.*`): барьер по ветру, долина (crosswind), холм/возвышенность,
  побережье, canopy shelter, sky-exposure/roughness как fallback; плавные clamp-переходы, без CFD,
  чанки не загружаются (`hasChunkAt`).
- Сглаживание зависит от прошедшего игрового времени: `alpha = 1 - exp(-dt / tau)`,
  `tau = wind.smoothingTimeTicks` (0 — мгновенно); при смене target начинается переход,
  соседний регион блендится только при свежести.
- Вертикальная составляющая (термики AW) сохраняется из оригинала `WindSample`.

## 3. Провайдеры и bridge-классы (`com.climatesync.compat`)

| Класс | Зависимость | Что делает |
|---|---|---|
| `EarthPlatformBridge` | EP | `hasEarth`, `celsius`, `diurnalDeltaC`, `geography(level,x,z)`, `geoClimate(level,x,y,z)` → `GeoClimateSample` (CHELSA `climateIfLoaded` или документированная географическая оценка с `origin`/`confidence`), `surfaceBlockY`, `surfaceElevation`. |
| `SeasonBridge` | SS | `info(level)` → `SeasonInfo(season, subSeason, tropicalSeason, day, durations, whitelisted, tropical)`, `seasonalDeltaC`, `curveSource`, `stamp`. Календарь SS отделён от температурной кривой (`cold_sweat` / `climatesync` / `auto`). |
| `ColdSweatSeasonBridge` | CS+SS | `seasonOffsetC(level)` — формула `SereneSeasonsTempModifier` CS, whitelist SS; `isAvailable()`. |
| `ProjectAtmosphereBridge` | PA | `sample(...)` — приватный `ForecastRegion` на биомно-независимом `PressureGenerator` (опорная высота 64) + собственные `humidityWeek`/`windWeek` из `GeoClimateSample`; `ForecastRegion.aggregate`; eviction кеша. |
| `AtmosphericsBridge` | AW | `weatherDeltaC(level,x,y,z)` (`withSeason=false`), `biomePrecipitation`, `nativeWind` (с `WindBypassContext`). |
| `TwistermillBridge` | Twistermill | `sample(ServerLevel, BlockPos, Vec3)` → `WindSample` из `AtmosphereEngine.getWindState` в cubic; преобразование единиц как у `AtmosphereWindProvider.fromRawWind`; `cubicSamples()`/`originalFallbacks()`. |
| `SimpleCloudsBridge` | SC | read-only `ownership(level)` и `capabilities()` через рефлексию API; `setExternalWeatherControl` не вызывается; внутренние методы SC не вызываются. |
| `WindBypassContext` | — | ThreadLocal-гард реентрантности для fallback-ветра AW. |
| `WindChillContext` | — | ThreadLocal-область подавления wind chill в AW `ClimateTempModifier` (сессия 10). |
| `DiurnalSyncContext` / `DiurnalReference` | — | центральный wet для диурнальной поправки (сессия 8). |

## 4. Mixin hooks

| Mixin | Target | Инжектор | Descriptor / поведение |
|---|---|---|---|
| `WindsSimSimulationMixin` | `WindsSim$Simulation` | `@WrapOperation` ×2 | `SeaLevel.altitude(Level,D)D` → 64.0; `BiomeClimate.airC(DD)D` → `ClimateSyncHooks.airC` |
| `WindsSimSimulationSampleWindMixin` | `WindsSim$Simulation` | `@Inject HEAD` | `sampleWind(Level,DDD)Lorg/joml/Vector3d;` → ноль при `WindChillContext` |
| `WindsSimSimulationSampleMixin` | `WindsSim$Simulation` | `@WrapMethod` | `sample(Level,DDD)Lcom/enzonic/aeronauticswinds/wind/WindSample;` → горизонтальный ветер из `WindState`, `temperatureC` = `airTemperatureC`; pressure/weather/intensity/extra/vertical из оригинала |
| `WindsSimSimulationSampleWindToMixin` | `WindsSim$Simulation` | `@Inject TAIL` | `sampleWindTo(Level,DDDLorg/joml/Vector3d;)V` → x/z из `WindState`, y из оригинала |
| `ClimateTempModifierMixin` | `aeronauticswinds` `ClimateTempModifier` | `@WrapMethod` + `@WrapOperation` | `calculate(...)` → `WindChillContext` на время вызова (WORLD, сервер, cubic); `climate(...)` → `WindsSim$Simulation.weatherDeltaC` обнуляется в cubic (погода уже в snapshot) |
| `BiomeTempModifierMixin` | CS `BiomeTempModifier` | `@WrapMethod` | `calculate(...)` → identity при активном `ClimateSyncTempModifier`; иначе `DiurnalSyncContext` |
| `EarthTemperatureMixin` | EP `EarthTemperature` | `@ModifyVariable HEAD` | `coldSweatDiurnal(DJZ)D` → `DiurnalSyncContext.effectiveWet(wet)` |
| `SereneSeasonsTempModifierMixin` | CS `SereneSeasonsTempModifier` | `@WrapMethod` | `calculate(...)` → identity при активном `ClimateSyncTempModifier` (сезон уже в единой модели) |
| `EntityClimateTempModifierMixin` | CS `EntityClimateTempModifier` | `@WrapOperation` | `calculate(...)` на `WorldHelper.getRoughTemperatureAt(Level,BlockPos,int)D` → единая температура CS при `ADVANCED_ENTITY_TEMPERATURE = false` (WORLD, сервер, cubic) |
| `TwistermillAtmosphereWindProviderMixin` | Twistermill `AtmosphereWindProvider` | `@WrapMethod` | `sample(Level,BlockPos,Vec3)Lcom/proventure/twistermill/weather/WindSample;` → `WindState` ClimateSync в cubic; оригинал (PA backend) в Overworld |

Все mixin-классы сторонних модов помечены `@Pseudo`. Счётчики срабатывания хуков:
`ClimateSyncHooks` (`airCServerReplaced/Original`, `altitudeServerReplaced/Original`,
`sampleWindServerReplaced/Original`, `sampleTemperatureServerReplaced/Original`,
`windToServerReplaced/Original`, `weatherDeltaSuppressed`, клиентские счётчики).

## 5. Cold Sweat

- `com.climatesync.compat.coldsweat.ClimateSyncTempModifier` — `TempModifier` для `WORLD`
  (`tickRate(20)`), регистрируется `ColdSweatModifierRegistration` на
  `DefaultTempModifiersEvent` с приоритетом `LOWEST` (после CS `HIGHEST` и AW `NORMAL`),
  `Placement.FIRST.noDuplicates(Matcher.SAME_CLASS)`.
- В `cubic` (сервер, `ADVANCED_ENTITY_TEMPERATURE` или сущность без climate data, конфиг
  включён): 49/16/9-точечная сетка `WorldHelper.getPositionGrid(entPos, samples, 10)`,
  **абсолютная** внешняя температура из `AtmosphereEngine.getSnapshot` (единая модель: EP-база +
  диурнал + сезон + погода), центральный wet через `DiurnalReference`, datapack-оверрайды
  `BiomeTempModifier.getStructureTemp`, `ConfigSettings.DIMENSION_TEMPS/OFFSETS`,
  `BIOME_TEMPS`/`BIOME_OFFSETS`, `isDisabled()`, `hasCeiling()` → `getPositionCube`.
  Возвращает `t -> absolute` (или `t -> t + external`) в MC-единицах (1 MC = 25 °C).
- Режим `ADVANCED_ENTITY_TEMPERATURE = false` покрыт `EntityClimateTempModifierMixin`
  (9 сэмплов через `computeExternal(ServerLevel, BlockPos)`).
- Weather delta / greenhouse / fluid остаются в AW `ClimateTempModifier` (единственный
  владелец); его `weatherDeltaC` в cubic обнулён узко, wind chill обнулён (`WindChillContext`),
  поэтому физическая `airTemperatureC` wind chill не содержит. `BiomeTempModifier` и
  `SereneSeasonsTempModifier` в этом режиме возвращают identity.
- `ElevationTempModifier` (datapack depth regions), `Shade`, `CaveBiome`, `Block`,
  `Entities`, `Water`, `sublevel_blocks`, `Acclimation`, `InventoryItems`, Curios, одежда,
  тело/`CORE`/`BASE`/`RATE`, HUD, термометр, datapack, altitude bands `coldsweat_altitude` —
  без изменений.

## 6. Синхронизация сервер → клиент

| Класс | Роль |
|---|---|
| `AtmosphereSyncPayload` | `CustomPacketPayload` (`climatesync:atmosphere_sync`), `StreamCodec<FriendlyByteBuf, …>`; кодирует все поля снапшота, включая `weatherStatus`/`windStatus`/`weatherOwner`/`seasonCurveSource`/`seasonalTropical`/`geoOrigin`/`geoConfidence`/`windBaseSpeedMps`/`windHeightFactor`/`windTerrainFactor`/`heightAboveSurface`/`surfaceY`/`providerDetail` |
| `AtmosphereSync` | `RegisterPayloadHandlersEvent` (mod bus), `playToClient` |
| `AtmosphereSyncServer` | `ServerTickEvent.Post`: каждые `sync.intervalTicks` отправляет снапшот каждому игроку в активном cubic; `ServerStoppedEvent` → `clearAll()` |
| `ClientAtmosphereCache` | кеш последнего снапшота по измерению, `placeholder` (`ProviderStatus.UNSUPPORTED`) для диагностики |
| `ClientAtmosphereEvents` | `ClientPlayerNetworkEvent.LoggingOut` → очистка кеша |

## 7. Конфигурация (`climatesync-common.toml`)

- `integration.enabled`, `integration.earthPlatform`, `integration.sereneSeasons`,
  `integration.projectAtmosphere`, `integration.atmospherics`, `integration.coldSweat`,
  `integration.simpleClouds`, `integration.twistermill`.
- `weather.provider` (`project_atmosphere` | `climatesync_fallback`),
  `weather.cacheTtlTicks` (40), `weather.regionSize` (256).
- `wind.provider` (`project_atmosphere` | `climatesync_local`), `wind.cacheTtlTicks` (20),
  `wind.profile.enabled/surfaceFraction/heightScaleBlocks/transition`,
  `wind.smoothingTimeTicks` (100),
  `wind.terrain.enabled/roughness/exposureStrength/shelterStrength/reliefBarrierStrength/valleyChannelingStrength/hillExposureStrength/coastalStrength/canopyShelterStrength/reliefSampleDistance`.
- `temperature.extraLapseRateCPerBlock` (0.0), `temperature.seasonSource` (`serene_seasons` | `disabled`),
  `temperature.seasonCurve` (`auto` | `cold_sweat` | `climatesync`),
  `temperature.seasonal.fallbackAmplitudeC` (0.0), `temperature.seasonal.tropicalScale` (0.0),
  `temperature.diurnal.enabled`.
- `cold_sweat.useClimateSyncWorldTemperature` (true).
- `simpleclouds.respectExternalWeatherControl` (true).
- `sync.enabled`, `sync.intervalTicks` (20).
- `diagnostics.enabled` (false), `diagnostics.intervalTicks` (200),
  `diagnostics.categories.providers/geoclimate/season/weather/wind/coldsweat/atmospherics/simpleclouds/fallback`.

## 8. Диагностика

`AtmosphereDiagnostics.log(level, player)` вызывается из `ClimateDiagnostics.onServerTick`
только при `diagnostics.enabled=true` и выводит одну строку `[ClimateSync][diag]` с секциями по
включённым категориям: версии/статус провайдеров, география/база (`geoOrigin`, `confidence`,
`surfaceY`, `heightAboveSurface`), сезон (`curve`, `tropical`), погода (`weatherStatus`,
`weatherOwner`, `providerDetail`), ветер (`provider`, `baseSpeedMps`, `heightFactor`,
`terrainFactor`, `cacheAgeTicks`), Cold Sweat (`worldTraitC`, `rawWorldC`, `modifiers`),
счётчики AW-хуков (`weatherDeltaSuppressed`), Simple Clouds (`ownership` + `capabilities`),
fallback-причина и счётчики Twistermill. Расчёты не изменяются; диагностика выключена по умолчанию.

## 9. Ограничения установленных версий

- **Project Atmosphere 0.9.1.2**: живая симуляция и глобальные реестры PA — только Overworld
  и без измерения в ключе региона; публичного API записи нет; `HumidityGenerator`/`WindGenerator`
  требуют ванильный биом. ClimateSync использует биомно-независимый `PressureGenerator` и
  собственные кривые из географии EP; осадки/облачность/шторм оцениваются fallback-моделью,
  статус `FORECAST`/`PARTIAL`, причина
  `project_atmosphere_forecast_only_clouds_precipitation_local_fallback`.
- **Create: Twistermill 1.21.1-0.2.0-beta.5**: встроенный PA-backend в Overworld; в `cubic`
  возвращает `unsupported-dimension`. Реализован узкий `@Pseudo` Mixin bridge к
  `AtmosphereWindProvider#sample` (ветер ClimateSync, преобразование как у `fromRawWind`);
  `stormTarget`/`stormMultiplier` в cubic остаются нейтральными (нет живой симуляции штормов PA).
  Weather2 не добавляется, отдельная ветровая система не создаётся.
- **Simple Clouds 0.7.3+1.21.1**: API 1.4 не имеет сеттеров локальной интенсивности осадков/
  облачности по позиции, поэтому `SimpleCloudsWeatherAdapter` для cubic невозможен через публичный
  API. ClimateSync не вызывает `setExternalWeatherControl` и не управляет облаками/осадками;
  только диагностика владельца и явный `weatherOwner` в снапшоте.
- **Serene Seasons 10.1.0.9**: API не даёт полушария — поддержка противоположных сезонов
  полушарий не заявляется; тропики масштабируются конфигурацией.
- Runtime-совместимость не проверялась в игре (сборка и статический аудит).
