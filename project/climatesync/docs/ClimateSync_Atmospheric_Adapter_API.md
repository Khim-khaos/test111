# ClimateSync — атмосферный адаптер: API и архитектура

Документ описывает реализованный атмосферный адаптер ClimateSync для `earthplatform:cubic`
(MC 1.21.1 / NeoForge 21.1.269 / Java 21). Все сторонние моды опциональны: их классы
достигаются только из bridge-классов, которые загружаются после `CompatState.has*()`.

## 1. Поток данных

```text
сервер (earthplatform:cubic, ServerLevel)
  ├─ EP: geography(lat, lon, elevation) + CHELSA celsius (уже с высотной поправкой EP)
  ├─ EP: coldSweatDiurnal (та же формула, что у Cold Sweat / AW) → diurnalDeltaC
  ├─ Serene Seasons: ColdSweatSeasonBridge.seasonOffsetC → seasonalDeltaC (один календарь)
  ├─ AW: weatherDeltaC(level,x,y,z,false) → weatherTemperatureDeltaC (heat/rain/extreme/events)
  ├─ PA forecast (приватный ForecastRegion на публичных генераторах PA):
  │     pressureHpa, relativeHumidity, wind base/gust
  │     (температурная неделя строится из EP, без ванильного биома и второго lapse rate)
  └─ fallback ClimateSync: cloudCover, precipitationIntensity/Type, stormIntensity
        ↓
  AtmosphereEngine.getSnapshot(level, pos)  — кеш по ячейкам 32×32×32, TTL weather.cacheTtlTicks
        ↓
  AtmosphereSnapshot (SI-единицы, immutable, NaN/Inf-safe)
        ├─→ AtmosphereSyncServer → AtmosphereSyncPayload → клиент (ClientAtmosphereCache)
        ├─→ WindsSimSimulationSampleMixin / SampleWindToMixin (AW wind + WindSample.temperatureC)
        └─→ диагностика AtmosphereDiagnostics (по флагам категорий)
```

Клиент не обращается к серверному Earth Platform API: он получает снапшоты по сети
(`climatesync:atmosphere_sync`) и хранит их в `ClientAtmosphereCache`.

## 2. Ядро (`com.climatesync.atmosphere`)

| Класс | Назначение |
|---|---|
| `AtmosphereSnapshot` | record: `dimension`, `samplePosition`, `sampledGameTick`, `latitude`, `longitude`, `elevationMeters`, `baselineTemperatureC`, `seasonalDeltaC`, `diurnalDeltaC`, `weatherTemperatureDeltaC`, `airTemperatureC`, `relativeHumidity` (0..1), `pressureHpa`, `windX`, `windZ`, `windVertical`, `windGustSpeed`, `cloudCover` (0..1), `precipitationIntensity` (0..1), `precipitationType`, `stormIntensity` (0..1), `providerStatus`, `weatherSource`, `windSource`, `fallbackReason`. Нормализует NaN/Inf и диапазоны. `airTemperatureC` — физическая температура воздуха, **без wind chill**. |
| `WindState` | record `(x, z, vertical, gustSpeed)` м/с; `CALM`, `speed()`, `directionRadians()`, `bearingDegrees()`, `isCalm()`, `scaledHorizontal()`, `fromSpeedAngle()`. |
| `PrecipitationType` | `NONE, RAIN, SNOW, SLEET, HAIL, UNKNOWN`. |
| `ProviderStatus` | `OK, PARTIAL, FALLBACK, DISABLED, UNAVAILABLE, UNSUPPORTED_DIMENSION, ERROR`. |
| `WeatherSource` | `PROJECT_ATMOSPHERE, CLIMATESYNC_FALLBACK`. |
| `WindSource` | `PROJECT_ATMOSPHERE, CLIMATESYNC_LOCAL`. |
| `PaSampleInput` / `PaForecastResult` | вход/выход PA-прогноза без зависимости от классов PA. |
| `AtmosphereEngine` | серверный движок: `isActive`, `getSnapshot`, `getWindState`, `baselineCelsius`, `precipitationFlag`, `diurnalDeltaC`, `seasonalDeltaC`, `seasonStamp`, `clearAll`, `invalidateDimension`, `invalidateSnapshots`, счётчики (`snapshotsComputed`, `snapshotCacheHits`, `paForecastHits`, `fallbackWeatherHits`, `windPaHits`, `windLocalHits`). Кеш встроен: ключ `(dimension, cellX, cellY, cellZ)`, TTL и инвалидация по смене сезона; ссылки на `Level`/чанки/сущности не удерживаются. |

