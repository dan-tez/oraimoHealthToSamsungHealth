# 02 — BLE protocol (TopStep / FitCloud "v2"), as used for `OSW-823` (oraimo Watch 6R)

All citations are relative to `./decompiled/sources/`.
`Confirmed` = proven by decompiled code. `Likely` = inferred, with the deciding test named.
`Unknown` = not statically determinable.

> **No packet captures exist yet** (`./captures/` is missing), so nothing here is confirmed by
> over-the-air evidence. Section 11 lists exactly which capture resolves which doubt.

---

## 1. GATT profile

Default UUIDs are set in `com/topstep/fitcloud/sdk/internal/C6474d.java:700-705`, and can be
overridden per-device through `FcSDK.UUIDConfig`:

```java
bleBuilder.mainServiceUUID      = m12228a(uUIDConfig.f20111a, "000001ff-3c17-d293-8e48-14fe2e4da212");
bleBuilder.setMainCharacteristicUUID(
     write  = m12228a(uUIDConfig.f20112b, "0000ff02-0000-1000-8000-00805f9b34fb"),
     notify = m12228a(uUIDConfig.f20113c, "0000ff03-0000-1000-8000-00805f9b34fb"));
```

| Role | UUID | Evidence | Confidence |
|---|---|---|---|
| Primary service | `000001ff-3c17-d293-8e48-14fe2e4da212` | `C6474d.java:702` | Confirmed |
| **Write** characteristic (phone → watch) | `0000ff02-0000-1000-8000-00805f9b34fb` | `C6474d.java:704` | Confirmed |
| **Notify** characteristic (watch → phone) | `0000ff03-0000-1000-8000-00805f9b34fb` | `C6474d.java:704` | Confirmed |
| Voice/Opus data service | `0000aa55-3c17-d293-8e48-14fe2e4da212` (+ write `ab02`, notify `aa02`) | `p154v2/features/FcOpusFeature.java:439-445` | Confirmed |
| AI-chat service | `00009966-3c17-d293-8e48-14fe2e4da212` (+ write `ffb1`, notify `ffb2`) | `p154v2/features/FcAIChatFeatureImpl.java:236-243` | Confirmed |
| WeChat-Pay service | `00003802-…` / `00004a02-…` | `p154v2/features/builtin/wechatpay/C6589c.java:180-183` | Confirmed |
| Alipay secure service | write `ff04`, notify `ff05` on the `000001ff-3c17…` service | `p154v2/features/builtin/aliagent/C6567b.java:249-253` | Confirmed |
| Realtek custom transport (RTK chips) | `6A24EEAB-4B65-4693-986B-3C26C352264F` | `internal/ability/rtk/C6462f.java:313` | Confirmed (not used by an OSW watch as far as the code shows) |

Only `ff02`/`ff03` matter for health-data sync. **Confirmed.**

Note the non-standard base UUID `…-3c17-d293-8e48-14fe2e4da212` for the primary service — that is
deliberate (it is not a SIG base UUID), so a generic "Nordic" scanner will not find it.

## 2. Connect sequence

