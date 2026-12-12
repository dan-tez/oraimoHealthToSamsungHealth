# 01 — Orientation

Source root for all citations: `./decompiled/sources/`.
Confidence tags: **Confirmed** = read directly from decompiled code, **Likely** = strong inference
with a named deciding test, **Unknown** = not determinable statically.

---

## 1. App identity and manifest facts

| Fact | Value | Evidence |
|---|---|---|
| Package / applicationId | `com.transsion.oraimohealth` | `decompiled/resources/AndroidManifest.xml:6` |
| versionName / versionCode | `2.1.0` / `90` | `com/transsion/oraimohealth/BuildConfig.java:8-9` |
| minSdk / targetSdk | 26 / 36 | `decompiled/resources/AndroidManifest.xml:10-11` |
| Build flavour | `OFFICIAL=true`, `PUBLISHING_PLATFORM="Google Play"` | `com/transsion/oraimohealth/BuildConfig.java:5-7` |
| BLE permissions | `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`, legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` | `AndroidManifest.xml` uses-permission block |
| Health Connect perms | `WRITE_STEPS`, `WRITE_DISTANCE`, `WRITE_ACTIVE_CALORIES_BURNED`, `WRITE_HEART_RATE`, `WRITE_RESTING_HEART_RATE`, `WRITE_SLEEP`, `WRITE_OXYGEN_SATURATION` | `AndroidManifest.xml` uses-permission block |
| HC dependency | `androidx.health.connect:connect-client` (proto + external-protobuf licence files in APK) | `META-INF/androidx/health/connect/connect-client-*/LICENSE.txt` |
| Companion device service | **absent** — no `android.companion.CompanionDeviceService` in manifest | grep of `AndroidManifest.xml` |
| Persistent-connection mechanism | foreground service + job "keeplive" (`keeplive.LocalService`, `keeplive.OraimoJobService`), plus `DataUploadService` | `AndroidManifest.xml` |

**Confirmed** for all rows above.

Note for task 6: the vendor app does *not* use `CompanionDeviceService`; it keeps a foreground
service alive instead. Your scaffolded CDM approach is therefore a design change, not a port —
worth knowing, because the watch's firmware may expect an immediate reconnect-on-disconnect.

## 2. Which protocol stack the Watch 6R uses

`com/transsion/data/model/enumeration/DeviceTypeEnum.java` is the product catalogue; each entry is
`(enumName, ordinal, productCode, displayName, productType, brand, developer[, category])`.

```
:126  OSW_823 = new DeviceTypeEnum("OSW_823", 10, "OSW-823", "oraimo Watch 6R", 1, "TS-2G", "MOY", str);
:197  OSW_823_PK = new DeviceTypeEnum("OSW_823_PK", 78, "OSW-823_PK", "oraimo Watch 6R", 1, "TS-2G", "MOY", str);
```
→ Watch 6R = product code **`OSW-823`**, family `TS-2G`, developer tag `MOY`. **Confirmed.**

Why `TS-2G` means the TopStep stack:

* `com/transsion/p165ts/util/AbstractC7474e.java:54-58` is the only place that maps a product code
  to an SDK:
  ```java
  public static WKDeviceType m17392b(String str) {
      if (Objects.equals(str, "OSW-850H")) return WKDeviceType.FLY_WEAR;
      return (Objects.equals(str, "OSW-816N") || Objects.equals(str, "OSW-816N_FL"))
          ? WKDeviceType.PROTO_TB : WKDeviceType.FIT_CLOUD;   // ← default
  }
  ```
  `OSW-823` is not special-cased ⇒ **FitCloud**. **Confirmed (code).**
* `com/transsion/p165ts/util/AbstractC7480k.java:59-76` registers exactly three TopStep stacks:
  `WKFitCloudKit`, `WKFlyWearKit`, `WKProtoTbKit` — all with `autoSetTime = false`
  (`:62, :68, :72`). The app sets the clock itself (see `02_ble_protocol.md` §5).
* `developer = "MOY"` is **not** a protocol: the only `moy` code in the APK is a log directory
  string in `tf/C12482g.java:177` (`…/moy/g`) plus an empty `com/transsion/moy/BuildConfig.java`.
  `TS-2G` (brand) selects the SDK, `MOY` is only used in help-desk URLs
  (`com/transsion/oraimohealth/module/common/CommonWebActivity.java:190`). **Confirmed.**

**Residual risk:** the whole app funnels TS devices through FitCloud, but the watch could conceivably
speak FlyWear/ProtoTb and be selected by advertisement data at bind time.
Deciding test (needs capture): open the snoop log and look for frames beginning `AB`. If the first
byte of every watched→phone write-burst is `0xAB`, FitCloud is confirmed and the rest of
`02_ble_protocol.md` applies. FlyWear/ProtoTb do not use the `0xAB` magic.

## 3. Package structure and obfuscation level

15,806 decompiled Java files. Obfuscation is **R8/ProGuard with renamed packages and classes, but
library/SDK packages were kept** (`-keep` rules for public SDK surface).

| Layer | Path | Files | Notes |
|---|---|---|---|
| App (Transsion) | `com/transsion/**` | 953 | feature-by-feature MVVM: `module/{home,device,sport,account,mine,payment,mall,launch}` |
| App data layer | `com/transsion/data/**` | 137 | greenDAO entities + DAOs + converters (see `03_data_model.md`) |
| HC / Strava bridges | `com/transsion/third/{healthconnect,strava}` | small | vendor's own HC writer |
| BLE stack #1 (Watch 6R) | `com/topstep/{wearkit,fitcloud,flywear}` | 892 + 423 + 251 | TopStep "wearkit" umbrella + 3 protocol adapters |
| BLE stack #2 | `com/sjbt/sdk` | 66 | ShenJu |
| BLE stack #3 | `com/zhapp/ble`, `com/transsion/p166zh/**` | 403 | ZH/JL |
| BLE stack #4 | `com/p167yc/utesdk`, `com/transsion/ute/**` | 292 | UTE |
| BLE stack #5 | `com/crrepa/**` | 799 | Crrepa (DFU + legacy) |
| BLE stack #6 | `com/realsil/sdk`, `com/sifli`, `com/bluetrum`, `com/jieli`, `com/actions/ibluz` | 316+43+22+24+34 | mostly OTA/DFU |
| Transport | `com/polidea/rxandroidble3/**` | ~600 | RxAndroidBle 3 — **all** TopStep GATT work goes through this |
| GATT owner (raw) | 18 classes implement `BluetoothGattCallback`; 27 reference `onCharacteristicChanged`; 32 `writeCharacteristic`; 19 `requestMtu` | | only in the *non*-TopStep stacks + RxAndroidBle internals |
| Obfuscated remainder | 511 packages `p000…`–`p641…` + 2-letter packages (`ac`,`ad`,…,`zm`) | ~7,000 | R8-renamed app/kotlin-glue classes |

**Confirmed** (counts from `find`/`grep`). Level of obfuscation: **high but not hostile** —
identifiers are gone, string constants (UUIDs, URLs, log tags) and Kotlin `@Metadata`
annotations survive, which is why this analysis is possible.

## 4. Where the BLE code actually is (task-1 search results)

TopStep/FitCloud does **not** touch `BluetoothGatt` directly; it uses RxAndroidBle. The relevant
layers, in call order:

| Layer | File | What happens |
|---|---|---|
| Kit registration | `com/transsion/p165ts/util/AbstractC7480k.java:59-76` | builds `WKFitCloudKit`/`FlyWear`/`ProtoTb` |
| UUIDs per protocol | `com/topstep/fitcloud/sdk/internal/C6474d.java:700-705` | service `000001ff-…`, write `ff02`, notify `ff03` |
| Connect pipeline | `com/topstep/wearkit/base/internal/C6828a.java:14452…` (`m14452a`), `:1615` | discover → MTU → CCCD → connection object |
| MTU request | `com/polidea/rxandroidble3/internal/operations/C6113n.java:41` → `gatt.requestMtu(515)`; batch size = `mtu - 3` at `C6828a.java:981` | |
| CCCD notify enable | `com/topstep/wearkit/base/internal/C6828a.java:913-923` → `setupNotification(notifyChar, 1)` | |
| Frame reassembly + CRC | `com/topstep/fitcloud/sdk/internal/protocol/C6489d.java` | `0xAB` header, CRC16, AES-CTR |
| Frame dispatch to commands | `com/topstep/fitcloud/sdk/internal/protocol/C6487b.java` (cmd + TLV list), `C6488c.java` (TLV) | |
| Data-sync engine | `com/topstep/fitcloud/sdk/p154v2/operation/C6626q.java`, `protocol/data/C6641b.java` | request/response state machine |
| Per-type decoders | `com/topstep/fitcloud/sdk/p154v2/protocol/data/decode/C6642a…C6664w.java` (23 files) | byte → model |
| SDK → wearkit model | `com/topstep/wearkit/fitcloud/ability/base/C6925e.java:323-520` | unit normalisation |
| wearkit model → app DB | `com/polidea/rxandroidble3/internal/connection/C6082p.java:219-320` (activity), `p423pi/C11575i.java:785-845` (sleep), … | app persistence |
| App DB → Health Connect | `com/transsion/oraimohealth/manager/AbstractC7382j0.java:74-517` | vendor's own HC writer |

Non-TopStep stacks (relevant only if the Watch 6R turns out not to be FitCloud):
`com/zhapp/ble/BluetoothService.java`, `com/zhapp/ble/BerryRingService.java`,
`com/actions/ibluz/device/bluzdevice/BluzDeviceBle.java`, `com/transsion/ute/…`,
`com/realsil/sdk/…` — each has its own `BluetoothGattCallback`.

**Confirmed.**

## 5. Module walkthrough relevant to your goal

* `module/home/**` — Steps / HR / Sleep / SpO₂ / Distance / Calorie detail screens; they read the
  greenDAO tables `DAILY_ACTIVE_DATA`, `DAILY_HEART_RATE`, `DAILY_SLEEP`,
  `DAILY_BLOOD_OXYGEN` via `com/transsion/data/database/C7267o.java` etc.
* `module/device/bind/**` — scan/QR bind flow; `ScanQRCodeActivity.java:120-147` converts a scanned
  QR payload into a `DeviceTypeEnum` (this is how the app learns "OSW-823" without trusting the
  advertised name).
* `manager/**` — devices/sync coordination; `AbstractC7382j0.java` is the Health Connect + Strava
  uploader (gated on a 5-minute minimum interval, `AbstractC7382j0.java:551-556`).
* `keeplive/**` — foreground service keeping the GATT link alive.
* `com/transsion/data/database/**` — thin DAO facade over greenDAO; entity classes in
  `com/transsion/data/model/table/*.java`.

## 6. Open questions (task 1)

1. Does the Watch 6R actually advertise/negotiate FitCloud? → capture any write burst; `0xAB` magic
   confirms.
2. Does the 6R send a device-specific "product/version" packet that the app uses to pick the
   FitCloud *feature mask*? (`FcDeviceInfo.features`, `isSupportFeature(int)` at
   `com/topstep/fitcloud/sdk/p154v2/features/C6594g.java:713`). This mask decides whether
   sleep-stage sync, SpO₂, etc. use the "new" (5-stage, per-minute) or "old" (3-stage) encoding —
   see `02_ble_protocol.md` §7. Capture with the watch fully logged in once to resolve.
3. Is anything on the GATT link gated on the app having talked to Oraimo's server (e.g. a token
   sent in a packet)? Static reading says no — the only server-derived value that reaches the radio
   is the `userId` used for the AES key (`Aes256CtrUtil.setEncryptedKeyAndIv`, §4 of
   `02_ble_protocol.md`) — but that has to be verified from a capture, since it determines whether
   decryption works offline.
