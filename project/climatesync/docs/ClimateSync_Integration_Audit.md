# ClimateSync — аудит интеграций (реальные JAR из `mods/`)

Дата: 2026-12-31. Аудит выполнен статически по установленным JAR (декомпиляция CFR и `javap`),
Minecraft не запускался. Все выводы ниже относятся к конкретным версиям файлов из `mods/`.

## 1. Версии и mod id

| Компонент | Файл | mod id | Версия |
|---|---|---|---|
| Minecraft / NeoForge / Java | — | — | 1.21.1 / 21.1.269 / 21 |
| Earth Platform (EP) | `earthplatform-0.1.0-beta.99.jar` | `earthplatform` | 0.1.0-beta.99 |
| Create: Atmospherics (AW) | `create_atmospherics-2.1.1.jar` | `aeronauticswinds` | 2.1.1 |
| Cold Sweat (CS) | `ColdSweat-2.4.5.jar` | `cold_sweat` | 2.4.5 |
| Cold Sweat: Altitude | `coldsweat_altitude-0.8.2.jar` | `coldsweat_altitude` | 0.8.2 |
| Serene Seasons (SS) | `SereneSeasons-10.1.0.9.jar` | `sereneseasons` | 10.1.0.9 |
| Project Atmosphere (PA) | `NeoForge-projectatmosphere-0.9.1.2.jar` | `projectatmosphere` | 0.9.1.2 |
| Create: Twistermill | `twistermill-1.21.1-0.2.0-beta.5.jar` | `twistermill` | 1.21.1-0.2.0-beta.5 |
| Simple Clouds (SC) | `simpleclouds-0.7.3+1.21.1-all.jar` | `simpleclouds` | 0.7.3+1.21.1 (API `simplecloudsapi-neoforge-1.4-1.21.1.jar` внутри jarjar) |
| Sable | `sable-neoforge-1.21.1-2.0.7.jar` | `sable` | 2.0.7 |

## 2. Earth Platform 0.1.0-beta.99

- `io.earthplatform.minecraft.cubic.compat.EarthTemperature`:
  - `hasEarth(Level)` — только `ServerCubeWorld` с `EarthGenerator`;
  - `celsius(Level,int,int,int)` → `EarthGenerator.airTemperature(x,y,z)` (иначе `NaN`);
  - `coldSweatDiurnal(double celsius, long dayTime, boolean hasPrecipitation)` →
    `celsius/25 + (wet ? 0.28 : 0.45) * sin(dayTime * PI / 12000)`.
- `EarthGenerator.airTemperature(x,y,z)` возвращает `ClimateSource.Climate.meanTemperature()`
  (CHELSA 1981–2010) для `(lat, lon, max(-500, y-62))`, т.е. **высотная поправка уже внутри**
  значения; повторный lapse rate недопустим.
- География: `CubicLevel.of(Level)` → `CubeWorld`; `ServerCubeWorld.generator()` →
  `EarthGenerator`; `EarthGenerator.grid()` (`GlobeProjection.tryGeographic(double,double)` →
  `GeoPoint.latitude()/longitude()`), `EarthGenerator.metres(x,z)` — высота поверхности в метрах,
  `EarthGenerator.settings()` → `EarthSettings(latitude, longitude, metresPerBlock, projection)`,
  `EarthGenerator.climateIfLoaded(lat,lon,alt)` → `Climate(koppen, meanTemperature, warmestQuarter, precipitation)`.
  Всё это доступно только на сервере (на клиенте генератора нет).
- EP-миксины в Cold Sweat (`earthplatform.compat.mixins.json`):
  - `ColdSweatBiomeTempMixin` — в `BiomeTempModifier.calculate` подменяет
    `WorldHelper.getBiomeTemperature(LevelAccessor, Holder<Biome>)` на
    `EarthTemperature.coldSweatDiurnal(celsius, dayTime, biome.hasPrecipitation())` для каждого из
    49 сэмплов (координата сэмпла захватывается из `BiomeManager.getBiome`);
  - `ColdSweatElevationMixin` — `Level.getMinBuildHeight()` → `-16384` в `ElevationTempModifier`;
  - `ColdSweatCaveBiomeMixin`, `ColdSweatDepthBoundMixin`, `ColdSweatWorldHelperMixin`, `ColdSweatHearthMixin`.