| # | Step | Evidence | Confidence |
|---|---|---|---|
| 1 | Scan (RxAndroidBle scanner). Device is normally identified by QR code, not by advertised name: `ScanQRCodeActivity.java:120-147` maps a QR payload to `DeviceTypeEnum`. | `com/transsion/oraimohealth/module/device/bind/activity/ScanQRCodeActivity.java` | Confirmed |
| 2 | `connect(address, userId, bindOrLogin, sex, age, height, weight)` — the SDK logs all of it: *"connect address0:%s userId:%s bindOrLogin:%b sex:%b age:%d height:%f weight:%f"* | `com/topstep/fitcloud/sdk/internal/C6474d.java:829`, interface `p154v2/FcConnector.java:44` | Confirmed |
| 3 | GATT connect + service discovery of `000001ff-…` | `com/topstep/wearkit/base/internal/C6828a.java:1615` (`rxPrepare` chain: readMtu → CCCD → connection) | Confirmed |
| 4 | **MTU**: `bluetoothGatt.requestMtu(515)`, then batch size := `negotiatedMtu - 3`, falling back to `20` if the MTU read fails | `com/polidea/rxandroidble3/internal/operations/C6113n.java:41`; `C6828a.java:1601` + `:981` (`Integer.valueOf(i10 - 3)`) | Confirmed |
| 5 | Resolve characteristics, store write char, then **enable CCCD** on notify char: `setupNotification(notifyChar, 1)` (RxAndroidBle writes `00002902-…` internally) | `C6828a.java:915-923` | Confirmed |
| 6 | **No key exchange over the air.** The AES key is derived locally from `userId` + device MAC (see §4) before the first frame is written | `C6474d.java:875`, `C6474d.java:1514`, `C6474d.java:1590`, `C6474d.java:1652` | Confirmed |
| 7 | **No application-level login/bind packet was found.** `AuthMode{BIND, LOGIN, AUTO}` exists (`wearkit/base/connector/AuthMode.java`) and `bindOrLogin` is passed into `connect`, but it only selects storage/behaviour, not a cryptographic handshake. | grep of `p154v2/features/*`, `internal/*` | Likely (see §11 Q3) |
| 8 | Device-initiated clock query: watch sends **cmd 2 / key 38**; phone answers with **cmd 2 / key 1** + 4-byte local datetime (`setTime()`), because the app disables the SDK's own auto-time (`autoSetTime = false`) | trigger: `p154v2/features/C6597j.java:437-438`; packet: `C6639a.java:1470-1472` (`new FcProtocolPacket((byte)2,(byte)1, m13416a(now))`); flag: `com/transsion/p165ts/util/AbstractC7480k.java:62` | Confirmed |
| 9 | Timezone is *not* in the time packet; it travels separately in the world-clock payload (`sign, hours, minutes` per entry) | `p154v2/features/C6602o.java:2199-2205` | Confirmed |
| 10 | History sync: `syncData(types…)` → per-type request **cmd 5 / key 1** (§6) | `p154v2/operation/C6626q.java:186` | Confirmed |

There is **no pairing/bonding requirement** for data sync; `createBond()` exists but is only called
from an explicit API (`C6474d.java:888`). **Confirmed.**

## 3. Transport frame (the `0xAB` frame)

Implemented in `com/topstep/fitcloud/sdk/internal/protocol/C6489d.java`.
Encode = `m12336a(...)` (`:137-215`), decode = `m12341c(...)` (`:118-135`) + `m12338b(...)` (`:57-84`).

```
offset  size  field
0       1     magic             always 0xAB  (constant f20028i = -85, :23)
1       1     flags             bit7..bit4 flags, bit3..bit0 transport/type (always 0 in observed code)
2       2     payload length    uint16 big-endian                       (:129)
4       2     payload CRC16     uint16 big-endian, computed on PLAINTEXT (:130)
6       2     sequence id       uint16 big-endian, starts at 1, +1 per sent frame;
                                doubles as the AES-CTR counter            (:131, C6490a.java:112/252/454/474)
8       len   payload           plaintext, or AES-256-CTR ciphertext
```

Flags byte (bit meanings, from `:128` and `:159-172`):

| bit | mask | meaning | evidence |
|---|---|---|---|
| 4 | `0x10` | frame is an **ACK** (header-only, len=0, crc=0) | `:170` `i13 = z6 ? 48 : 16`; parser of header-only frames `:100-110` |
| 5 | `0x20` | **error/failure** flag on an ACK (set ⇒ receiver rejected the frame) | `:100-110` (`(b2 & 32) != 0`), consumed as `f20057l = !errorFlag` in `C6490a.java:338` |
| 6 | `0x40` | **payload is AES-256-CTR encrypted** | `:128` (`f20027h = (b2 & 64) != 0`), `:228` |
| 0-3 | `0x0F` | transport/type nibble (written from argument `i10`, always `0` in the FitCloud path) | `:170-172` |

An ACK frame is exactly 8 bytes: `AB | 10|20 | 00 00 | 00 00 | seqHi seqLo`
(`C6489d.java:100-110` requires `bArr[2..5] == 0`; `m12334a` builds it with `payload = null`).

Re-assembly across BLE writes: `m12338b` appends chunks and only validates CRC once
`len == headerLen` (`:57-84`), so frames may be split arbitrarily across GATT notifications.

