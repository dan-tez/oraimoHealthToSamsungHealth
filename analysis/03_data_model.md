# 03 — Local data model (what the app stores, in what units)

Storage engine: **greenDAO** (`org.greenrobot.greendao`), *not* Room, and *not* Android DataStore.
Master/session: `com/transsion/data/greendao/DaoMaster.java`, `DaoSession.java`.
Entity classes are hand-writable POJOs in `com/transsion/data/model/table/*.java`; DAO + `Properties`
metadata in `com/transsion/data/greendao/*Dao.java`.

All 13 tables (`TABLENAME` constants in `com/transsion/data/greendao/*Dao.java`):

```
DAILY_ACTIVE_DATA   DAILY_HEART_RATE   DAILY_SLEEP     DAILY_BLOOD_OXYGEN   DAILY_PRESSURE
DAILY_ALI           SPORT_DATA         SPORT_ITEM      SPORT_GPS_ITEM       HEAT_MAP_RANGE_ITEM
MENSTRUAL_CYCLE     AICONFERENCE       MSG_ENTITY
```
Plus one non-greenDAO prefs object that matters for dedupe: `HealthConnectRecord` (§7).

Confidence for everything in this file: **Confirmed** unless marked otherwise.

---

## 1. `DAILY_ACTIVE_DATA` — steps / calories / distance / activity time (per day)

Entity `com/transsion/data/model/table/DailyActiveData.java:14-40`, DAO
`com/transsion/data/greendao/DailyActiveDataDao.java:26-46`, populated by
`com/polidea/rxandroidble3/internal/connection/C6082p.java:219-320` (FitCloud→app mapper).