- Вывод: в `earthplatform:cubic` биомная температура Cold Sweat уже берётся из EP, а не из ванильного
  биома; `ElevationTempModifier` применяет только datapack `depth_regions` (по умолчанию пусто),
  отдельного высотного lapse в CS нет.

## 3. Create: Atmospherics 2.1.1 (`aeronauticswinds`)

- `WindsSim$Simulation`:
  - `temperatureC(Level,double,double,double)` и `weatherDeltaC(Level,double,double,double,boolean)`
    → private `temperatureC(Level,double,double,double,boolean,boolean)`:
    `SeaLevel.altitude(level,y)` (высотный offset AW), `BiomeClimate.airC(season, day)`,
    `HeatField.airC`, сезонные/редкие события, дождь, пещеры.
  - `sampleWind(Level,double,double,double)` → `sample(...).wind()`,
    descriptor `(Lnet/minecraft/world/level/Level;DDD)Lorg/joml/Vector3d;`.
  - `sample(Level,double,double,double)` → `WindSample`
    (`(Lnet/minecraft/world/level/Level;DDD)Lcom/enzonic/aeronauticswinds/wind/WindSample;`),
    внутри `sampleAmbient` → `sampleOwnAir` → `WindField.sample` (базовый synoptic flow + шум + порывы +
    высотный профиль + вертикальные термики) и `ExternalWeatherCompat.sample/weather`
    (PMWeather / Weather2 / Simple Clouds; **Project Atmosphere в списке нет**).
  - `sampleWorld`, `sampleWindWorld`, `sampleApparentLocalWind`, `sampleWindTo`, `ownWindTo`
    используют `sample(...)` (кроме `sampleWindTo`/`ownWindTo` — отдельный путь).
- `compat.coldsweat.ClimateTempModifier` (регистрируется AW через `DefaultTempModifiersEvent`,
  `Placement.LAST`, `tickRate(20)`):
  - `calculate(LivingEntity, Trait)` → `climate(entity)`: кэш `weatherDeltaC(..., !SERENE)` на 20 тиков,
    greenhouse bonus, `chillC = min(10, hypot(wind.x, wind.z) * 0.22)` при `canSeeSky`,
    `fluidC` из `ThermalCharge`, `add = addC*0.04`, `chill = chillC*0.04`,
    `lambda: if(!NaN fluid) return fluid; t = input + add; return t < 0.4 ? t - chill : t;`.
  - descriptor `calculate`: `(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;`.
- Выбранные точки интеграции (уже реализованы в ClimateSync и расширяются):
  - `WindsSimSimulationMixin`: `SeaLevel.altitude` → 64.0 и `BiomeClimate.airC` → EP-база + диурнал + сезон;
  - `ClimateTempModifierMixin` + `WindChillContext` + `WindsSimSimulationSampleWindMixin`:
    wind chill в `cubic` обнуляется в единственном месте (сессия 10), `airTemperatureC` его не содержит;
  - новые: `WindsSimSimulationSampleMixin` (`@WrapMethod sample`) и `WindsSimSimulationSampleWindToMixin`
    (`@Inject sampleWindTo`) — горизонтальный ветер и `WindSample.temperatureC` из `WindState`/`AtmosphereSnapshot`.

## 4. Project Atmosphere 0.9.1.2

Публичный API (`net.Gabou.projectatmosphere.api`):
- `AtmoApi.getInstance()`: `getWeatherSnapshot(ServerLevel, BlockPos, long)` → `WeatherSnapshot(cloudCover, rainIntensity, temperatureC, windSpeedMps, windAngleRad, isStorming, isSnowing)`,
  `getCurrentWeather`, `getWeatherForecast`, `isRainingOrThundering`, `isRainningLevel`; **сеттеров климата/погоды нет**.
- `WindVectorApi`: `getSurface(RegionInstanceKey,long)` → `WindSample(speedMps, directionDeg)`,
  `getAloftProxy(...)`.
- `ForecastSampling`: `getTemperatureC`, `getHumidityPercent`, `getPressureHpa`, `isColdEnoughForSnow`.
- `AtmosphereWeatherTickEvent(level, pos, snapshot)` — только чтение.

Внутренние, но `public` классы без рефлексии:
- `manager.ForecastOrchestrator`: `REGION_ORCHESTRATOR` — **статический singleton**, создаётся из первого
  `ServerLevel`; `getWind`, `getCurrentTemperature/Humidity/Pressure`, `tick(ServerLevel)`,
  `onServerStart/Stop`.
