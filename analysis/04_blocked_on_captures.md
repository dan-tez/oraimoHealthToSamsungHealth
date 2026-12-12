# 04 — Validation: BLOCKED (no captures) — how to unblock it in 10 minutes

## Status

Task 4 asks me to decode captured packets and compare them to `./captures/ground_truth.md`.
**Neither exists.** Searched `/home/dantez` (depth 5) for `capture*` and `ground_truth.md`: nothing.

I will not invent packets. Instead, this file contains (a) exactly how to produce the captures,
(b) the ground-truth template, and (c) the validator I will write the moment the files appear.

## (a) How to capture, on your own device

1. Settings → About phone → tap *Build number* ×7 (developer options on).
2. Developer options → **Enable Bluetooth HCI snoop log** → *Enabled*.
   (On Samsung this also requires "Bluetooth HCI snoop log" + a reboot of the BT stack: toggle
   Bluetooth off/on after enabling.)
3. Reproduce the scenario (see below), then:
   ```bash
   adb bugreport ~/oraimo-bugreport.zip
   # or, faster, pull just the log:
   adb shell dumpsys bluetooth_manager | head -40      # confirm snoop is active
   ```
4. Inside `bugreport*.zip`: `FS/data/misc/bluetooth/logs/btsnoop_hci.log` (or
   `/sdcard/btsnoop_hci.log` on older images). Copy it into `./captures/`.
5. Convert once, keep both files:
   ```bash
   tshark -r captures/btsnoop_hci.log -Y 'btatt' -T fields \
     -e frame.time_epoch -e bthci_acl.src.bd_addr -e btatt.handle \
     -e btatt.opcode -e btatt.value -E separator=, > captures/att.csv
   ```
   (`btatt.handle` 0x00xx = ATT; the FitCloud writes appear on the `ff02` handle as
   Write Command (0x52) / Write Request (0x12), notifications on `ff03` as Handle Value
   Notification (0x1b) / Indication.)

**Privacy note:** the snoop log contains every BLE conversation the phone had in that window,
including other devices. Trim it to the watch's MAC (`Edit → Find Packet` in Wireshark, then
`File → Export Specified Packets`), and never commit `./captures/` (already in `.gitignore`).

## (b) Ground truth template — `./captures/ground_truth.md`

One block per capture. Be brutally literal: values *as the Oraimo app showed them*, plus what the
watch face showed, plus your real-world truth if you have it.

```markdown
## capture 2026-01-14T07:32Z-step100
- device MAC: AA:BB:CC:DD:EE:FF   firmware: (Device → About in app)
- app logged in as: <user id shown in app, or "not logged in">
- phone clock: 07:32:11, zone: Europe/Berlin (UTC+1)
- action: walked exactly 300 steps outdoors between 07:10 and 07:22, phone left on desk
- Oraimo app Home screen: steps 300, distance 0.23 km, calories 14 kcal, active time 12 min
- Hour buckets shown in Step detail: 07:00 → 300
- Watch face at 07:30: 300 steps
- sync started at 07:32:05 (app foreground), finished 07:32:19
- HR: manual spot measurement at 07:15 → app showed 71 bpm
- sleep (previous night): bed 23:41, wake 06:58, app: deep 1h12, light 4h05, REM 1h20, awake 0h40
```

The three things that make validation possible:

* **exact hour buckets** (so I can align records to the wire blocks),
* **a known step count in a short window** (unambiguous item→value mapping),
* **the app's zone** (so timestamps can be checked as local wall clock).

## (c) Validator I will add (`analysis/tools/validate.py`)

It will implement, straight from the findings in `02_ble_protocol.md`:

```
parse btsnoop/csv  →  reassemble 0xAB frames (len@2, crc@4, seq@6)
                   →  verify CRC16/IBM(payload) == header crc
                   →  if flags bit6: AES-256-CTR with key/iv from §4 (userId+MAC), counter = seq
                   →  split payload into [cmdId][n][TLV…]
                   →  for (5,48): append to per-type buffer
                   →  for (5,8): compare int32LE total vs len(buffer)
                   →  per type: parse 8-byte block header (count, start §7.1, interval)
                                     then N items of the documented size
                   →  emit JSON  {type, block_start_local, interval, items[]}
                   →  diff against ground_truth.md (per-bucket steps, HR samples, sleep stages)
```

Report format will be the one you asked for: `MATCH` / `MISMATCH` / `UNRESOLVED` per assertion, with
the byte offset that produced each decoded value, so every claim stays checkable.

## What I expect the captures to prove or break (honest prediction)

| Claim from `02` | Break risk | Why |
|---|---|---|
| Frame = `0xAB` + 8-byte header | low | directly implemented, unlikely to be dead code |
| CRC-16/IBM over plaintext | low | table + algorithm both present |
| AES-CTR when bit 6 set | **medium** | may simply never be set for OSW-823 |
| `(5,1)` = sync request, type byte | low | only path to history sync in the SDK |
| Step item size 2/6/8 | **medium** | depends on the device feature mask; could be 6 on the 6R |
| Sleep old vs new encoding | **medium-high** | feature-flag dependent, cannot be decided statically |
| Local-time timestamps, minute resolution | low-medium | code is clear; the *watch's* clock is the unknown |
| `measuredInterval` = 300 | medium | the DB hard-codes 300 **on the app side**; the device may send something else, in which case the app's `items[]` spacing and our decode would diverge — a capture with two HR samples 60 s apart would reveal it immediately |
