# 05 — Oraimo → Health Connect mapping

Inputs: `03_data_model.md` (app DB, units proven) + `02_ble_protocol.md` (wire, proven).
Target: `androidx.health.connect:connect-client:1.1.0`.

Confidence tags per row: **Confirmed** = both the source unit and the destination unit are proven
from decompiled code; **Likely** = one side is inferred; **Needs capture** = depends on an unresolved
wire detail (see `04_blocked_on_captures.md`).

---

## 1. Rules that apply to every row

### 1.1 Timezone handling — store UTC + zone offset, per record

Oraimo timestamps are **local wall clock with no zone** (`02_ble_protocol.md` §7). Conversion:

```
ZoneId zone = ZoneId.systemDefault();                       // zone the watch was set to
Instant instant = LocalDateTime.of(y,mo,d,h,mi,s).atZone(zone).toInstant();
ZoneOffset offset = zone.rules.getOffset(instant);          // offset valid *at that instant*
record(startTime = instant, startZoneOffset = offset, ...)
```

Two extra rules:

* The offset must be resolved **per record**, never once per import. The vendor app resolves it once
  from `System.currentTimeMillis()` (`AbstractC7382j0.java:150,194,247,505`) — that mis-dates every
  record on the far side of a DST change. Do not copy that bug.