- `modules.atmosphere.AtmosphericStateRegistry` и `manager.ForecastGenerator.REGION_FORECASTS` —
  **глобальные статические** коллекции с ключом `RegionInstanceKey(regionX, regionZ, regionSize)`,
  в ключе **нет измерения**.
- `util.RegionInstanceKey` — record `(int regionX, int regionZ, int regionSize)`, `DEFAULT_REGION_SIZE = 2000`,
  `from(BlockPos)` = `floorDiv(x, 2000), floorDiv(z, 2000)`.
- `ProjectAtmosphere`/`EventHandler`: `onServerStarting/Started` и `onLevelTick` работают **только для
  `Level.OVERWORLD`** (`!serverLevel.dimension().equals(Level.OVERWORLD) → return`),
  `onPlayerTick`/`onLivingTick` — тоже только Overworld.
- `clouds.AtmosphereCloudPolicy.shouldOwnWeather(level)`: `CLOUD_MODE != VANILLA &&
  canUsePaInDimension(level)`; `canUsePaInDimension` — whitelist `CLOUD_DIMENSION_IDS`
  (по умолчанию `["minecraft:overworld"]`).
- `modules.temperature.util.TemperatureGenerator.generateWeekForecast(ServerLevel, BlockPos, ResourceLocation)`:
  берёт ванильную `Biome.getBaseTemperature()`, переводит через `BiomeTempConfig.getRange`,
  добавляет `(y-63)*-0.0065` и сезонный `sin(...)*-10`. Для `cubic` не подходит: двойной высотный
  lapse и ванильная биомная база вместо CHELSA.
- Генераторы прогноза (все `public`): `RegionBiomeSample(ResourceLocation, BlockPos, int)`,
  `HumidityGenerator.generateWeekForecast(ServerLevel, RegionBiomeSample, float[][], long)`,
  `PressureGenerator.generateWeekForecast(RegionBiomeSample, float[][], float[][], long)`,
  `WindGenerator.attachWindForecasts(List<ForecastRegion.GeneratedSample>)`,
  `ForecastRegion.aggregate(RegionInstanceKey, BlockPos, List<GeneratedSample>, float[])`,
  `ForecastRegion.samplePressure/sampleHumidity/sampleWind/sampleStorm(long)`,
  `GeneratedSample(RegionBiomeSample, float[][], float[][], float[][], WindVector[])` (public record),
  `WindVector(baseSpeed, angleRadians, gustSpeed)` (public record).

**Блокер PA в `earthplatform:cubic` (установленная версия 0.9.1.2):**
1. Живая симуляция PA (регионы, `AtmosphericUpdateScheduler`, `WindVector.update`, `WindEngine.tick`,
   эффекты, торнадо) тикает только для Overworld; для `cubic` она не запускается.
2. Ключи регионов и глобальные реестры PA не содержат измерения: генерация прогноза для `cubic`
   в глобальные `REGION_FORECASTS`/`AtmosphericStateRegistry` перезаписала бы погоду Overworld
   в тех же координатах, а `ForecastOrchestrator.tick(cubicLevel)` тикал бы общие состояния
   с чужим `ServerLevel`.
3. Публичного API записи погоды/ветра нет; есть только чтение.

**Что реализовано вместо имитации:** ClimateSync использует **публичные генераторы прогноза PA**
(`HumidityGenerator`, `PressureGenerator`, `WindGenerator`, `ForecastRegion.aggregate`) в собственной
приватной модели региона (свой ключ-заглушка, без записи в глобальные реестры PA и без вызова
`ForecastOrchestrator.tick`). Входная неделя температуры строится ClimateSync из климатической базы EP
(без ванильного биома и без второго lapse rate). Из PA-прогноза берутся давление, влажность, базовый
ветер (скорость, направление, порывы). Живые осадки/облачность/шторм PA в `cubic` недоступны и
оцениваются fallback-моделью ClimateSync; статус провайдера — `PARTIAL` с причиной
`project_atmosphere_live_simulation_overworld_only`. При отсутствии PA или отключённой интеграции
используется `CLIMATESYNC_FALLBACK`.

## 5. Create: Twistermill 1.21.1-0.2.0-beta.5

- `TwisterWeatherBackendValidator.activeBackend()`: `weather2` → `pmweather` → `projectatmosphere` → NONE;
  `isAtmosphereLoaded()` = `ModList.isLoaded("projectatmosphere")`.
