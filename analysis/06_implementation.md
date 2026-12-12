# 06 — Implementation notes (task 6, first slice)

Status: **built and unit-tested**, not yet validated against the watch (that needs the captures in
`04_blocked_on_captures.md`).

```
./gradlew :app:assembleDebug      → BUILD SUCCESSFUL, app-debug.apk 13.8 MB
./gradlew :app:testDebugUnitTest  → 34 tests, 0 failures
```

## 1. What maps to what (your task-6 spec → files)

| Spec item | Implementation | Tests |
|---|---|---|
| `WatchProtocol` (UUIDs, commands, handshake) | `protocol/WatchProtocol.kt` — service/char UUIDs, frame codec, CRC16/IBM, AES-256-CTR, cmd/key catalogue, `OraimoTime` for both timestamp encodings | `WatchProtocolTest` (14) |
| `PacketParser` (bytes → ParsedData) | `protocol/PacketParser.kt` — TLV layer, sync stream blocks, per-type items, `SyncSession` state machine, future-sample guard | `PacketParserTest` (10) |
| `OraimoToHealthConnectMapper` (pure functions) | `mapper/OraimoToHealthConnectMapper.kt` — every row of `05_mapping.md`, validation, `clientRecordId` scheme | `MapperTest` (12) |
| `HealthConnectWriter` (batched insert, deterministic id) | `hc/HealthConnectSupport.kt` — 500-record batches, per-record retry, typed error reporting; ids built in the mapper | covered indirectly by `MapperTest` id assertions |
| `CompanionDeviceService`-triggered sync | `service/OraimoCompanionService.kt` + `service/SyncService.kt` — **note:** the vendor app does not use CDM at all; the original scaffold had no CDM either, so this was written from scratch | — (needs a device) |
| Unit tests from captured packets + ground truth | tests currently use **synthetic** packets built from the documented layout, clearly labelled as such in each test's KDoc | 34 |

Extra files that were not in your spec but were needed: `ble/FitCloudBle.kt` (GATT transport),
`sync/SampleAggregator.kt` (flat samples → per-day models), `sync/SyncEngine.kt` (orchestration),
`sync/SyncReport.kt` (dry-run/write report), `data/SettingsStore.kt`, `ui/*` (setup flow).

## 2. Design decisions worth reviewing

1. **Mapper emits Health Connect record objects directly** (not an intermediate DTO), so the mapping
   is literally the code that runs. It stays JVM-testable because HC record classes are plain Kotlin
   data classes — proven by the 12 passing mapper tests on the JVM.
2. **All times stay `LocalDateTime` until the mapper.** The wire has no timezone
   (`02_ble_protocol.md` §7); applying the zone in exactly one place makes the DST bug that the
   vendor app has (`AbstractC7382j0.java:150`) impossible here, and the DST test locks it in.
3. **Dry run is the default.** A first sync on a new watch should never silently write 300 wrong
   records. The report lists every dropped value with the rule that dropped it.
4. **`clientRecordId = oraimo.{kind}.{mac}.{anchorEpochSec}`** — re-syncs are idempotent (Health
   Connect replaces a record with the same id), partial days converge, and a watch reset cannot
   break the delta (the vendor's "last cumulative total" approach can, `AbstractC7382j0.java:126`).
5. **Zero-step buckets are skipped**, not written as `StepsRecord(0)`: it halves the record count and
   avoids polluting Samsung Health's charts.
6. **Dropped-by-design:** active minutes (`hourTimeList`), sleep score, HR min/max/avg. All derived
   or without an HC equivalent — documented in `05_mapping.md` §2.7 and §2.9.
7. **Hand-rolled GATT** instead of RxAndroidBle: the protocol needs MTU-3 chunking and exact ACK
   sequencing; a BLE library would have to be fought rather than used.

## 3. The setup instructions (what you asked for)

They live as **data** in `ui/SetupGuide.kt` and are rendered in the Setup tab. Each step has:

* `actions` — the literal taps, in order
* `expect` — what you should see if it worked ("You should see: …")
* `ifItFails` — the most likely cause and the fix, per step
* `optional` — only step 10

10 steps: Health Connect → permissions → Bluetooth → *release the watch from oraimo Health* →
pick the watch → test connection → dry-run sync → real sync → Samsung Health → automatic sync.
Plus a "Limits, stated up front" block at the top and a troubleshooting card at the bottom
(timeout, doubled steps, off-by-an-hour timestamps, missing sleep stages).

Step-specific action buttons are wired to the real code: permission launchers, the CompanionDevice
association chooser (which is also how the watch gets selected), the dry-run toggle, and the sync
service.

## 4. Known gaps (explicit, so nobody is surprised)

| Gap | Consequence now | What closes it |
|---|---|---|
| No BLE capture | item sizes (2/6/8 for steps), old vs new sleep encoding, and the encrypted flag are handled but unverified | capture C1/C2/C3 (`04_blocked_on_captures.md`) |
| Clock drift always 0 | if the watch clock is off, records inherit the offset | capture C1 + the `(2,38)` payload, currently `TODO(capture)` in `FitCloudBle.handleNotification` |
| `SPORT` wire layout untraced | workouts only work from already-mapped fields; `mapWorkout` is used by tests but not by `SyncEngine` | capture C5 |
| Resting HR | the separate type-254 sync is not requested, so `resting` stays 0 and no `RestingHeartRateRecord` is written | add type 254 to `HEALTH_SYNC_TYPES` once its response is confirmed |
| Sport-type → HC exercise type | heuristic (`(type-1)/4` groups) | vendor sport-icon map or C5 |
| Companion association needs Android 12+ | on older versions only manual sync | acceptable; documented in step 10 |
| Duplicate records vs oraimo Health's own HC writer | both apps write the same types | user decision (`05_what_i_need_from_you.md` §4.1) |

## 5. Test inventory

```
WatchProtocolTest   crc vectors, frame header/ACK, split reassembly, CRC rejection,
                    key derivation vector, IV vector, keystream per counter,
                    "one repeated keystream block", packet codec (1 and N TLVs),
                    minute + second timestamp round trips
PacketParserTest    step block (count/start/interval/items), split chunks, 8-byte items,
                    HR interval form, SpO2 measure form with per-item time,
                    new sleep encoding + stage mapping, sync session verify ok/mismatch,
                    future-sample dropping
MapperTest          id normalisation, hourly steps/calories/distance + ids, DST offsets,
                    absurd values dropped + mismatch reported, HR window + filters +
                    resting HR, sleep stage types, nap containment, SpO2 fraction + range,
                    workout session, invalid workout, future records skipped
```

The expected byte strings were produced independently (reference CRC/AES implementations) from the
algorithms in `02_ble_protocol.md` — that proves the Kotlin matches the documented protocol, **not**
that the watch speaks it. Only captures can do that, and `04` says exactly which ones.
