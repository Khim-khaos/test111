# ClimateSync — аудит интеграций (реальные JAR из `mods/`)

Дата: 2027-01-01. Аудит выполнен статически по установленным JAR (декомпиляция CFR и `javap`),
Minecraft не запускался. Все выводы ниже относятся к конкретным версиям файлов из `mods/`.
Это аудит 2-го прохода (Architecture Hardening): в нём исправлены двойной расчёт температуры
и двойная высотная поправка ветра, добавлены географические данные EP вместо биомов PA,
реализована интеграция Create: Twistermill и зафиксированы ограничения Simple Clouds /
Project Atmosphere.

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
    `celsius/25 + (wet ? 0.28 : 0.45) * sin(dayTime * PI / 12000)`;
  - `depthBelowSurface(level,x,y,z)` — высота поверхности (`CubicLevel.heightTop` /
    `level.getHeight(MOTION_BLOCKING_NO_LEAVES)`), используется ClimateSync как `surfaceY`.
- `EarthGenerator.airTemperature(x,y,z)` возвращает `ClimateSource.Climate.meanTemperature()`
  (CHELSA 1981–2010) для `(lat, lon, max(-500, y-62))`, т.е. **высотная поправка уже внутри**
  значения; повторный lapse rate недопустим.
- География: `CubicLevel.of(Level)` → `CubeWorld`; `ServerCubeWorld.generator()` →
  `EarthGenerator`; `EarthGenerator.grid()` (`GlobeProjection.tryGeographic(double,double)` →
  `GeoPoint.latitude()/longitude()`), `EarthGenerator.roughMetres(latitude, longitude)` —
  рельеф в метрах **по широте/долготе** (НЕ по блочным X/Z), `EarthGenerator.metres(x,z)` —
  блочные координаты, `EarthGenerator.climateIfLoaded(x, y, z)` (блочные X/Z + Y) →
  `Climate(koppen, meanTemperature, warmestQuarter, precipitation)` или `null`.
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
  - Проверенные потребители ветра в cubic: `MastHoopBlockEntity` (`sampleApparentLocalWind`,
    `sampleWindWorld`), `WindVaneBlockEntity` (`sampleApparentLocalWind`, `sampleWorld`),
    `FoliageSway` (`sample`), `ParticleWind` (`sampleWindTo`), `PlayerTemperatureHandler`
    (`sampleWind` + `temperatureC`). `WindField`, `SailForceComputer`, `SailTracker`,
    `SimulatedMastHoopBlockEntity`, `MixinParticleWind` прямых вызовов `WindsSim.sample*` не имеют —
    они получают ветер только через перечисленные пути. Все пути сходятся в `sample`/`sampleWindTo`,
    которые ClimateSync перехватывает.
- `compat.coldsweat.ClimateTempModifier` (регистрируется AW через `DefaultTempModifiersEvent`,
  `Placement.LAST`, `tickRate(20)`):
  - `calculate(LivingEntity, Trait)` → `climate(entity)`: кэш `weatherDeltaC(..., !SERENE)` на 20 тиков,
    greenhouse bonus, `chillC = min(10, hypot(wind.x, wind.z) * 0.22)` при `canSeeSky`,
    `fluidC` из `ThermalCharge`, `add = addC*0.04`, `chill = chillC*0.04`,
    `lambda: if(!NaN fluid) return fluid; t = input + add; return t < 0.4 ? t - chill : t;`.
  - descriptor `calculate`: `(Lnet/minecraft/world/entity/LivingEntity;Lcom/momosoftworks/coldsweat/api/util/Temperature$Trait;)Ljava/util/function/Function;`.