- `TwisterWeatherService` → `AtmosphereWindProvider.sample(Level, BlockPos, Vec3)`:
  - отклоняет `level == null`, клиент и `!Level.OVERWORLD.equals(level.dimension())` →
    `WindSample.invalid("projectatmosphere", "unsupported-dimension")`;
  - `RegionInstanceKey.from(pos)` → `AtmosphericStateRegistry.getState(key)` → `state.getWind()`
    (тот же динамический `WindVector`, что использует PA) → `fromRawWind(baseSpeed, angleRadians)`
    (mph = m/s * 2.236936, маппинг в шкалу Twistermill 0..3, угол в градусах).
- Вывод: Twistermill уже использует встроенный PA-backend и тот же базовый ветер PA в Overworld;
  в `cubic` он сам возвращает `unsupported-dimension`, поэтому отдельный Mixin bridge для Twistermill
  не нужен и не создаётся; Weather2 не добавляется, свой wind provider не создаётся.

## 6. Simple Clouds 0.7.3+1.21.1

- API вынесено в `META-INF/jarjar/simplecloudsapi-neoforge-1.4-1.21.1.jar`:
  `dev.nonamecrackers2.simpleclouds.api.SimpleCloudsAPI.getApi().getHooks()` →
  `ScAPIHooks.setExternalWeatherControl(boolean)` / `isExternalWeatherControlEnabled()`.
- `SimpleCloudsHooks.isExternalWeatherControlEnabled()` проверяется в
  `CloudGenerator` (спавн облаков), `CloudManager.tick`, `ServerCloudManager.tick`
  (`setRainLevel(0)`), командах.
- PA не вызывает `setExternalWeatherControl` (в PA 0.9.1.2 таких обращений нет); PA работает с SC
  через `compat.SimpleCloudsCompat`/`SimpleCloudsAtmosphereCloudService` (спавн облаков по погоде PA)
  только когда активен его cloud-backend и `AtmosphereCloudPolicy.shouldOwnWeather(level)`.
- Вывод: ClimateSync **не вызывает** `setExternalWeatherControl` и не управляет осадками/облаками SC.
  В `cubic` PA cloud-backend не активен, SC остаётся визуализацией/своим cloud-менеджером; ClimateSync
  только читает `isExternalWeatherControlEnabled()` и `CloudManager.get(level)` для диагностики
  (`simpleclouds`), чтобы зафиксировать владельца внешних осадков. AW в `cubic` больше не использует
  Simple Clouds как источник ветра (ветер идёт из `WindState`).

## 7. Cold Sweat 2.4.5

- `TempModifier`: `calculate(LivingEntity, Trait)` → `Function<Double,Double>`; `update(temp, entity, trait)`
  финальный: `TempModifierEvent.Calculate.Pre/Post`, `apply(trait, temp)` пишет `lastInput/lastOutput`.
  `calculate` вызывается по `tickRate`; результат — **функция преобразования входной температуры**
  (аддитивные модификаторы возвращают `t -> t + c`, override — константу).
- `EntityTempManager.defineDefaultModifiers(DefaultTempModifiersEvent)` (`priority = HIGHEST`):
  - WORLD: `BiomeTempModifier(49/16/9)` (`Placement.FIRST`) → `ElevationTempModifier` →
    `ShadeTempModifier` → `CaveBiomeTempModifier` → `BlockTempModifier` → `EntitiesTempModifier` →
    `sereneseasons:season` (после Biome) → `weather2:storm` → `cold_sweat:sublevel_blocks`;
  - если `hasClimateData(entity) && !ConfigSettings.ADVANCED_ENTITY_TEMPERATURE` — только
    `EntityClimateTempModifier` (без биомного);
  - `ClimateTempModifier` AW добавляет себя в `DefaultTempModifiersEvent` (priority по умолчанию,
    `Placement.LAST`, `tickRate(20)`).
- `BiomeTempModifier.calculate`: структуры/`DIMENSION_TEMPS`/`DIMENSION_OFFSETS` (datapack),
  сетка `WorldHelper.getPositionGrid(entPos, samples, 10)`, пропуск `Tags.Biomes.IS_UNDERGROUND`,
  пустых ключей и `BiomeTempData.isDisabled()`; EP-миксин подменяет `WorldHelper.getBiomeTemperature`.