### Ветер

- Базовый ветер: PA forecast (`WindGenerator.attachWindForecasts` → `ForecastRegion.sampleWind`).
- Fallback (PA отсутствует/выключен): нативный ветер Create: Atmospherics
  (`WindsSim$Simulation.sampleWind` с активным `WindBypassContext`), без суммирования с PA.
- Локальное поле ClimateSync: высотный профиль (`wind.profile.*`, smoothstep
  `surfaceFraction..1` между `floorY` и `ceilingY`), рельеф/открытость
  (`wind.terrain.*`, `hasChunkAt` + `canSeeSky`, чанки не загружаются), сглаживание между
  обновлениями региона и на границе соседних регионов (`wind.smoothing`), порывы.
- Вертикальная составляющая (термики AW) сохраняется из оригинала `WindSample`.

## 3. Провайдеры и bridge-классы (`com.climatesync.compat`)

| Класс | Зависимость | Что делает |
|---|---|---|
| `EarthPlatformBridge` | EP | `hasEarth`, `celsius`, `diurnalDeltaC`, `geography(level,x,z)` → `GeoInfo(lat,lon,elevationMeters)` через `CubicLevel`/`ServerCubeWorld`/`EarthGenerator.grid().tryGeographic` + `roughMetres`, `surfaceElevation`. |
| `SeasonBridge` | SS | `info(level)` → `SeasonInfo(season, subSeason, day, durations, whitelisted, tropical)`, `seasonalDeltaC`, `stamp`. |
| `ColdSweatSeasonBridge` | CS+SS | `seasonOffsetC(level)` — формула `SereneSeasonsTempModifier` CS, whitelist SS. |
| `ProjectAtmosphereBridge` | PA | `sample(level, center, at, inputs, gameTime, seasonStamp, regionSize)` — приватный `ForecastRegion` на публичных генераторах PA; `clearCache()`. |
| `AtmosphericsBridge` | AW | `weatherDeltaC(level,x,y,z)` (`withSeason=false`), `biomePrecipitation`, `nativeWind` (с `WindBypassContext`). |
| `SimpleCloudsBridge` | SC | read-only `ownership(level)` через рефлексию API (`isExternalWeatherControlEnabled`, `getCloudManager`); `setExternalWeatherControl` не вызывается. |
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
| `ClimateTempModifierMixin` | `aeronauticswinds` `ClimateTempModifier` | `@WrapMethod` | `calculate(LivingEntity;Temperature$Trait;)Ljava/util/function/Function;` → `WindChillContext` на время вызова (WORLD, сервер, cubic) |
| `BiomeTempModifierMixin` | CS `BiomeTempModifier` | `@WrapMethod` | `calculate(...)` → identity при активном `ClimateSyncTempModifier`; иначе `DiurnalSyncContext` |
| `EarthTemperatureMixin` | EP `EarthTemperature` | `@ModifyVariable HEAD` | `coldSweatDiurnal(DJZ)D` → `DiurnalSyncContext.effectiveWet(wet)` |
| `SereneSeasonsTempModifierMixin` | CS `SereneSeasonsTempModifier` | `@WrapMethod` | `calculate(...)` → identity при активном `ClimateSyncTempModifier` (сезон уже в единой модели) |

Все mixin-классы AW/CS/EP помечены `@Pseudo` (кроме `ClimateTempModifierMixin`, который
применяется только при наличии AW; цель — класс AW). Счётчики срабатывания хуков:
`ClimateSyncHooks` (`airCServerReplaced/Original`, `altitudeServerReplaced/Original`,
`sampleWindServerReplaced/Original`, `sampleTemperatureServerReplaced/Original`,
`windToServerReplaced/Original`, клиентские счётчики).

## 5. Cold Sweat

- `com.climatesync.compat.coldsweat.ClimateSyncTempModifier` — `TempModifier` для `WORLD`
  (`tickRate(20)`), регистрируется `ColdSweatModifierRegistration` на
  `DefaultTempModifiersEvent` с приоритетом `LOWEST` (после CS `HIGHEST` и AW `NORMAL`),
  `Placement.FIRST.noDuplicates(Matcher.SAME_CLASS)`.
