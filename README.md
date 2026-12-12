# oraimo → Health Connect

Copies your **oraimo Watch 6R (OSW-823)** health data into **Android Health Connect**, so Samsung
Health can read it.

No login. No oraimo servers. No cloud. The app speaks the watch's own BLE protocol directly and
writes what the watch reports.

> Personal interoperability tool for one owner's own device. The protocol was mapped by static
> analysis of the oraimo Health 2.1.0 APK on this phone; the evidence for every byte layout is in
> [`analysis/`](analysis/).

---

## What you get

| Watch data | Health Connect record |
|---|---|
| steps (5-min or hourly buckets) | `StepsRecord` |
| active calories | `ActiveCaloriesBurnedRecord` |
| distance | `DistanceRecord` |
| heart rate samples | `HeartRateRecord` |
| resting heart rate | `RestingHeartRateRecord` |
| sleep with stages | `SleepSessionRecord` (awake / light / deep / REM) |
| SpO₂ | `OxygenSaturationRecord` |
| workouts (experimental) | `ExerciseSessionRecord` |

Deliberately **not** mapped: sleep score, averages/min/max, "activity minutes" (no HC equivalent),
blood pressure, menstrual cycle.

## Setup — the short version

The app walks you through these in the **Setup** tab, with a "You should see…" and "If not…" line
for each step. The full text lives in
[`ui/SetupGuide.kt`](app/src/main/java/com/example/oraimohealthtosamsunghealth/ui/SetupGuide.kt).

1. **Health Connect installed/updated.** Android 14+: Settings → Security & privacy → Privacy →
   Health Connect.
2. **Grant WRITE permissions** for the types you care about (write-only; the app never reads your
   history).
3. **Allow Bluetooth** ("Nearby devices").
4. **Release the watch from oraimo Health** — only one app can hold the BLE link. Force-stop
   oraimo Health (Settings → Apps → oraimo Health → Force stop). Do *not* unpair the watch.
5. **Pick your watch** — "Scan for watch" (Android 12+ association chooser) or type the MAC
   (`AA:BB:CC:DD:EE:FF`).
6. **Test connection** — handshake + clock offset only, writes nothing.
7. **First sync with "Dry run" ON** (the default) — you get a report of exactly what *would* be
   written: block/sample/record counts and every dropped value with a reason.
8. **Turn dry run off and sync again** — records go into Health Connect.
9. **Samsung Health → Settings → Health Connect** → allow reading. Also disable oraimo Health's own
   third-party sync, otherwise steps show up twice.
10. *(optional)* **Set up automatic sync** — associate the watch as a companion device; the app then
    syncs when the watch is nearby, at most every 15 minutes.

## Build

```bash
./gradlew :app:assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest     # 34 unit tests: protocol, parser, mapping
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17+ and an SDK with platform 37 (already configured in this project).

## Layout

```
app/src/main/java/com/example/oraimohealthtosamsunghealth/
  protocol/WatchProtocol.kt   UUIDs, frame codec (0xAB header), CRC16/IBM, AES-256-CTR, timestamps
  protocol/PacketParser.kt    inner (cmdId,keyId,TLV) layer, data-sync blocks, per-type items
  ble/FitCloudBle.kt          GATT: connect, MTU-3 chunking, CCCD, ACK, history sync
  sync/SampleAggregator.kt    flat samples -> per-day models (pure)
  sync/SyncEngine.kt          BLE -> parse -> aggregate -> map -> Health Connect
  sync/SyncReport.kt          the report shown in the UI
  mapper/OraimoToHealthConnectMapper.kt   pure Oraimo -> HC mapping + validation
  hc/HealthConnectSupport.kt  record types, permissions, batched writer
  data/SettingsStore.kt       ~10 scalars in SharedPreferences
  service/SyncService.kt      foreground service (connectedDevice) doing one sync
  service/OraimoCompanionService.kt  CompanionDeviceService trigger (Android 12+)
  ui/SetupGuide.kt            the setup instructions, as data
  ui/Screens.kt               Setup / Sync / Settings
```

## Status and limits

* **Unit tested:** CRC, frame reassembly, AES key/IV derivation, timestamp codecs, block/item
  decoding, the whole mapping table including DST, range filtering, deterministic record ids.
* **Not yet validated against your watch:** we have no BLE capture yet. Until one exists, the
  decoders are proven against the *documented* layout, not against real bytes. Two things are still
  open: whether the watch sets the encrypted flag, and whether it uses the 3-stage or 5-stage sleep
  encoding. Both are handled at runtime but untested (`analysis/04_blocked_on_captures.md`).
* **Workouts** use a heuristic sport-type mapping and are off by default.
* **Duplicates:** Health Connect does not de-duplicate across apps. If oraimo Health's own HC sync
  stays on, both apps' records appear.