- `SereneSeasonsTempModifier`: `ModConfig.seasons.whitelistedDimensions`,
  `SeasonHelper.getSeasonState(level)`, `ConfigSettings.SPRING/SUMMER/AUTUMN/WINTER_TEMPS`
  (`SeasonalTempData`, MC-единицы), `CSMath.blend(start, end, day % subSeasonDays, 0, 8)`.
- `ElevationTempModifier`: только `ConfigSettings.DEPTH_REGIONS` (по умолчанию пусто).
- `coldsweat_altitude`: опциональные `SimpleTempModifier` для altitude-band (пользовательский конфиг)
  и `suppressElevationWhenAltitudeBandActive` — не трогаем.

**Выбранная интеграция CS:**
- `ClimateSyncTempModifier` (WORLD, `Placement.FIRST`, `Matcher.SAME_CLASS`, `tickRate(20)`)
  регистрируется через официальный `DefaultTempModifiersEvent` (priority `LOWEST`, чтобы выполняться
  после CS и AW). В `cubic` (сервер, advanced entity temperature, конфиг включён) он поставляет
  абсолютную внешнюю температуру из единой модели ClimateSync: 49/16/9-точечное усреднение EP
  (та же сетка CS, центральный wet по `DiurnalReference`), сезон Serene Seasons и datapack-оверрайды
  структуры/измерения (`BiomeTempModifier.getStructureTemp`, `ConfigSettings.DIMENSION_TEMPS/OFFSETS`).
  Вне `cubic`/при выключенном конфиге — identity.
- `BiomeTempModifierMixin` в этом режиме возвращает identity (биомный источник больше не дублирует
  внешнюю температуру); `SereneSeasonsTempModifierMixin` — identity в `cubic` (сезон уже в snapshot).
  `ElevationTempModifier` (datapack depth regions), `Shade`, `CaveBiome`, `Block`, `Entities`,
  `Water`, `sublevel_blocks`, `Curios`, одежда, тело/`CORE`/`BODY`/`BASE`/`RATE` — без изменений.
- AW `ClimateTempModifier` остаётся единственным местом weather-delta/greenhouse/fluid; его wind chill
  в `cubic` обнулён (`WindChillContext`), поэтому физическая `airTemperatureC` wind chill не содержит.

## 8. Serene Seasons 10.1.0.9

- `SeasonHelper.getSeasonState(Level)` → `ISeasonState`: `getSubSeason()`, `getSeason()`, `getDay()`,
  `getSubSeasonDuration()`, `getDayDuration()`, `getSeasonCycleTicks()`, `getTropicalSeason()`;
  `SeasonHelper.usesTropicalSeasons(Holder<Biome>)`.
- `ModConfig.seasons.whitelistedDimensions` — whitelist измерений.
- ClimateSync использует SS как единственный сезонный календарь (`ColdSweatSeasonBridge.seasonOffsetC`
  повторяет формулу CS `SereneSeasonsTempModifier` и учитывает whitelist), сезон применяется один раз:
  в `ClimateSyncTempModifier` для CS и в `ClimateSyncHooks.airC(withSeason)` для AW (`withSeason=false`
  у AW при установленном SS).

## 9. Итоговая карта владения параметрами в `earthplatform:cubic`

| Параметр | Владелец | Потребители |
|---|---|---|
| Климатическая база (°C, с высотой EP) | EP `EarthGenerator.airTemperature` | snapshot, CS, AW |
| Суточная поправка | EP `coldSweatDiurnal` + `DiurnalSyncContext` | snapshot, CS, AW |
| Сезон | Serene Seasons (`ColdSweatSeasonBridge`) | snapshot, CS, AW |
| Weather delta температуры | AW `WindsSim.weatherDeltaC(false)` (heat/rain/events) | snapshot, CS (AW modifier) |
| Давление, влажность | PA forecast (`PressureGenerator`/`HumidityGenerator`) | snapshot |
| Базовый ветер, порывы | PA forecast (`WindGenerator`) / fallback AW native | `WindState` → AW, CS wind chill (0), диагностика |
| Высотный профиль/рельеф/сглаживание ветра | ClimateSync `WindMath` | `WindState` |
| Облачность, осадки, шторм | ClimateSync fallback-оценка (PA live в cubic недоступен) | snapshot |
| Wind chill | AW `ClimateTempModifier` (в cubic обнулён) | CS (0), `airTemperatureC` не содержит |
| Тело/одежда/блоки/микроклимат | Cold Sweat | без изменений |
| Визуальные облака/осадки | Simple Clouds / PA cloud backend (как установлено) | без вмешательства |