- В `cubic` (сервер, `ADVANCED_ENTITY_TEMPERATURE` или сущность без climate data, конфиг
  включён): 49/16/9-точечная сетка `WorldHelper.getPositionGrid(entPos, samples, 10)`,
  `EarthPlatformBridge.celsius` + `diurnalDeltaC` (центральный wet через `DiurnalSyncContext`),
  сезон `ColdSweatSeasonBridge.seasonOffsetC`, datapack-оверрайды
  `BiomeTempModifier.getStructureTemp`, `ConfigSettings.DIMENSION_TEMPS/OFFSETS`,
  `BIOME_TEMPS.isDisabled()`. Возвращает `t -> t + external` в MC-единицах (1 MC = 25 °C).
- Weather delta / greenhouse / fluid остаются в AW `ClimateTempModifier` (единственный
  владелец); wind chill там обнулён в cubic. `BiomeTempModifier` и
  `SereneSeasonsTempModifier` в этом режиме возвращают identity.
- `ElevationTempModifier` (datapack depth regions), `Shade`, `CaveBiome`, `Block`,
  `Entities`, `Water`, `sublevel_blocks`, `Acclimation`, `InventoryItems`, Curios, одежда,
  тело/`CORE`/`BASE`/`RATE`, HUD, термометр, datapack — без изменений.

## 6. Синхронизация сервер → клиент

| Класс | Роль |
|---|---|
| `AtmosphereSyncPayload` | `CustomPacketPayload` (`climatesync:atmosphere_sync`), `StreamCodec<FriendlyByteBuf, …>` |
| `AtmosphereSync` | `RegisterPayloadHandlersEvent` (mod bus), `playToClient` |
| `AtmosphereSyncServer` | `ServerTickEvent.Post`: каждые `sync.intervalTicks` отправляет снапшот каждому игроку в активном cubic; `ServerStoppedEvent` → `clearAll()` |
| `ClientAtmosphereCache` | кеш последнего снапшота по измерению, `placeholder` для диагностики |
| `ClientAtmosphereEvents` | `ClientPlayerNetworkEvent.LoggingOut` → очистка кеша |

## 7. Конфигурация (`climatesync-common.toml`)

- `integration.enabled`, `integration.earthPlatform`, `integration.sereneSeasons`,
  `integration.projectAtmosphere`, `integration.atmospherics`, `integration.coldSweat`,
  `integration.simpleClouds`.
- `weather.provider` (`project_atmosphere` | `climatesync_fallback`),
  `weather.cacheTtlTicks` (40), `weather.regionSize` (256).
- `wind.provider` (`project_atmosphere` | `climatesync_local`), `wind.cacheTtlTicks` (20),
  `wind.profile.enabled/surfaceFraction/floorY/ceilingY`, `wind.smoothing`,
  `wind.terrain.enabled/roughness/exposureStrength/shelterStrength`.
- `temperature.extraLapseRateCPerBlock` (0.0), `temperature.seasonSource` (`serene_seasons`),
  `temperature.diurnal.enabled`.
- `cold_sweat.useClimateSyncWorldTemperature` (true).
- `simpleclouds.respectExternalWeatherControl` (true).
- `sync.enabled`, `sync.intervalTicks` (20).
- `diagnostics.enabled` (false), `diagnostics.intervalTicks` (200),
  `diagnostics.categories.providers/geoclimate/season/weather/wind/coldsweat/atmospherics/simpleclouds/fallback`.

## 8. Диагностика

`AtmosphereDiagnostics.log(level, player)` вызывается из `ClimateDiagnostics.onServerTick`
только при `diagnostics.enabled=true` и выводит одну строку `[ClimateSync][diag]` с
секциями по включённым категориям: версии/статус провайдеров, география/база, сезон,
погода (давление/влажность/облачность/осадки/шторм), ветер, Cold Sweat, счётчики AW-хуков,
Simple Clouds ownership, fallback-причина. Расчёты не изменяются.

## 9. Ограничения установленных версий

- **Project Atmosphere 0.9.1.2**: живая симуляция и глобальные реестры PA — только Overworld
  и без измерения в ключе региона; публичного API записи нет. ClimateSync использует
  публичные генераторы PA в приватном регионе; осадки/облачность/шторм оцениваются
  fallback-моделью, статус `PARTIAL`, причина `project_atmosphere_live_simulation_overworld_only`.
- **Create: Twistermill 1.21.1-0.2.0-beta.5**: встроенный PA-backend в Overworld; в `cubic`
  возвращает `unsupported-dimension`. Отдельный Mixin не создаётся, Weather2 не добавляется.
- **Simple Clouds 0.7.3+1.21.1**: ClimateSync не вызывает `setExternalWeatherControl` и не
  управляет облаками/осадками; только диагностика владельца.
- Runtime-совместимость не проверялась в игре (сборка и статический аудит).