- Выбранные точки интеграции (реализованы):
  - `WindsSimSimulationMixin`: `SeaLevel.altitude` → 64.0 и `BiomeClimate.airC` → единая
    `AtmosphereEngine.airCWithoutWeather` (EP-база + диурнал + сезон, без погоды);
  - `ClimateTempModifierMixin`: `@WrapMethod calculate` включает `WindChillContext` на время вызова;
    `@WrapOperation` на `WindsSim$Simulation.weatherDeltaC` обнуляет погодную дельту только внутри
    `ClimateTempModifier.climate` в cubic (иначе `weatherDeltaC` попал бы в итог дважды — он уже
    учтён один раз в `AtmosphereSnapshot`). Greenhouse, thermal fluid и локальные эффекты AW
    сохранены; `WindsSimSimulationSampleWindMixin` обнуляет `sampleWind` только в этом контексте;
  - `WindsSimSimulationSampleMixin` (`@WrapMethod sample`) и `WindsSimSimulationSampleWindToMixin`
    (`@Inject sampleWindTo`) — горизонтальный ветер и `WindSample.temperatureC` из
    `WindState`/`AtmosphereSnapshot`; вертикаль AW (термики) сохраняется из оригинала.
- `PlayerTemperatureHandler.exposureC` в cubic получает ветер ClimateSync через `sampleWind`→`sample`
  (вне `WindChillContext`) и сохраняет собственную wind-chill физику AW (это эффект AW для тела
  игрока, а не климатическая поправка CS).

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
  (по умолчанию `["minecraft:overworld"]`). В `cubic` PA не владеет облаками/погодой.
- Генераторы прогноза (все `public`): `RegionBiomeSample(ResourceLocation, BlockPos, int)`,
  `HumidityGenerator.generateWeekForecast(ServerLevel, RegionBiomeSample, float[][], long)`,
  `PressureGenerator.generateWeekForecast(RegionBiomeSample, float[][], float[][], long)`,
  `WindGenerator.attachWindForecasts(List<ForecastRegion.GeneratedSample>)`,
  `ForecastRegion.aggregate(RegionInstanceKey, BlockPos, List<GeneratedSample>, float[])`,
  `ForecastRegion.samplePressure/sampleHumidity/sampleWind/sampleStorm(long)`,
  `GeneratedSample(RegionBiomeSample, float[][], float[][], float[][], WindVector[])` (public record),
  `WindVector(baseSpeed, angleRadians, gustSpeed)` (public record).
- `HumidityGenerator` читает `biome.downfall` ванильного биома; `WindGenerator` использует
  `biomeFactor` по биому и `altitudeFactor = 0.5 + 0.5 * min(Y/256, 1)`; `PressureGenerator`
  биомно-независим (кроме `biomeId.hashCode()` в seed) и зависит от `pos.getY()`.

**Блокер PA в `earthplatform:cubic` (установленная версия 0.9.1.2):**
1. Живая симуляция PA (регионы, `AtmosphericUpdateScheduler`, `WindVector.update`, `WindEngine.tick`,
   эффекты, торнадо) тикает только для Overworld; для `cubic` она не запускается.
2. Ключи регионов и глобальные реестры PA не содержат измерения: генерация прогноза для `cubic`
   в глобальные `REGION_FORECASTS`/`AtmosphericStateRegistry` перезаписала бы погоду Overworld
   в тех же координатах, а `ForecastOrchestrator.tick(cubicLevel)` тикал бы общие состояния
   с чужим `ServerLevel`.
3. Публичного API записи погоды/ветра нет; есть только чтение.
4. API PA не принимает географические параметры: `HumidityGenerator`/`WindGenerator` требуют
   ванильный биом.

**Что реализовано вместо имитации:** ClimateSync использует **только биомно-независимый
`PressureGenerator` PA** (давление на опорной высоте `PA_REFERENCE_Y = 64` с нейтральным
seed `climatesync:geo_region`) и `ForecastRegion.aggregate` как контейнер кривых в собственной
приватной модели региона (свой ключ-заглушка, без записи в глобальные реестры PA и без вызова
`ForecastOrchestrator.tick`). Недельные кривые влажности и базового ветра ClimateSync строит
**сама из географических данных EP** (`GeoClimateSample`: широта/долгота, CHELSA
`meanTemperature`/`precipitation`/Koppen, документированные оценки влажности и ветра с
происхождением и достоверностью) — без ванильного биома, без `biomeFactor` и без второго
высотного профиля. Из PA-прогноза берутся только давление и влажность; статус провайдера —
`FORECAST` (это прогноз, не живая симуляция), общий статус `PARTIAL` с причиной
`project_atmosphere_forecast_only_clouds_precipitation_local_fallback`. Живые осадки/облачность/шторм
PA в `cubic` недоступны и оцениваются fallback-моделью ClimateSync. При отсутствии PA или
отключённой интеграции — `FALLBACK`/`CLIMATESYNC_FALLBACK`.

