# 05 — Exactly what I need to continue

## 0. Where things live now

| Path | What |
|---|---|
| `~/oraimo_decompiled/` | **copy of the decompiled app** (312 MB, 21,644 files, verified identical to the project copy with `diff -rq`) |
| `./decompiled/` | the working copy (git-ignored) |
| `./analysis/` | the reports so far (00–05) |
| `~/Downloads/oraimo_Health.apk` | original APK |
| `~/.local/opt/bin/jadx` | decompiler I installed (v1.5.7) |

I can re-decompile at any time: `~/.local/opt/bin/jadx -d ./decompiled --deobf --show-bad-code ~/Downloads/oraimo_Health.apk`

---

## 1. Minimum needed to unblock task 4 (validation)

### 1a. The SDK's own log files — easiest win, 2 minutes, no root

The app writes the BLE SDK's log to external app storage
(`OraimoApp.java:185-192` → `<externalFilesDir>/oraimoHealth/log/ts`):

```bash
adb pull /sdcard/Android/data/com.transsion.oraimohealth/files/oraimoHealth/log \
         ./captures/applog
```

Why this is valuable: the FitCloud SDK logs its decoded values, e.g.
`parserHeader: type=%d, timestamp=%d, interval=%d` (`protocol/data/C6641b.java:86`),
`%s = %d` per sleep stage (`decode/C6655n.java:181`), transport errors
(`C6489d.java:79,123`), and — if encryption is on — the AES key/IV/keystream in clear
(`util/Aes256CtrUtil.java:86-114`).

Do this **immediately after** a sync, so the relevant session is at the end of the file.
If the device refuses the pull (some OEMs block `Android/data`): zip it on the phone with any file
manager and share it to yourself, or use `adb shell content` … or fall back to 1b.

### 1b. BLE HCI snoop log — the authoritative evidence

1. Developer options → **Enable Bluetooth HCI snoop log** → *Enabled* → toggle Bluetooth off/on.
2. Reproduce one of the scenarios in §2 (keep it under 2 minutes of walking/syncing).
3. `adb bugreport ~/oraimo-bugreport.zip`
4. Extract `FS/data/misc/bluetooth/logs/btsnoop_hci.log` → `./captures/btsnoop_<scenario>.log`
5. Optionally pre-convert (I can do it too):
   ```bash
   tshark -r captures/btsnoop_step100.log -Y btatt -T fields \
     -e frame.time_epoch -e btatt.handle -e btatt.opcode -e btatt.value \
     -E separator=, > captures/step100.csv
   ```

**Trim it to the watch's MAC before sharing** (Wireshark → Statistics → Conversations, or
`Edit → Export Specified Packets`). The snoop log contains every BLE device your phone talked to.
`./captures` is already git-ignored.

### 1c. `./captures/ground_truth.md`

Copy the template from `04_blocked_on_captures.md` §(b). One block per capture. The app must show
the *same* numbers you write down — no "I think it was about 300".

### 1d. Four facts about the device (one line each)

```
watch firmware:        (Oraimo Health app → Device → About)
app login state:       logged in / not logged in
phone timezone:        e.g. Europe/Berlin (UTC+1)
watch clock vs phone:  e.g. "watch was 4 minutes ahead"
```
The last one matters because the whole data model is local-wall-clock with minute resolution
(`02_ble_protocol.md` §7); a known offset lets me prove/quantify drift instead of guessing.

---

## 2. The three captures that matter most (in order)

| # | Scenario | What it decides | Keep it short |
|---|---|---|---|
| **C1** | Connect the app, wait 30 s, disconnect. | `0xAB` framing real? MTU? is encryption (flag bit 6) on? does the watch ask for time `(2,38)` → `(2,1)`? | < 1 min |
| **C2** | Walk **exactly 100 steps** in one hour, don't touch the watch, then open the app and let it sync. Note the hour bucket the app shows. | Step item size (2/6/8), raw units (cm / 1e-3 kcal), `measuredInterval`, block header layout | 5 min |
| **C3** | One night of sleep with a known bed/wake time (and one mid-night bathroom trip). Sync in the morning. | Old (3-stage, 1-byte) vs new (5-byte, per-minute) sleep encoding; real stage codes; nap segmentation | overnight |

Nice-to-have (only if cheap): **C4** a manual HR spot measurement at a known minute, **C5** a
15-minute walk workout (for `SPORT`/`ExerciseSessionRecord`, the one layout I have not traced).

---

## 3. What each artifact unlocks

| You give me | I can then deliver |
|---|---|
| 1a only | task 4 partially: decoded *values* (steps, stages, intervals) cross-checked against ground truth, but not byte layouts |
| 1a + 1c | task 4 with values+units confirmed; item sizes still inferred |
| 1b + 1c | task 4 **fully** (byte-accurate), plus Confirmed upgrade of every `Likely` in `02`, plus the AES question answered |
| 1d | timezone/drift handling in task 5 becomes Confirmed instead of "policy decision" |

---

## 4. Decisions I need from you before writing task 5 / task 6

1. **Duplicate records in Health Connect.** The Oraimo app already writes steps/HR/sleep/SpO₂ to
   Health Connect (`AbstractC7382j0.java`). If your app writes the same data, Samsung Health will
   show roughly double. Options: (a) you disable Oraimo's HC sync and my app is the only writer,
   (b) my app writes to a different `DataOrigin` and you filter in Samsung, (c) my app only fills
   gaps. **I recommend (a)** — simplest and least surprising. Which?
2. **Source of truth for the transport.** Two designs:
   - **Sniffer mode** — my app connects to the watch itself as a second BLE client and syncs
     (needs the watch to accept a second/no-bond connection; may conflict with Oraimo's app).
   - **Bridge mode** — my app reads the greenDAO DB out of the Oraimo app's sandbox… which is
     impossible without root.
   - **Capture mode** — my app observes nothing live; you import snoop logs into it.
   Realistically only **sniffer mode** delivers automatic sync. Do you want me to design for the
   watch being connectable by a *second* central while the Oraimo app also runs? (A capture (C1) with
   both apps open answers whether the firmware allows it.)
3. **Workouts in v1?** `SPORT` record layout is the one thing I have not traced; it is a few hours of
   reading plus C5. Include `ExerciseSessionRecord` in v1, or ship steps/HR/sleep/SpO₂ first?
4. **Dedupe scheme.** I plan deterministic `clientRecordId` =
   `oraimo:{type}:{deviceMac}:{bucketStartUtcMillis}` (+ `Metadata.autoRecorded=true`), so re-imports
   are idempotent and partial syncs never duplicate. Any objection?

---

## 5. If you want me to continue *without* captures

Say so and I will do task 5 (mapping table) from code-only evidence, marking each row
`Confirmed (code)` vs `Needs capture`, and then scaffold task 6 (module + unit tests built on
synthetic packets I generate from the documented layouts — clearly labelled as synthetic, so they
prove the parser is self-consistent, not that it matches your watch).