**Confirmed.**

### 3.1 CRC

`CRCUtil.checkCRC` / `calcCrc16` — `com/topstep/wearkit/base/utils/CRCUtil.java:26-45`, table
`CRCUtilKt.CRC16_TABLE` (`com/topstep/wearkit/base/utils/CRCUtilKt.java:20`).

```java
int next(int crc, byte b) { return (crc >> 8) ^ CRC16_TABLE[(b ^ crc) & 0xFF]; }
crc = 0; for (b : plaintextPayload) crc = next(crc, b);
```

Table starts `0x0000, 0xC0C1, 0xC181, 0x0140, 0xC301, …` ⇒ **CRC-16/IBM ("ARC", poly 0x8005
reflected 0xA001), init 0x0000, no final xor, no reflection of bytes, MSB-first field on the wire.**
Verified numerically against the decompiled table. **Confirmed.**

Important: CRC covers **plaintext only** and is placed in the header *before* encryption
(`C6489d.java:141-172`), while on receive the CRC is checked on the **decrypted** payload
(`:83` calls `checkCRC(m12339b(), …)` and `m12339b()` decrypts at `:228`). **Confirmed.**

### 3.2 ACK / retry behaviour

`com/topstep/fitcloud/sdk/internal/protocol/serialization/C6490a.java:274-350` (receive task) and
`:427-500` (send task):

* Every received data frame is acknowledged by the phone with `AB | 10 | 0000 | 0000 | seq`
  (OK) or `AB | 30 | …` (CRC/parse error).
* The sender waits for an ACK whose sequence id equals its pending id; a mismatch is logged as
  *"receive ack error:sequenceId except %d but %d"* (`:343`).
* Receive idle timeout is **10 s**; on timeout the phone sends a failure ACK for the last sequence id
  to unblock the watch (`:290-306`).
* Per-operation timeout for a sync response is **15 s** (`C6626q.java:176`).

## 4. Application-layer encryption

`com/topstep/fitcloud/sdk/util/Aes256CtrUtil.java` — key derivation at `:117-145`, keystream at
`:62-115`, IV construction at `:49-60`.

### 4.1 Key (32 bytes, AES-256)

```java
// setEncryptedKeyAndIv(String userId, String address /*MAC "AA:BB:..."*/)
byte[] user = new byte[32];                                   // zero-padded
System.arraycopy(userId.getBytes(UTF_8), 0, user, 0, min(len, 28));
byte[] mac = new byte[6];   // 6 hex octets parsed from address            (:126-131)
byte[] mask = {77, 74, 66, 84, 85, -86, -91, 90};             // 0x4D 0x4A 0x42 0x54 0x55 0xAA 0xA5 0x5A  = "MJBTU\xAA\xA5Z"
for (i = 0; i < 32; i++)
    key[i] = (i < 6 ? mac[i] : 0) ^ (user[i] ^ mask[i % 8]);   // :141
```

### 4.2 IV (16 bytes)

```java
iv[0..6] = { 0xD4, 0xEF, 0xF0, 0xD3, 0xF4, 0xE5, 0xF0 };      // :51-57 (constants in C6639a:1129/205/226/1108, InterfaceC4563a:364)
iv[7..12] = MAC[0..5];                                        // :58-63
iv[13]    = 0xA1;  iv[14]=0;  iv[15]=0;                       // :64-66  (14/15 later overwritten by counter)
```

### 4.3 Keystream — **non-standard CTR**

```java
iv[14] = (counter >> 8) & 0xFF;  iv[15] = counter & 0xFF;      // :82-83, counter = frame seq id
block  = AES/ECB/NoPadding.encrypt(key, iv);                   // :93-95   (one 16-byte block!)
out[i] = data[i] ^ block[i % 16];                              // :100-102 ← repeats the SAME block
```