**Upstream-предложение PA:** публичные перегрузки `HumidityGenerator`/`WindGenerator`, принимающие
географический климат (lat/lon, CHELSA-норма, Koppen) вместо `ResourceLocation` биома, и
региональные API с измерением в ключе (чтобы cubic мог использовать живую симуляцию без
конфликта с Overworld).

## 5. Create: Twistermill 1.21.1-0.2.0-beta.5

- `TwisterWeatherBackendValidator.activeBackend()`: `weather2` → `pmweather` → `projectatmosphere` → NONE;
  `isAtmosphereLoaded()` = `ModList.isLoaded("projectatmosphere")`.
- `TwisterWeatherService` → `AtmosphereWindProvider.sample(Level, BlockPos, Vec3)`:
  - отклоняет `level == null`, клиент и `!Level.OVERWORLD.equals(level.dimension())` →
    `WindSample.invalid("atmosphere", "unsupported-dimension")`;
  - `RegionInstanceKey.from(pos)` → `AtmosphericStateRegistry.getState(key)` → `state.getWind()`
    (тот же динамический `WindVector`, что использует PA) → `fromRawWind(baseSpeed, angleRadians)`
    (mph = m/s * 2.236936, маппинг в шкалу Twistermill 0..3, угол в градусах).
- Публичного API для регистрации альтернативного wind provider у Twistermill нет
  (`TwisterWeatherService.provider` — приватный volatile, выбирается валидатором бэкенда).
- **Реализовано:** узкий `@Pseudo` Mixin `TwistermillAtmosphereWindProviderMixin` на
  `AtmosphereWindProvider#sample(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/Vec3;)Lcom/proventure/twistermill/weather/WindSample;`
  (дескриптор подтверждён по байткоду). В `cubic` (сервер, интеграция включена) возвращает
  `WindSample(true, mappedSpeed, angleDegrees, speedMps, "climatesync")`, преобразованный из
  единого `AtmosphereEngine.getWindState` тем же преобразованием, что и `fromRawWind`
  (`mph = m/s * 2.236936`, `mappedSpeed = 0.1 + 2.9 * clamp(mph/65, 0, 1)` clamp 0..3,
  угол `atan2(z, x)` в градусах [0, 360)). В Overworld и при выключенной интеграции вызывается
  оригинальный метод — PA-backend Twistermill работает без изменений. JAR Twistermill не
  изменён; Weather2 не добавляется; отдельная ветровая система не создаётся.
- Ограничение: `stormTarget`/`stormMultiplier` в `cubic` остаются нейтральными (1.0) — у PA нет
  живой симуляции штормов в cubic; это задокументировано, не имитируется.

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
  PA использует **внутренние** классы SC (`CloudManager`, `ServerCloudManager`, `CloudGenerator`,
  `CloudRegion`), а не `SimpleCloudsAPI`.
- **Ограничение API SC 1.4:** есть глобальный переключатель `setExternalWeatherControl`, спавн
  облачных регионов (`createCloudRegion`, `ScAPICloudGenerator.spawnCloud/createRegion`) и события
  регионов (`CloudRegionTickEvent` и др.), но **нет сеттеров локальной интенсивности осадков или
  облачности по позиции** (`getRainLevel`, `getCloudTypeAtPosition` — только чтение). Поэтому
  `SimpleCloudsWeatherAdapter` для локальной погоды cubic через публичный API реализовать
  невозможно; ClimateSync не вызывает внутренние методы SC через рефлексию и не имитирует
  передачу данных.
- **Реализовано:** `SimpleCloudsBridge` остаётся read-only (`ownership(level)`, `capabilities()`);
  ClimateSync **не вызывает** `setExternalWeatherControl` и не управляет облаками/осадками SC.
  Владелец внешних осадков явно определяется в `AtmosphereEngine.resolveWeatherOwner`:
  `external_weather_control` (если SC external control включён и `simpleclouds.respectExternalWeatherControl=true`),
  `simpleclouds` (активный cloud-менеджер с не-ванильной погодой), иначе `climate_sync_cubic_local`
  (локальная оценка погоды ClimateSync в cubic). AW в `cubic` больше не использует Simple Clouds
  как источник ветра (ветер идёт из `WindState`).