* If the user travelled since the record was made, we cannot know the original zone (the watch
  doesn't tell us). Policy: use the current system zone, and record that assumption in the
  record's `notes` for sleep sessions only (steps/HR have no notes field). Long term: persist
  `ZoneId` + the measured clock drift at each sync in the app's own prefs and use that.

### 1.2 Cumulative → interval

Health Connect only stores **intervals** (`startTime`,`endTime`,value). Oraimo gives both shapes:

| Oraimo shape | Example | Use |
|---|---|---|
| per-bucket counters (interval, additive) | `DAILY_ACTIVE_DATA.originalItems[288]` (5 min), `hourStepList[24]` (1 h) | **preferred** — map 1 bucket = 1 record |
| daily cumulative totals | `totalStep`, `totalCalorie`, `totalDistance` | **checksum only**; never write as a single record unless buckets are missing |
| point samples | `DAILY_HEART_RATE.items[i]`, `DAILY_BLOOD_OXYGEN.items[i]` | sample inside a window record |

If the buckets are missing/empty but the cumulative total exists (fresh install, truncated DB), do
**not** synthesise a fake interval. Skip and report "unmapped" in the sync result — a wrong 8-hour
StepsRecord is worse than a missing one.

Checksum assertion per day: `sum(buckets) == total` (allow ±2 % or ±5 steps for the watch's rounding).
On mismatch: prefer buckets, log `MISMATCH` with both numbers (`04` §(c) format).

### 1.3 `clientRecordId` scheme (dedupe / idempotency)

```
oraimo.{kind}.{deviceMac}.{anchorEpochSecond}
   kind   ∈ steps | stepsHour | calHour | distHour | hr | spo2 | sleep | nap | resthr | ex
   mac    12 lowercase hex chars, no colons
   anchor bucket start (steps/cal/dist), day start (hr/spo2/resthr), session start (sleep/nap/ex),
          all in **UTC epoch seconds**
```

* `clientRecordVersion` = 1, bump only when the mapping logic changes for that record type.
* `Metadata.autoRecorded = true`, `Metadata.device = Device(manufacturer = "oraimo", model = productCode)`
  so Samsung Health shows the right provenance.
* Writing twice with the same id **replaces** the record (Health Connect upsert semantics), so a
  full-day re-write is safe and a partial sync converges to the same result.
* Including the MAC means two watches don't collide.

### 1.4 Validation ranges

Two independent layers, both applied before insert:

| Field | Hard drop | Soft warn | Source |
|---|---|---|---|
| step bucket (5 min) | `< 0` or `> 3000` | `> 1500` | physical sanity (3000 = 600 spm) |
| step bucket (1 h) | `> 20000` | | physical sanity |
| HR bpm | `<= 0` (means "no reading") or `> 300` | `> 220` or `< 30` | vendor: `AbstractC7382j0.java:341` drops `> 300` |
| SpO₂ % | `<= 0` or `> 100` | `< 70` | vendor: `AbstractC7382j0.java:426` drops `> 100` |
| sleep session | `end <= start`, or duration `< 1 min` | duration `< 3 h` for main | HC requires `end > start`; 1-min floor avoids noise |
| sleep stage | duration `<= 0` | | |
| calories bucket | `< 0` | `> 2000 kcal/h` | |
| distance bucket | `< 0` | `> 30 km/h` average | |
| workout | `end <= start`, `totalDuration <= 0` | | |
| any record | start `> now + 15 min` (drift guard) | | vendor does the same at `AbstractC6661t.java:25` |

Health Connect additionally enforces its own per-type bounds on insert (it throws
`IllegalArgumentException` on out-of-range values); our pre-filters are stricter, so we never rely on
that exception as control flow — but the writer still catches per-record failures and reports them.

### 1.5 Batch writing

`HealthConnectClient.insertRecords(records)`: one call per record type per sync day, ≤ 500 records
per call (HC's recommended batch), sequential (HC does not accept concurrent writes from one client).
Every batch is written inside `runCatching` and each record is retried once on transient failure;
a failed batch must not abort the remaining types.

---

## 2. The mapping table

### 2.1 Steps → `StepsRecord`

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_ACTIVE_DATA.originalItems[i]` → `{timestamp(ms), step}`; fallback `hourStepList[h]` |
| HC record | `StepsRecord(startTime, startZoneOffset, endTime, endZoneOffset, count: Long, metadata)` |
| Unit conversion | none (count is a count) |
| Interval | per-bucket: `[bucketStart, bucketStart + 300 s)` from `originalItems`; `[hourStart, hourStart + 3600 s)` from `hourStepList` |
| Timezone | `timestamp` field = local midnight → convert with §1.1 |
| Cumulative→interval | none needed; `totalStep` is only the checksum |
| `clientRecordId` | `oraimo.steps.{mac}.{bucketStartEpochSec}` / `oraimo.stepsHour.{mac}.{hourStartEpochSec}` |
| Validation | §1.4 |
| Edge cases | zero-step buckets are **skipped** (a `StepsRecord(0)` inflates record count and Samsung shows noise); duplicate/overlapping windows cannot happen because buckets are fixed-width; watch reset cannot corrupt intervals (unlike the vendor's cumulative-delta approach at `AbstractC7382j0.java:126`) |
| Requires | `PERMISSION_WRITE_STEPS` |
| Confidence | **Confirmed** (units) / **Needs capture** (which of the two bucket widths is populated on the 6R) |

Which bucket source to prefer? Prefer `originalItems` (300 s) because it is the vendor's own finest
granularity and it is what the watch actually sent; fall back to `hourStepList` only when
`originalItems` is null/empty (the app also populates it for "today total" only days).

### 2.2 Heart rate → `HeartRateRecord` (+ `RestingHeartRateRecord`)

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_HEART_RATE.items[i]`, `measuredInterval` (s, fallback 300), `timestamp` (local midnight), `latestTimeOffset` (min), `resting` |
| HC record | `HeartRateRecord(startTime, startZoneOffset, endTime, endZoneOffset, samples: List<Sample>, metadata)` with `Sample(time: Instant, beatsPerMinute: Long)` |
| Unit conversion | none (bpm) |
| Interval | `start = timestamp` (day start); `end = max(lastValidSampleTime, timestamp + latestTimeOffset*60_000)`; one record per day |
| Timezone | §1.1, on the day start |
| Cumulative→interval | n/a (point samples) |
| `clientRecordId` | `oraimo.hr.{mac}.{dayStartEpochSec}` — a re-write of the same day replaces the record with the fuller sample list |
| Validation | drop `<= 0` (no reading) and `> 300`; a day with 0 valid samples is not written |
| Resting HR | separate `RestingHeartRateRecord(time = day end, zoneOffset, beatsPerMinute = resting)`; `clientRecordId = oraimo.resthr.{mac}.{dayStartEpochSec}`; only when `resting in 30..120` (vendor allows 1..300 — too loose to trust) |
| Edge cases | `measuredInterval == 0` ⇒ 300 s (proven fallback `AbstractC7382j0.java:304`); duplicate day keys overwrite; a partially synced day gets more samples on the next sync (same id); `latestTimeOffset` may point before the last valid sample — we take the max |
| Requires | `PERMISSION_WRITE_HEART_RATE`, `PERMISSION_WRITE_RESTING_HEART_RATE` |
| Confidence | **Confirmed** (vendor uses exactly this shape) / **Needs capture** (`measuredInterval` value from the 6R) |

### 2.3 Sleep → `SleepSessionRecord` (with stages)

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_SLEEP`: `getStartTimestamp()`, `getEndTimestamp()`, `items: List<int[]>` = `{stage, minutes}` sequential from start, `sporadicNaps` |
| HC record | `SleepSessionRecord(startTime, startZoneOffset, endTime, endZoneOffset, title, notes, stages: List<Stage>, metadata)`; `Stage(startTime, endTime, stage: Int)` |
| Stage map | `0 AWAKE → SleepSessionRecord.STAGE_TYPE_AWAKE`, `1 LIGHT → STAGE_TYPE_LIGHT`, `2 DEEP → STAGE_TYPE_DEEP`, `3 REM → STAGE_TYPE_REM` (codes proven at `DailySleep.java:12-15`, produced by `C11575i.java:837`) |
| Unit conversion | minutes → ms (`* 60_000`); stage boundaries are cumulative sums from session start |
| Interval | main session `[start, start + Σ(minutes))`; last stage end forced to equal session end (fixes minute-rounding: vendor truncates with `/60`) |
| Timezone | §1.1 on `getStartTimestamp()` (note: this can be the *previous* calendar day, `DailySleep.java:202-208`) |
| Cumulative→interval | per-stage durations are already intervals; `totalDuration`/`deepDuration`… are checksums |
| `clientRecordId` | `oraimo.sleep.{mac}.{sessionStartEpochSec}`; naps: `oraimo.nap.{mac}.{napStartEpochSec}` |
| Validation | drop session if `end <= start`; drop stage if `<= 0` min; clamp the last stage so stages fit inside the session; if `Σ stages ≠ totalDuration ±2 min`, keep stages and log `MISMATCH` |
| Edge cases | **nap inside the main session** (the vendor writes both → overlapping sessions in HC): split the main session around naps, or drop naps that are fully contained in the main session. Chosen behaviour: drop contained naps, keep separate ones as their own session titled "Nap". **DST night**: a 23 h or 25 h night is legitimate — do not clamp to 24 h. **Bed at 23:41**: `startTimeOffset` > 1440 is legal and `getStartTimestamp()` already normalises it. **Mid-night wake**: becomes an `AWAKE` stage, not a session break. |
| Requires | `PERMISSION_WRITE_SLEEP` |
| Confidence | **Confirmed** (codes + units) / **Needs capture** (whether the 6R emits REM at all, i.e. old vs new sleep encoding) |

### 2.4 SpO₂ → `OxygenSaturationRecord`

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_BLOOD_OXYGEN.items[i]` (int %), `measuredInterval`, `timestamp` |
| HC record | `OxygenSaturationRecord(time: Instant, zoneOffset, percentage: Percentage)` — one record per sample, instant only (no interval) |
| Unit conversion | `Percentage(i / 100.0)` (HC stores 0.0-1.0) |
| Timezone | §1.1 |
| `clientRecordId` | `oraimo.spo2.{mac}.{sampleEpochSec}` |
| Validation | drop `<= 0`, `> 100`; warn `< 70` |
| Edge cases | several samples can collide on the same second when `measuredInterval < 1` — none seen, but the id makes them idempotent; `items` may be null |
| Requires | `PERMISSION_WRITE_OXYGEN_SATURATION` |
| Confidence | **Confirmed** |

### 2.5 Calories → `ActiveCaloriesBurnedRecord`

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_ACTIVE_DATA.hourCalorieList[h]` (kcal) — or `originalItems[i].calorie` for 5-min windows |
| HC record | `ActiveCaloriesBurnedRecord(startTime, startZoneOffset, endTime, endZoneOffset, energy: Energy, metadata)` |
| Unit conversion | `Energy.kilocalories(v.toDouble())` |
| Interval | hourly or 5-min bucket alignment as §2.1 |
| `clientRecordId` | `oraimo.calHour.{mac}.{hourStartEpochSec}` |
| Validation | skip `<= 0`; warn `> 2000`/h |
| Edge cases | Do **not** also write `TotalCaloriesBurnedRecord` — the watch only knows active calories (`totalCalorie` is proven to be the SDK's "calories" counter, `C6082p.java:229`), so writing totals would double-count BMR |
| Requires | `PERMISSION_WRITE_ACTIVE_CALORIES_BURNED` |
| Confidence | **Confirmed** |

### 2.6 Distance → `DistanceRecord`

| Aspect | Value |
|---|---|
| Oraimo source | `DAILY_ACTIVE_DATA.hourDistanceList[h]` (metres) |
| HC record | `DistanceRecord(startTime, startZoneOffset, endTime, endZoneOffset, distance: Length, metadata)` |
| Unit conversion | `Length.meters(v.toDouble())` |
| `clientRecordId` | `oraimo.distHour.{mac}.{hourStartEpochSec}` |
| Validation | skip `<= 0`, warn `> 30_000` m/h |
| Edge cases | The watch's distance is a step-length estimate, not GPS; expect systematic error vs Samsung's own estimate. Documented, not corrected. |
| Requires | `PERMISSION_WRITE_DISTANCE` |
| Confidence | **Confirmed** |

### 2.7 Active minutes → *not mapped*

`hourTimeList` / `totalActivityTime` (minutes of activity) has **no** Health Connect equivalent
(`ExerciseSessionRecord` needs a session with a type; fabricating one per hour is wrong). Dropped
deliberately. If you want it in Samsung Health, it must be reconstructed from steps
(≥ 100 steps/min for ≥ 10 min) inside the mapper — a heuristic, off by default.

### 2.8 Workouts → `ExerciseSessionRecord` (+ `ExerciseRoute`)

| Aspect | Value |
|---|---|
| Oraimo source | `SPORT_DATA` (+ `SPORT_ITEM` segments, `SPORT_GPS_ITEM`, `heartList`) |
| HC record | `ExerciseSessionRecord(startTime, startZoneOffset, endTime, endZoneOffset, exerciseType: Int, title, notes, segments: List<Segment>, laps: List<Lap>, exerciseRoute: ExerciseRoute?, metadata)` |
| Timezone | §1.1 on `startTimestamp` |
| Mapping `sportType` | vendor groups the raw type as `(type - 1) / 4` (`C6925e.java:299-301`). Map that group to HC types: walking→`EXERCISE_TYPE_WALKING`, running→`EXERCISE_TYPE_RUNNING`, cycling→`EXERCISE_TYPE_BIKING`, swimming→`EXERCISE_TYPE_SWIMMING_POOL/OPEN_WATER`, else `EXERCISE_TYPE_OTHER_WORKOUT`. **Exact group→sport table is not yet proven** — needs one workout capture (C5) or a look at the vendor's sport-icon resource map. |
| Unit conversion | `totalDuration` s → end−start; `totalKcal` → `Energy.kilocalories`; `totalDistance` m → `Length.meters`; `heartList` → `HeartRateRecord` covering the session |
| `clientRecordId` | `oraimo.ex.{mac}.{startEpochSec}`; HR for the session uses `oraimo.exhr.{mac}.{startEpochSec}` |
| Validation | drop `end <= start`, `totalDuration <= 0`; warn duration `> 24 h` |
| Edge cases | `dataSources = 1` (phone-recorded, `SportData.java:10-11`) means the data did not come from the watch — map it anyway but title it "recorded on phone"; GPS route may be absent (treadmill) |
| Requires | `PERMISSION_WRITE_EXERCISE` |
| Confidence | **Needs capture** (record layout untraced, sport-type table unproven) — recommend v2 |

### 2.9 Fields deliberately not mapped

| Oraimo field | Why not |
|---|---|
| `DAILY_SLEEP.score`, `deep/light/remRatio` | derived aggregates; HC recomputes from stages |
| `DAILY_HR.avg/min/max`, `hourPairList` | derived |
| `restingHeartRate` inside `DAILY_ACTIVE_DATA` | duplicate of `DAILY_HEART_RATE.resting`; one source only |
| `DAILY_PRESSURE`, `DAILY_ALI`, `MenstrualCycle`, `AIConference` | out of scope (pressure needs `BloodPressureRecord` with sys/dia and a proven unit; ALI is vendor-proprietary) |
| `heatMapRangeItem` | derived for charts |
| `MSG_ENTITY` | chat/messages |

---

## 3. Record-count sanity per day

For a normal day with the 6R connected once a day (all numbers are what you should see in the
importer's dry-run output):

| Type | Records | Notes |
|---|---|---|
| steps (5-min source) | 20-60 | only non-zero buckets |
| steps (hourly fallback) | 8-16 | |
| calories | 8-16 | |
| distance | 8-16 | |
| HR | 1 | one record, 50-300 samples |
| resting HR | 1 | |
| SpO₂ | 0-10 | only if enabled on the watch |
| sleep | 1 main (+0-1 nap) | |
| workouts | 0-2 | v2 |

If you see ~288 step records for a day, the app used `originalItems` including empty buckets —
the "skip zero" rule failed. If you see 1 step record per day, the hourly fallback was used and
reported the day total in the last bucket — check `hourStepList` alignment.

---

## 4. Open questions

1. **5-min vs hourly buckets** on the 6R: needs C2 (`04` §2). Both paths are implemented; the
   mapper picks whichever is populated.
2. **`sportType` → HC exercise type** table: needs one workout (C5) or the vendor's sport-icon map.
3. **Duplicate writes vs the Oraimo app's own HC writer**: technical answer in `03_data_model.md` §7;
   product decision is still open (`05_what_i_need_from_you.md` §4.1). The mapper is written so that
   a `DataOrigin`/`clientRecordId` prefix change is a one-line constant.
4. **Clock drift correction**: the mapper subtracts a per-sync drift value from all timestamps. The
   drift is measured by comparing the watch's `(2,1)` time response with the phone clock at sync
   time. Until the first capture exists, the drift is `0` and the setting is stored but inert.