So it is **not** real CTR: the keystream block is *not* incremented inside a payload, it is reused
for every 16-byte slice. The counter only changes per frame (from the frame's sequence id).
**Confirmed** from code; unusual but trivially reproducible.

### 4.4 When encryption is on

* The **watch decides**: receive path sets `f20027h` from header bit 6 (`C6489d.java:128`); the
  send path mirrors that bit (`:172`).
* `m12336a` clears it for specific packets (`payload[0]==3 && (payload[2]==17 || 19)`, `:150-153`).
* The key is installed unconditionally before connecting (`C6474d.java:875`), so a device that never
  sets bit 6 is simply used in plaintext.
* Logcat prints the key/IV/keystream in plain text
  (`Aes256CtrUtil.java:86-114`, tag `Aes256CtrUtil`) — useful to validate a capture without
  implementing anything.

### 4.5 What cannot be determined statically

* **Which `userId` string the app passes** on a given install. It is the account/device user id from
  `com/transsion/data` (`DailyActiveData.userId`, `AbstractC7289b.m16352x()`); whether it is empty
  for a not-logged-in user is **Unknown** (affects whether decryption needs any account value at all).
  The 32-byte key with an empty `userId` would be `mac[i] ^ mask[i]` — decodable offline.
* Whether the 6R sets bit 6 at all. → capture test in §11.

## 5. Inner layer: command + TLV

`com/topstep/fitcloud/sdk/internal/protocol/C6487b.java` (frame payload) and `C6488c.java` (TLV).

```
payload:
 offset 0     1 byte   cmdId
 offset 1     1 byte   high nibble = number of TLVs (send path always writes 0), low nibble unused
 offset 2..   TLVs, back-to-back:
        +0   1 byte   keyId
        +1   2 bytes  data length, uint16 big-endian
        +3   n bytes  data
```

Parse: `C6487b.java:62-84` (`i10 = (bArr[1] >> 4) & 15`, then walks TLVs by their declared length);
build: `C6487b.java:47-53` + `C6488c.java:51-61`. **Confirmed.**

A logical command is `FcProtocolPacket(cmdId, keyId, keyData)` (`protocol/FcProtocolPacket.java`) —
the pair `(cmdId, keyId)` is the command identity; one frame may carry several keys of the same cmdId
(that is how `(5,7)/(5,48)/(5,8)` responses are multiplexed).

## 6. Command catalogue (FitCloud v2) — what matters for health data

| cmdId | keyId | Direction | Meaning | Payload | Evidence | Confidence |
|---|---|---|---|---|---|---|
| 2 | 1 | → watch | **set time** | 4 bytes packed local datetime (§7.1) | `C6639a.java:1470-1472` | Confirmed |
| 2 | 38 | ← watch | **"please send me the time"** | – | `C6597j.java:437-438` | Confirmed |
| 2 | 55 → 56 | ↔ | device info / feature mask | – | `C6594g.java:862` | Confirmed |
| 2 | 57 | → | leave sleep-monitor mode before syncing (fire & forget) | – | `C6594g.java:852-854` | Confirmed |
| 2 | 82 → 83 | ↔ | dial push info | – | `C6602o.java:1312` | Confirmed |
| 5 | **1** | → watch | **start history sync of one data type** | 1 byte = type (§8) | `C6626q.java:186` | Confirmed |
| 5 | **7** | ← watch | sync accepted (handshake) | – | `C6626q.java:73-76` | Confirmed |
| 5 | **48** (`0x30`) | ← watch | **sync data chunk** (concatenated bytes) | block(s) per §9 | `C6626q.java:82-90` | Confirmed |
| 5 | **8** | ← watch | sync finished, total byte count | int32 LE | `C6626q.java:95-110` | Confirmed |
| 5 | **32** | → watch | sync verify result | 1 byte `0=ok`, `1=mismatch` | `C6626q.java:108` | Confirmed |
| 5 | 33 → 34 | ↔ | today-total snapshot (type 255) | – | `C6594g.java:837` | Confirmed |
| 5 | 69 | → | start/stop real-time sport session | 11 bytes (§10) | `C6639a.java:2761-2769` | Confirmed |
| 5 | 71 | → | real-time workout data | 24+ bytes | `C6594g.java:690-708` | Confirmed |
| 2 | const `r2` → `s2` | ↔ | resting-heart-rate sync (type 254) | – | `C6594g.java:837` | Confirmed (const value not resolved) |
| 8 | 57 | → | world clock list (carries TZ offset) | see §2 step 9 | `C6602o.java:2171-2225` | Confirmed |
| 1 | 1 → 2 | ↔ | enter DFU | – | `C6602o.java:1316` | Confirmed |
| 8 | 79→80, 81→82 | ↔ | contact images | – | `C6446d.java:636,660` | Confirmed |

Several keyIds are stored as obfuscated constants (`C6639a.f21839i2`, `f21902r2`, …) because they
are above `0x7F` and were emitted as `byte` literals; their numeric values can be read from the
`C6639a` field initialisers (e.g. `f21643H2 = -17` ⇒ `0xEF`).

### 6.1 Health-data types (`FcSyncDataType`)

`com/topstep/fitcloud/sdk/p154v2/model/data/FcSyncDataType.java:21-44`:

```
1=STEP  2=SLEEP  3=HEART_RATE  4=OXYGEN  5=BLOOD_PRESSURE  6=RESPIRATORY_RATE
7=ECG   10=GPS   16=SPORT      17=TEMPERATURE  18=PRESSURE  19=GAME  20=MOOD
21=VITALITY  22=SLEEP_SCORE
131=HEART_RATE_MEASURE  132=OXYGEN_MEASURE  133=BLOOD_PRESSURE_MEASURE
134=RESPIRATORY_RATE_MEASURE  145=TEMPERATURE_MEASURE  146=PRESSURE_MEASURE
254=HEART_RATE_RESTING  255=TODAY_TOTAL_DATA
```
Order used by the app when it syncs everything: `{1,2,3,4,5,6,16,7,17,18,19,20,10,131,132,133,134,145,146,254,255}`
(`FcSyncDataType.java:75`). **Confirmed.**

## 7. Timestamp encodings (this is where the timezone trap is)

### 7.1 4-byte "minute precision" datetime — used for step/sleep/sport block headers and time sync

Decode: `C6639a.java:2184-2196`; encode: `C6639a.java:2169-2182`.

```
b0: bits 7..1 = year - 2000 (7 bits, 0..127 ⇒ 2000..2127), bit0 = month bit3
b1: bits 7..5 = month bits 2..0  ⇒ month = ((b0&0x01)<<3 | b1>>5), 1-based after -1 for Calendar
    bits 4..0 = day (1..31)
b2,b3: uint16 big-endian = minutes since local midnight
```

* **No seconds.** Resolution is 1 minute.
* **No timezone, no UTC.** Values are *local wall-clock* as configured on the phone/watch.
  Evidence: the encoder reads `Calendar.getInstance()` (default TZ) fields and writes them raw
  (`C6639a.java:2169-2182`), and the decoder feeds them into a `GregorianCalendar` in the default TZ
  (`:2184-2196`). **Confirmed.**
  ⇒ Consequence for Health Connect: we must attach the *phone's* zone offset for the day, and we
  cannot distinguish a DST-shifted hour from a watch-clock error. See `03_data_model.md` §6.

### 7.2 4-byte "second precision" datetime — used for HR/SpO₂ *measure* items

Decode `C6639a.java:1357-1372`, encode `C6639a.java:2169-2182`:

```
b0: bits 7..2 = year-2000, bits 1..0 = month bits 3..2
b1: bits 7..6 = month bits 1..0 ; bits 5..1 = day ; bit0 = hour bit4
b2: bits 7..4 = hour bits 3..0 ; bits 3..0 = minute bits 5..2
b3: bits 7..6 = minute bits 1..0 ; bits 5..0 = second
```
Also **local time, no zone**. **Confirmed.**

### 7.3 Item timestamps

Individual samples normally carry **no timestamp**: the data block header gives the start and the
interval, and item *i* is at `start + i*interval` (`C6641b.java:41-43`, `m13445a()`). Only the
"new" sleep encoding and the "measure" variants carry per-item datetime (§9). **Confirmed.**

## 8. Data-sync session flow (history upload)

`com/topstep/fitcloud/sdk/p154v2/operation/C6626q.java` + `protocol/data/C6641b.java`:

```
phone  --(5,1)[type]------------------------------------------>  watch
phone  <---------------------------(5,7)  accepted -------------  watch      (:73)
phone  <----(5,48) chunk, (5,48) chunk, … (each is raw bytes) ---  watch      (:82)
phone  <---------------------------(5,8) [int32 LE totalLen] --  watch      (:95)
phone  --(5,32)[0] if sum(chunks)==totalLen else [1]---------->  watch      (:108)
```
Any deviation/timeout aborts with `FcSyncTerminateException` (`:78-80`, `:105-107`).
**Confirmed.**

### 8.1 Block header inside the concatenated chunk stream

`protocol/data/C6641b.java:70-84` (`m13442a`) — parsed at offset 0 of every block:

```
0  2  item count       uint16 BE
2  4  block start      §7.1 packed datetime
6  2  interval         uint16 BE — MINUTES, except for types 7 (ECG) and 16 (SPORT) where it is SECONDS
       (:78-82)
```
then `count` items of fixed size, where the size comes from the type's decoder
(`AbstractC6661t.mo13446a()`):

| type | item size | decoder | note |
|---|---|---|---|
| 1 STEP | 2 / 6 / 8 | `decode/C6660s.java:32` | size depends on device features (steps only / +dist+cal / +sportDuration) |
| 2 SLEEP | 1 (old) or 5 (new) | `decode/C6655n.java:93` (`f22037l = z6 ? 5 : 1`) | |
| 3 HEART_RATE | 1 or 5 | `decode/C6646e.java:19`, `C6647f.java:22` | |
| 4 OXYGEN | 1 or 5 | `decode/C6649h.java:19`, `C6650i.java:22` | |
| 17..20, 5, 6 | various | `C6642a … C6658q` | out of scope for this project |

Item timestamps = `start + index*interval` (`C6641b.java:41-43`, `:126`), except when the decoder
ignores it and parses a per-item datetime (sleep-new, HR/SpO₂ measure).

Clock-drift guard: items newer than *now* are dropped (`AbstractC6661t.java:25`:
`f22050a = now (+15 min in debug)`; each decoder compares `itemTs <= f22050a`).

## 9. Item payload layouts (bytes, as decoded by the SDK)

### 9.1 STEP — `decode/C6660s.java:40-65`

```
size 2 (features: steps only):
  0  2  steps    uint16 BE
size 6:
  0  2  steps       uint16 BE
  2  2  distance    uint16 BE  →  FcStepData.distance = raw / 100000.0  (⇒ raw unit = 1 cm, value = km)
  4  2  calories    uint16 BE  →  FcStepData.calories = raw / 1000.0    (⇒ raw unit = 1/1000 kcal)
size 8:
  + 6  2  sportDuration uint16 BE, unit = MINUTES (multiplied by 60 when it becomes WKActivityItem, C6925e.java:399)
```
Sanity check: `(int)` cast of `distance` (km)×1000 m/km ⇒ app stores metres; `calories` ⇒ kcal
(`C6925e.java:399`, `C6082p.java:228-231`). **Confirmed** (units), **Likely** (raw unit names).

### 9.2 HEART_RATE — `decode/C6646e.java` (interval form) / `C6647f.java` (measure form)

```
interval form (size 1):
  0  1  bpm      uint8  (0 ⇒ sample discarded, C6646e.java:24)
measure form (size 5):
  0  4  datetime §7.2
  4  1  bpm      uint8  (0 ⇒ discarded)
```

### 9.3 OXYGEN (SpO₂) — `decode/C6649h.java` / `C6650i.java`

Identical shape to HR: 1 byte %SpO₂ (interval form) or 4-byte datetime + 1 byte %SpO₂ (measure form).

### 9.4 SLEEP

Two mutually exclusive encodings, selected by a device feature flag (`C6655n.java:28-33`):

**Old (3 stages), item size 1 — `C6655n.java:188-200`**
```
0  1  stage   uint8, valid 1..3 (4 accepted if the device supports REM)
     1=DEEP 2=LIGHT 3=SOBER(awake) 4=REM     (FcSleepItem.STATUS_*, model/data/FcSleepItem.java:16-19)
timestamp = blockStart + index*interval        (interval is normally 1 minute)
```
**New (per-minute with explicit time), item size 5 — `C6655n.java:163-186`**
```
0  4  datetime §7.1 (minute resolution)
4  1  stage   uint8, valid 0..4 ; 0 is remapped to 3 (awake) at :179
```
Segments are then merged from consecutive equal stages, gaps ≤ 15 min are absorbed, a gap > 15 min
becomes an AWAKE segment (`decode/C6656o.java:74-118`, constant `f22038a = 300000` ms).
Day bucketing: samples at/after 20:00 belong to the *next* day (`C6655n.java:100-112`).
**Confirmed.**

Stage mapping to the app model: `FcSleepItem 1(DEEP)→2, 2(LIGHT)→1, 4(REM)→3, 3/0(SOBER)→0`
(`wearkit/fitcloud/ability/base/C6925e.java:323-333`).

### 9.5 TODAY_TOTAL (type 255) — `C6925e.java:363-374`

`FcTodayTotalData`: steps, calories, distance (raw/1000), sportDuration (minutes×60). Used to
reconcile today's counters; the app merges it with the per-bucket activity using max() per field
(`wearkit/apis/util/WKActivityHelper.java:169-190`).

### 9.6 SPORT (workouts, type 16) — partial

Block interval field is in **seconds** for type 16 (`C6641b.java:78-82`). The record layout is decoded
in `protocol/data/C6640a.java` (`toSport()`), mapping into `WKSportRecord`
(`C6925e.java:520-560`) with per-item `duration/distance/calories` and a heart-rate list.
Full byte map: **not yet traced** — it is the largest remaining gap, but workouts are optional for a
first Health Connect release (see `05_mapping.md` when written).

## 10. Real-time workout control (out of scope, recorded for completeness)

`(5,69)` payload 11 bytes: `[0..1] uint16 BE`, `[2] byte`, `[3..6]` §7.1 datetime, `[7..10]` int32 LE
(`C6639a.java:2761-2769`); `startSportRealTime(t, type)` passes `(t, type, 1, 0)` and
`stopSportRealTime(t)` passes `(t, 0, 0, 0)` (`C6594g.java:725,731`). The meaning of each field is not
fully provable without a capture.

## 11. Confidence summary and open questions

| Item | Status |
|---|---|
| Frame header/flags/CRC/AES | **Confirmed (code)** — high confidence, directly implemented in `C6489d` |
| Seq id = ACK id = AES counter | **Confirmed (code)** |
| GATT UUIDs | **Confirmed (code)** |
| MTU 515, batch = MTU-3, CCCD on `ff03` | **Confirmed (code)** |
| Sync session flow (5,1)/(5,7)/(5,48)/(5,8)/(5,32) | **Confirmed (code)** |
| Step/HR/SpO₂/sleep item layouts | **Confirmed (code)**; unit *names* (cm, 1/1000 kcal) are `Likely` |
| Local-time, minute-resolution timestamps | **Confirmed (code)**; whether the watch itself keeps a correct local clock is `Unknown` |
| AES enabled on a stock 6R | **Unknown** — needs capture |
| Which `userId` string feeds the key | **Unknown** — needs capture or a known-plaintext test |
| SPORT record layout | **Unknown** (not traced) |

### Captures that would resolve everything (in priority order)

1. **10 s of an idle-but-connected link.** Confirms `0xAB` framing, MTU, seq-id increments, and
   whether bit 6 (encrypted) is set for `(2,38)`/`(2,1)` time exchange.
2. **One full `syncData(STEP)`** with the app open: shows the exact `(5,1)/(5,7)/(5,48)/(5,8)/(5,32)`
   cadence, chunk sizes, and item size (2/6/8) for the 6R.
3. **Walk exactly 100 steps, then sync.** Ground truth for the step decoder: if one bucket says 100,
   and the raw first two bytes are `00 64`, the layout is proven end-to-end (this is the single most
   valuable capture for `04_validation.md`).
4. **Sleep night capture** with a known bed/wake time: resolves old vs new sleep encoding (item size
   1 vs 5) and the stage codes actually used by the 6R.
5. **HR capture** with a manual spot measurement at a known minute: proves interval form vs measure
   form and the `bpm` byte.
6. If bit 6 is ever set: capture **with `adb logcat -s Aes256CtrUtil`** in parallel — the SDK prints
   `key`, `iv` and the resulting keystream (`Aes256CtrUtil.java:86-114`), which lets us verify our
   key derivation without guessing the `userId`.