- **Upstream-предложение SC:** публичный API для локальной интенсивности осадков/облачности по
  позиции (или провайдер погодных данных, который ClimateSync мог бы подключить), чтобы cubic мог
  согласовать визуальную и игровую погоду без рефлексии во внутренние классы.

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
    `EntityClimateTempModifier` (без биомного), его WORLD-ветка возвращает
    `WorldHelper.getRoughTemperatureAt(level, pos, 1)`;
  - `ClimateTempModifier` AW добавляет себя в `DefaultTempModifiersEvent` (priority по умолчанию,
    `Placement.LAST`, `tickRate(20)`).
- `BiomeTempModifier.calculate`: структуры/`DIMENSION_TEMPS`/`DIMENSION_OFFSETS` (datapack),
  сетка `WorldHelper.getPositionGrid(entPos, samples, 10)`, пропуск `Tags.Biomes.IS_UNDERGROUND`,
  пустых ключей и `BiomeTempData.isDisabled()`; EP-миксин подменяет `WorldHelper.getBiomeTemperature`.
  `getStructureTemp` → `Pair<Double,Double>` (absolute override / offset); `DIMENSION_TEMPS` —
  аддитивная blend-надбавка; `BIOME_TEMPS` min/max заменяют base+diurnal через
  `CSMath.blend(min,max,sin(dayTime/3819.7186342054883),-1,1)`; `BIOME_OFFSETS` — аддитивная blend.
- `SereneSeasonsTempModifier`: `ModConfig.seasons.whitelistedDimensions`,
  `SeasonHelper.getSeasonState(level)`, `ConfigSettings.SPRING/SUMMER/AUTUMN/WINTER_TEMPS`
  (`SeasonalTempData`, MC-единицы), `CSMath.blend(start, end, day % subSeasonDays, 0, 8)`.
- `ElevationTempModifier`: только `ConfigSettings.DEPTH_REGIONS` (по умолчанию пусто) и
  возвращает identity при `DIMENSION_TEMPS` override или `hasCeiling()`. В EP cubic
  `DEPTH_REGIONS` пуст → identity.
- `coldsweat_altitude`: опциональные `SimpleTempModifier` для altitude-band (пользовательский конфиг,
  `Placement.LAST`, NBT `ColdSweatAltitude=true`) и `suppressElevationWhenAltitudeBandActive` —
  не трогаем. В cubic `ElevationTempModifier` и так identity, поэтому подавление altitude-band
  на дублирование высотной поправки EP не влияет; пользовательские altitude bands сохраняются.

**Выбранная интеграция CS:**
- `ClimateSyncTempModifier` (WORLD, `Placement.FIRST`, `Matcher.SAME_CLASS`, `tickRate(20)`)
  регистрируется через официальный `DefaultTempModifiersEvent` (priority `LOWEST`, чтобы выполняться
  после CS и AW). В `cubic` (сервер, advanced entity temperature, конфиг включён) он поставляет
  **абсолютную** внешнюю температуру из единой модели ClimateSync: 49/16/9-точечное усреднение
  `AtmosphereEngine.getSnapshot` (та же сетка CS, центральный wet по `DiurnalReference`), сезон
  `SeasonBridge` и datapack-оверрайды структуры/измерения (`BiomeTempModifier.getStructureTemp`,
  `ConfigSettings.DIMENSION_TEMPS/OFFSETS`, `BIOME_TEMPS`/`BIOME_OFFSETS`, `isDisabled()`,
  `hasCeiling()` → `getPositionCube`). Вне `cubic`/при выключенном конфиге — identity.
- `BiomeTempModifierMixin` в этом режиме возвращает identity (биомный источник больше не дублирует
  внешнюю температуру); `SereneSeasonsTempModifierMixin` — identity в `cubic` (сезон уже в snapshot).
  `ElevationTempModifier` (datapack depth regions), `Shade`, `CaveBiome`, `Block`, `Entities`,
  `Water`, `sublevel_blocks`, `Curios`, одежда, тело/`CORE`/`BODY`/`BASE`/`RATE` — без изменений.
