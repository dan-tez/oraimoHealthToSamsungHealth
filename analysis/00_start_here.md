# 00 — Start here (workspace state, scope, blockers)

## What was done

| Step | Result |
|---|---|
| APK found | `/home/dantez/Downloads/oraimo_Health.apk` (91,072,791 bytes) |
| jadx installed | **not present → installed** to `~/.local/opt/` (`bin/jadx`, v1.5.7, build from GitHub release `v1.5.7`) |
| Decompiled to | `./decompiled/` (`sources/` 15,806 `.java` files, `resources/` decoded manifest+res) |
| Decompile flags | `jadx -d ./decompiled --deobf --show-bad-code -j 4` → finished with 64 non-fatal class errors (individual classes that failed to decompile to Java; they remain as stubs/partials) |
| APK identity | `com.transsion.oraimohealth`, versionName **2.1.0**, versionCode **90**, minSdk 26, targetSdk 36 (`decompiled/resources/AndroidManifest.xml:1-8`, `decompiled/sources/com/transsion/oraimohealth/BuildConfig.java`) |

Everything is inside your home folder (`…/AndroidStudioProjects/oraimoHealthToSamsungHealth/`), which is where the Kotlin app will be built (task 6).

## Important reality checks before you read the analysis

1. **`./captures/` does not exist.** There is no `captures/` directory anywhere under `/home/dantez`
   and no `captures/ground_truth.md`. Task 4 (validation against captured packets) and the
   "Confirmed by packet evidence" half of every claim in task 2 **cannot be done yet**.
   Instead, every claim below is tagged `Confirmed (code)` = proven from decompiled source,
   `Likely`, or `Unknown`. See `04_blocked_on_captures.md`.

2. **`--deobf` produced misleading package paths.** jadx moved some obfuscated app classes into
   library packages (e.g. the Transsion FitCloud data-mapping class lives at
   `com/polidea/rxandroidble3/internal/connection/C6082p.java`). The authoritative original name is
   in the `/* JADX INFO: renamed from: … */` comment of each file. Cite those, not the folder.

3. **The app is a multi-SDK shell.** Six different OEM BLE stacks are bundled (TopStep, SJBT, ZH,
   UTE, Realtek, Actions, Crrepa, Sifli, Bluetrum, JieLi). Only one matters for the Watch 6R —
   see `01_overview.md` §2 for the identification and the reasoning.

4. **The app already writes to Health Connect itself** (`android.permission.health.WRITE_*` in the
   manifest, `com/transsion/oraimohealth/manager/AbstractC7382j0.java`). That code is a free,
   fully-sourced reference for task 5 — it tells us exactly which HC record types the vendor
   considered appropriate for each field. It also means *your* app may collide with the vendor
   app's records in Health Connect; see `03_data_model.md` §7.

## Scope compliance

Per your rules: no login bypass, no server calls, no licensing/integrity circumvention was done or
attempted. The only network access performed was downloading the jadx decompiler from GitHub.
Everything below comes from static reading of the APK on disk.