| Field | Type | Unit / meaning | Granularity | Cumulative or interval | Evidence |
|---|---|---|---|---|---|
| `id` | Long | PK | – | – | Dao:39 |
| `userId` | String | app account id (local) | – | – | Dao:40 |
| `timestamp` | long (ms) | **local midnight** of `date` (`timestampSeconds*1000` from the block header) | day | – | `C6082p.java:224-226` |
| `date` | String | `yyyy-MM-dd` **local** | day | – | `C6082p.java:226` |
| `measuredInterval` | int | **300** — bucket size in seconds (hard-coded) | 5 min | – | `C6082p.java:227` |
| `totalStep` | int | **steps** | day | cumulative for the day | `C6082p.java:228` |
| `totalCalorie` | int | **kcal** (active calories; `(int)` of the SDK's double) | day | cumulative | `C6082p.java:229` |
| `totalActivityTime` | int | **minutes** (`sportDuration/60`) | day | cumulative | `C6082p.java:230` |
| `totalDistance` | int | **metres** (`(int)` of km×1000 double) | day | cumulative | `C6082p.java:231`, `C6925e.java:399` |
| `restingHeartRate` | int | bpm | day | single value | Dao:44 |
| `hourStepList` | `List<Integer>` (JSON) | steps **per hour bucket**, 24 entries | 1 h | interval | `C6082p.java:241-258`; bucket width from `WKActivityHelper.calculate(..., 60)` in `androidx/media3/datasource/CallableC2127k.java:68` |
| `hourCalorieList` | `List<Integer>` | kcal/hour | 1 h | interval | same |
| `hourTimeList` | `List<Integer>` | **minutes** of activity/hour (`sportDuration/60`) | 1 h | interval | same |
| `hourDistanceList` | `List<Integer>` | **metres**/hour | 1 h | interval | same |
| `activityTimeDistributionList` | `List<ActivityTimeDistributionItemEntity>` | `{sportGroup, duration(minutes)}` per sport group; `sportGroup = -99` = "not attributable to a workout" | day | cumulative | `C6082p.java:262-286` |
| `originalItems` | `List<DailyActiveItemEntity>` | **288 buckets of 5 min**, each `{timestamp(ms), step, calorie, activityTime(min), distance(m)}` | 5 min | interval | `C6082p.java:287-305`, `model/entity/DailyActiveItemEntity.java:7-14` |
| `deviceBrand/productType/productCode/deviceDisplayName/deviceFirmwareVersion/deviceMac` | mixed | provenance (`deviceBrand="TS-2G"`, `productCode="OSW-823"`) | – | – | Dao:42-46 |
| `uploaded` | boolean | "already pushed to Oraimo server / Strava" flag | – | – | Dao:47 |

**This is the single most valuable table for a Health Connect bridge**, because
`originalItems` gives 5-minute interval data and `hourStepList` gives hourly interval data, both
already additive-per-bucket (the app's own HC writer uses `hourStepList`, see §7).

## 2. `DAILY_HEART_RATE`

Entity `.../model/table/DailyHeartRate.java:9-40`, DAO `DailyHeartRateDao.java`.

| Field | Type | Unit | Granularity | Cumulative/interval | Evidence |
|---|---|---|---|---|---|
| `timestamp` | long ms | local midnight of `date` | day | – | `DailyHeartRate.java:31-33` |
| `date` | String | `yyyy-MM-dd` local | day | – | same |
| `startTimeOffset` | int | **minutes** from `timestamp` | – | – | `:26` |
| `measuredInterval` | int | **seconds** between samples (0 or absent ⇒ 300 s fallback) | sample | – | `AbstractC7382j0.java:302-304` (`i11 <= 0 ? 300000 : i11*1000`) |
| `max` / `min` / `avg` / `resting` / `latest` | int | **bpm** | day | aggregates | `:22-30` |
| `latestTimeOffset` | int | **minutes** from `timestamp` | – | – | `:27` |
| `items` | `List<Integer>` | **bpm per sample slot, index × measuredInterval from `timestamp`**; `0`/`null` = "no reading" | sample | interval | `AbstractC7382j0.java:294-306` |
| `hourPairList` | `List<int[]>` | per-hour `{?}` pairs (kept for charts; not used by HC writer) | 1 h | interval | `:21` |

## 3. `DAILY_SLEEP`

Entity `.../model/table/DailySleep.java:10-50`, written from the FitCloud sleep sync at
`p423pi/C11575i.java:785-845`.

| Field | Type | Unit | Notes | Evidence |
|---|---|---|---|---|
| `timestamp` | long ms | local midnight of the **sleep day** | | `:120` |
| `date` | String | `yyyy-MM-dd` local | | `:121` |
| `startTimeOffset` | int | **minutes** from `timestamp`; may exceed 1440 (evening onset) | `getStartTimestamp()` subtracts whole days until it is < end (`DailySleep.java:202-208`) | `C11575i.java:797` |
| `endTimeOffset` | int | **minutes** from `timestamp` | `getEndTimestamp() = timestamp + endTimeOffset*60000` (`DailySleep.java:146-148`) | |
| `totalDuration` | int | **minutes** | `mainSegment.duration/60` | `C11575i.java:799` |
| `deepDuration` / `lightDuration` / `awakeDuration` / `remDuration` | int | **minutes** | | `:800-803` |
| `deepSleepRatio` / `lightSleepRatio` / `awakeRatio` / `remRatio` | int | **percent (0-100)**, recomputed so they sum to 100 | `:806-828` |
| `remCount`, `awakeCount` | int | count of REM/awake episodes | | `:805` |
| `score` | int | vendor sleep score | | `:44` |
| `isNightSleep` | boolean | | | |
| **`items`** | `List<int[]>` (JSON) | **`{stageCode, durationMinutes}` pairs, sequential starting at `startTimeOffset`** | `arrayList5.add(new int[]{ wKSleepItem.getType(), wKSleepItem.getDuration()/60 })` | `C11575i.java:833-839` |
| `sporadicNaps` | `SporadicNapsModel` (JSON) | naps: `{totalDuration(min), items:[{startTimestamp(ms), endTimestamp(ms), duration(min)}]}` | | `C11575i.java:842-860` |

### 3.1 Sleep stage codes — three different enumerations in the chain

| Layer | Codes | Evidence |
|---|---|---|
| **Wire / SDK** (`FcSleepItem`) | `1=DEEP, 2=LIGHT, 3=SOBER(awake), 4=REM`; wire value `0` is remapped to `3` | `model/data/FcSleepItem.java:16-19`; `decode/C6655n.java:179` |
| **wearkit** (`WKSleepItem.Type`) | `0=AWAKE, 1=LIGHT, 2=DEEP, 3=REM` | `apis/model/data/WKSleepItem.java:26-40`; mapping `wearkit/fitcloud/ability/base/C6925e.java:323-333` |
| **App DB** (`DailySleep.STATE_*` → `items[i][0]`) | `0=AWAKE, 1=LIGHT, 2=DEEP, 3=REM` | `model/table/DailySleep.java:12-15`; written verbatim from wearkit at `C11575i.java:837` |

⇒ **The 3 codes stored in `DAILY_SLEEP.items[][0]` are already the AASM-like
awake/light/deep/rem set** we need for `SleepSessionRecord.stages`. **Confirmed.**

Sanity note: `C6925e.m14933a(int)` maps SDK `3 (SOBER)` *and* anything unknown to `0 (AWAKE)`
(`return i10 != 4 ? 0 : 3;`), so stage `0` in the DB means "awake", never "unknown".

## 4. `DAILY_BLOOD_OXYGEN` (SpO₂)

Same shape as heart rate (`.../model/table/DailyBloodOxygen.java:9-40`):
`items: List<Integer>` = **%SpO₂ per sample slot** at `timestamp + i*measuredInterval`,
`measuredInterval` in seconds (300 s fallback), plus `max/min/avg/latest/latestTimeOffset/hourPairList`.
Written into Health Connect only for values `<= 100` (`AbstractC7382j0.java:426-437`).

## 5. `DAILY_PRESSURE` / `DAILY_ALI` / `MENSTRUAL_CYCLE` / `HEAT_MAP_RANGE_ITEM`

Same daily-aggregate pattern (pressure: systolic/diastolic per slot; ALI: vendor "activity level"
index; menstrual cycle: calendar). Not needed for the first HC release — validated only by field
name (e.g. `DailyPressure.java`). **Confirmed** (existence/shape), **Unknown** (semantics of ALI).

## 6. Workouts: `SPORT_DATA` + `SPORT_ITEM` + `SPORT_GPS_ITEM`

`SPORT_DATA` (`model/table/SportData.java`) — one row per workout:

| Field | Type | Unit | Evidence |
|---|---|---|---|
| `startTimestamp`, `endTimestamp`, `timestamp` | long ms | **local-time-derived epoch ms** | `SportData.java` field block |
| `totalDuration` | int | **seconds** (`WKSportRecord.duration` carried through) | `C11575i.java:735-745` |
| `totalDistance` | int | **metres** | same |
| `totalKcal` | int | **kcal** | same |
| `totalStep` | int | steps | same |
| `sportType` | int | vendor sport-type enum, grouped by `(type-1)/4` (`C6925e.java:299-301`, `:520`) | |
| `avgHeart`, `maxHeart`, `minHeart` | int | bpm | `C11575i.java:742-745` |
| `heartList` | `List<SportHeartItem>` | `{timestamp(ms), bpm}`, 1 s granularity | `C11575i.java:719-722` |
| `warmUpDuration`, `fatBurningDuration`, `aerobicDuration`, `anaerobicDuration`, `heartLimitDuration` | int | **seconds** in HR zones 1-5 | `C6925e.java:560-566` |
| `avgSpeed`, `fastestSpeed`, `slowestSpeed` | float | m/s (already ÷1000 & ×60 in places — re-derive before use) | `C11575i.java:729-731` |
| `avgPace` etc. | int | s/km | |
| `dataSources` | int | `0=device`, `1=phone` | `SportData.java:10-11` |
| `measureInterval` | int | seconds | |
| `extendField` | String (JSON) | sport-specific extra (rowing count, rope-skipping jumps, swim style, …) | `C11575i.java:752-756` |

`SPORT_ITEM` (`model/table/SportItem.java`) — per-segment rows: `startTimestamp`, `endTimestamp`,
`time`, `distance` (double, **metres**), `kcal`, `step`, `heart`, `pace`, `speed` (float, m/s),
`sportType`, `paddleFrequency`, `swimItemExtra`.

`SPORT_GPS_ITEM` — lat/lon/altitude per sample (with `cumulativeRise/Decline` on the parent).

⚠️ Unit trap: `SportData.avgSpeed`/`fastestSpeed` are re-scaled twice in the pipeline
(`C11575i.java:729-731` multiplies by `i110` (=1000) and divides by 1000 in different branches).
Treat `SPORT_ITEM.distance`/`time` as authoritative and re-derive speed yourself.

## 7. The vendor's own Health Connect bookkeeping (use it as a design input)

`com/transsion/third/healthconnect/HealthConnectRecord.java` (Kotlin data class, field list from the
`d2` metadata):

```
enable, lastStep, lastDistance, lastHeartRate, lastRestingHeartRate, lastKCal,
sleepStartTime, lastHeartRateTimestamp, lastOxygenTimestamp, lastUploadTimestamp
```

Its semantics (from `com/transsion/oraimohealth/manager/AbstractC7382j0.java`):

| Behaviour | Evidence |
|---|---|
| Whole upload is skipped unless `enable` and ≥5 min since `lastUploadTimestamp` | `:551-556` |
| Steps: one `StepsRecord` per non-zero hour bucket, `start = midnight + h*1h`, `end = start + 3_599_999 ms` | `:113-133` |
| Only buckets beyond `lastStep` (a **cumulative daily counter**) are uploaded — delta by subtraction of the running total | `:126` |
| Calories: same hourly pattern → `ActiveCaloriesBurnedRecord(kcal)` | `:174-215` |
| Distance: same pattern → `DistanceRecord(metres)` | `:217-262` |
| HR: `HeartRateRecord(start = first sample ts, end = midnight + latestTimeOffset*60000, samples)`; samples with `bpm > 300` are dropped | `:288-360` |
| Resting HR: `RestingHeartRateRecord` stamped at *now* (no historical time) | `:363-380` |
| SpO₂: `OxygenSaturationRecord` per sample, values `>100` dropped | `:404-440` |
| Sleep: `SleepSessionRecord(start, end)` **without stages**, one per main night + one per nap | `:482-517` |
| Zone offsets: `ZoneOffset` from `C10969d.m25178c(System.currentTimeMillis())` — i.e. **the offset *today*, not the offset on the historical day** | `:150, :194, :247, :505` |

Two conclusions for your implementation:

1. Their writer has a real bug worth not copying: historical records get today's zone offset, which
   shifts every record across a DST boundary. Your mapper should resolve the offset **per record
   date** (`ZoneId.systemDefault().getRules().getOffset(instant)`).
2. Their de-dupe key is "last cumulative value", which cannot survive a watch reset (counters drop to
   0 → nothing is ever uploaded again) and cannot express partial re-syncs. Use deterministic
   `clientRecordId` + `Metadata.autoRecorded` instead (see `05_mapping.md` when approved).

Because both apps will write into the same Health Connect data types, expect **duplicate steps** in
Samsung Health/Health Connect unless you either (a) tell the user to disable Oraimo's own Health
Connect sync, or (b) filter in your importer. Health Connect does not de-dupe across packages.

## 8. Field → Health Connect candidate map (preview of task 5)

| Oraimo (table.field) | HC record | Conversion |
|---|---|---|
| `DAILY_ACTIVE_DATA.originalItems[i].step` (+ ts) | `StepsRecord` | none (count), 5-min windows |
| `DAILY_ACTIVE_DATA.hourStepList[h]` | `StepsRecord` | none, hourly windows (matches vendor) |
| `hourCalorieList[h]` | `ActiveCaloriesBurnedRecord` | kcal |
| `hourDistanceList[h]` | `DistanceRecord` | metres |
| `hourTimeList[h]` | `ExerciseSessionRecord`? | minutes — *not* a good fit; drop or keep as activity minutes |
| `DAILY_HEART_RATE.items[i]` | `HeartRateRecord.samples` | bpm; time = `timestamp + i*measuredInterval*1000` |
| `DAILY_HEART_RATE.resting` | `RestingHeartRateRecord` | bpm |
| `DAILY_BLOOD_OXYGEN.items[i]` | `OxygenSaturationRecord` | percent → fraction (0-1) |
| `DAILY_SLEEP.items[k] = {stage, min}` | `SleepSessionRecord.stages` | stage map §3.1, minute → ms |
| `DAILY_SLEEP.sporadicNaps.items` | separate `SleepSessionRecord` (or stage `AWAKE` gap) | |
| `SPORT_DATA` + `SPORT_ITEM` | `ExerciseSessionRecord` (+ `LapRecord`/segments) | s, m, kcal, bpm |
| `SPORT_GPS_ITEM` | `ExerciseRoute` on the session | lat/lon |

## 9. Open questions (task 3)

1. **`hourPairList` layout** in `DAILY_HEART_RATE` / `DAILY_BLOOD_OXYGEN` is `List<int[]>`; the pair
   semantics (likely `{hourIndex, min}` or `{bpm, count}`) were not proven. Not needed for HC, but
   confirm before you chart anything from it.
2. **`measuredInterval` is often `0`** on FitCloud devices (the app falls back to 300 s). Need one
   capture to see whether the 6R sends an explicit interval; if it sends e.g. 60, the whole
   `items` array spacing changes.
3. **Whether the 6R produces REM stages at all** (old 3-stage vs new 5-stage encoding) — decides
   whether Health Connect ever receives `REM` stage rows.
4. **Watch clock drift**: the app stores no `deviceClockOffset`. If the watch's clock is off by N
   minutes, every synced record inherits that error. Nothing in the code corrects it
   (only the "drop the future" guard at `AbstractC6661t.java:25`). Capture plan in
   `02_ble_protocol.md` §11 (compare `(2,1)` payload against the phone clock at sync time) quantifies
   the drift, which the mapper should then subtract per sync session.