- `EntityClimateTempModifierMixin` покрывает режим `ADVANCED_ENTITY_TEMPERATURE = false`:
  `@WrapOperation` на `WorldHelper.getRoughTemperatureAt(Level,BlockPos,int)` внутри
  `EntityClimateTempModifier.calculate` возвращает то же `ClimateSyncTempModifier.computeExternal`
  значение (9 сэмплов) для WORLD/сервер/cubic.
- AW `ClimateTempModifier` остаётся единственным местом greenhouse/fluid/локальных эффектов; его
  `weatherDeltaC` в cubic обнуляется узко (см. раздел 3), wind chill обнулён (`WindChillContext`),
  поэтому физическая `airTemperatureC` wind chill не содержит.

## 8. Serene Seasons 10.1.0.9

- `SeasonHelper.getSeasonState(Level)` → `ISeasonState`: `getSubSeason()`, `getSeason()`, `getDay()`,
  `getSubSeasonDuration()`, `getDayDuration()`, `getSeasonCycleTicks()`, `getTropicalSeason()`;
  `SeasonHelper.usesTropicalSeasons(Holder<Biome>)`.
- `ModConfig.seasons.whitelistedDimensions` — whitelist измерений.
- **Разделение календаря и кривой:** SS остаётся единственным сезонным календарём
  (`SeasonBridge.SeasonInfo` с `TropicalSeason`); температурная кривая выбирается отдельно
  (`temperature.seasonCurve`): `cold_sweat` — конфигурация диапазонов CS
  (`ColdSweatSeasonBridge.seasonOffsetC`, требует CS+SS), `climatesync` — собственная безопасная
  кривая ClimateSync (`temperature.seasonal.fallbackAmplitudeC`, по умолчанию 0.0), `auto` — CS при
  наличии, иначе ClimateSync. Тропики масштабируются `temperature.seasonal.tropicalScale`
  (по умолчанию 0.0 — умеренная зимняя поправка не применяется в тропиках). Полушария API SS не
  даёт — поддержка противоположных сезонов полушарий не заявляется. Сезонная поправка применяется
  ровно один раз: в `AtmosphereSnapshot.airTemperatureC` (идёт и в CS, и в AW `sample.temperatureC`),
  а `ClimateSyncHooks.airC(withSeason=true)` для `WindsSim.temperatureC` берёт тот же
  `SeasonBridge.seasonalDeltaC`.

## 9. Итоговая карта владения параметрами в `earthplatform:cubic`

| Параметр | Владелец | Потребители |
|---|---|---|
| Климатическая база (°C, с высотой EP) | EP `EarthGenerator.airTemperature` | snapshot, CS, AW |
| Суточная поправка | EP `coldSweatDiurnal` + `DiurnalSyncContext` | snapshot, CS, AW |
| Сезон | `SeasonBridge` (SS-календарь + кривая CS/ClimateSync) | snapshot, CS, AW |
| Weather delta температуры | `AtmosphereEngine` (AW `weatherDeltaC(false)` один раз) | snapshot, CS (AW modifier) |
| Давление, влажность | PA forecast (`PressureGenerator` на опорной высоте, влажность из `GeoClimateSample`) | snapshot |
| Базовый ветер, порывы | PA forecast (`windWeek` из `GeoClimateSample`) / fallback AW native | `WindState` → AW, Twistermill, CS wind chill (0), диагностика |
| Высотный профиль/рельеф/сглаживание ветра | ClimateSync `AtmosphereEngine` (единый профиль по высоте над поверхностью) | `WindState` |
| Облачность, осадки, шторм | ClimateSync fallback-оценка (PA live в cubic недоступен) | snapshot |
| Wind chill | AW `ClimateTempModifier` (в cubic обнулён) | CS (0), `airTemperatureC` не содержит |
| Тело/одежда/блоки/микроклимат | Cold Sweat | без изменений |
| Визуальные облака/осадки | Simple Clouds / PA cloud backend (как установлено) | без вмешательства |
| Ветер Twistermill (cubic) | ClimateSync `WindState` через `TwistermillBridge` | Twistermill sails/rotors |
