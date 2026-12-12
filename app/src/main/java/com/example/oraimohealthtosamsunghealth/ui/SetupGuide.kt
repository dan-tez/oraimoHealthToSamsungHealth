package com.example.oraimohealthtosamsunghealth.ui

/**
 * The setup flow, as data.
 *
 * Kept out of the composables so the exact wording is reviewable, testable and reusable
 * (e.g. to export a printable setup sheet). Every step says what to DO, what you should SEE if it
 * worked, and what to do if it did not.
 */
data class SetupStep(
    val index: Int,
    val title: String,
    val subtitle: String,
    val actions: List<String>,
    val expect: String,
    val ifItFails: String? = null,
    val optional: Boolean = false,
)

object SetupGuide {

    val intro = """
        This app copies your oraimo Watch 6R's own health data into Android Health Connect, so that
        Samsung Health can read it.

        How it works, in one paragraph: your watch stores steps, heart rate, sleep and SpO2 on the
        device. The oraimo Health app downloads them over Bluetooth and keeps them in a local
        database. This app speaks the same Bluetooth protocol directly to the watch and writes what
        it receives into Health Connect. Nothing is uploaded anywhere: no account, no login, no
        oraimo servers. The protocol was mapped from the oraimo Health 2.1.0 APK on this device
        (see the analysis/ folder of the project) and every byte layout used here is documented
        there.
    """.trimIndent()

    /** What this app deliberately does not do — stated up front so nothing is a surprise later. */
    val limits = listOf(
        "It does not log in to oraimo and does not talk to oraimo servers.",
        "It does not modify or replace the oraimo Health app; you can keep using it.",
        "Only one of the two apps can hold the Bluetooth connection at a time. This app will ask " +
            "the watch itself for data, so oraimo Health must not be connected while a sync runs.",
        "Workouts are experimental: the sport-record layout was not fully mapped from the APK.",
        "Historical data is limited by what the watch still holds (usually the last few days).",
    )

    val steps: List<SetupStep> = listOf(
        SetupStep(
            index = 1,
            title = "Turn on Health Connect",
            subtitle = "The storage Samsung Health reads from",
            actions = listOf(
                "Open the Play Store and install/update \"Health Connect by Android\" if it is not " +
                    "already part of your system settings.",
                "On Android 14+ it lives in Settings → Security & privacy → Privacy → Health Connect.",
                "Open it once and accept the intro screen, then come back here.",
            ),
            expect = "This screen shows a green \"Available\" badge.",
            ifItFails = "If it says \"Update required\", update Health Connect from the Play Store and " +
                "reopen this app. If it says \"Not supported\", your Android version is below 8.0 " +
                "or the ROM has no Health Connect provider — this app cannot work without it.",
        ),
        SetupStep(
            index = 2,
            title = "Grant write permissions",
            subtitle = "One permission per data type, nothing else",
            actions = listOf(
                "Tap \"Choose data to write\" and grant only the types you want to see in Samsung " +
                    "Health (steps, calories, distance, heart rate, resting heart rate, sleep, SpO2).",
                "All permissions are WRITE-only. This app never reads your health history.",
            ),
            expect = "Every type you enabled is listed with a green tick.",
            ifItFails = "If the dialog does not appear, Health Connect is not installed/enabled — " +
                "go back to step 1. Android may also block permissions while the screen is locked.",
        ),
        SetupStep(
            index = 3,
            title = "Allow Bluetooth access",
            subtitle = "\"Nearby devices\" — needed to talk to the watch",
            actions = listOf(
                "Tap \"Allow Bluetooth\" and accept the Nearby devices permission.",
                "Make sure Bluetooth is switched on and the watch is within ~2 m.",
            ),
            expect = "The Bluetooth row turns green and the watch appears in the scan list.",
            ifItFails = "On Android 11 and older the dialog asks for Location instead — that is " +
                "normal, the system requires it for any BLE scan.",
        ),
        SetupStep(
            index = 4,
            title = "Release the watch from oraimo Health",
            subtitle = "Only one app can hold the connection",
            actions = listOf(
                "Open oraimo Health, go to Device and switch OFF \"Auto sync\"/\"Background sync\" " +
                    "if such a switch exists.",
                "Then close oraimo Health from the recent-apps screen (swipe it away).",
                "Do NOT unpair or forget the watch in Bluetooth settings — this app connects to the " +
                    "watch directly, and unpairing only loses your watch settings.",
            ),
            expect = "oraimo Health is not running in the background.",
            ifItFails = "If oraimo Health reconnects by itself, force-stop it: Settings → Apps → " +
                "oraimo Health → Force stop. You can start it again any time; it reconnects " +
                "automatically the next time you open it.",
        ),
        SetupStep(
            index = 5,
            title = "Pick your watch",
            subtitle = "Identify the device we are allowed to talk to",
            actions = listOf(
                "Tap \"Scan for watch\" and choose the device named like \"OSW-823\" / \"Watch 6R\" " +
                    "(the model code is printed on the watch's About screen).",
                "If it does not appear: wake the watch, raise your wrist, then scan again.",
                "If you prefer, type the Bluetooth address by hand — oraimo Health shows it under " +
                    "Device → About (format AA:BB:CC:DD:EE:FF).",
            ),
            expect = "The watch is listed as \"oraimo Watch 6R (OSW-823)\" with its address saved.",
            ifItFails = "A watch that is already connected to another phone will not advertise. " +
                "Disconnect it there first.",
        ),
        SetupStep(
            index = 6,
            title = "Test the connection",
            subtitle = "Handshake, clock check, no data is written yet",
            actions = listOf(
                "Tap \"Test connection\". Keep the watch on your wrist and the screen awake.",
                "This performs only the handshake: connect, negotiate MTU, subscribe to " +
                    "notifications, and answer the watch's clock question.",
            ),
            expect = "Within ~15 s: \"Connected, protocol answered, clock offset 0-2 s\". " +
                "The offset is stored and subtracted from all future timestamps.",
            ifItFails = "If it times out, the watch is probably still talking to oraimo Health — " +
                "force-stop it (step 4) and retry. If it connects but gets no answer, your watch " +
                "firmware may use a different protocol generation; please export the log from " +
                "Settings → Share diagnostics.",
        ),
        SetupStep(
            index = 7,
            title = "First sync (dry run)",
            subtitle = "See exactly what would be written before writing it",
            actions = listOf(
                "Charge the watch above 30%. Wear it as usual.",
                "Tap \"Sync now\" with \"Dry run\" on (the default).",
                "Wait 1-3 minutes; the watch uploads its buffered days one type at a time.",
            ),
            expect = "A report like \"steps 187 (2 days), heart rate 2 records / 84 samples, " +
                "sleep 2 sessions, SpO2 0\" with no MISMATCH lines. Nothing has been written yet.",
            ifItFails = "If the report is empty, the watch has no buffered data — walk for a few " +
                "minutes and sync again. If a type is missing, it is probably disabled on the watch " +
                "itself (oraimo Health → Device → Health monitoring).",
        ),
        SetupStep(
            index = 8,
            title = "Turn off dry run and write",
            subtitle = "Now the data goes into Health Connect",
            actions = listOf(
                "Switch \"Dry run\" off in Settings.",
                "Tap \"Sync now\" again and confirm the write.",
            ),
            expect = "The report now says \"written N records\" and Samsung Health shows the data " +
                "under Activity / Sleep after its next refresh.",
            ifItFails = "Records rejected by Health Connect are listed by type in the report. " +
                "The most common cause is a permission you did not grant (step 2).",
        ),
        SetupStep(
            index = 9,
            title = "Show it in Samsung Health",
            subtitle = "Samsung Health reads Health Connect, not this app",
            actions = listOf(
                "Install/open Samsung Health → Settings → Health Connect (\"Connected services\" on " +
                    "some versions) and allow reading the types you wrote.",
                "Reopen Samsung Health; steps and sleep appear within a minute.",
                "Important: if oraimo Health's own Health Connect sync is still enabled, disable it " +
                    "(oraimo Health → Mine → Third-party sync). Otherwise Samsung Health shows both " +
                    "apps' numbers and steps look roughly doubled.",
            ),
            expect = "Samsung Health shows today's steps matching the watch face.",
            ifItFails = "Samsung Health caches aggressively — force-stop it and reopen. If numbers " +
                "are doubled, that is the oraimo Health duplicate described above.",
        ),
        SetupStep(
            index = 10,
            title = "Automatic sync (optional)",
            subtitle = "Sync when the watch is nearby",
            actions = listOf(
                "Tap \"Set up automatic sync\". Android will ask to associate this app with the " +
                    "watch (Companion device).",
                "After that, this app is started whenever the watch comes into range, and syncs at " +
                    "most once every 15 minutes.",
            ),
            expect = "Android shows \"1 companion device\" in Settings → Connected devices.",
            optional = true,
            ifItFails = "Companion device association needs Android 12+. On older versions use the " +
                "manual \"Sync now\" button, or the daily WorkManager job.",
        ),
    )

    val troubleshooting = listOf(
        "Nothing appears in Samsung Health" to
            "Check the report first: if it says \"written 0\", the permissions are missing (step 2); " +
            "if it says \"written N\", Samsung Health has not refreshed — force-stop and reopen it.",
        "Connection times out" to
            "oraimo Health is almost certainly connected. Force-stop it, then retry. The watch only " +
            "accepts one central at a time.",
        "Steps are roughly doubled" to
            "oraimo Health writes to Health Connect too. Disable its third-party sync (step 9).",
        "Timestamps are off by an hour" to
            "This app resolves the timezone offset per record, but if you changed timezone or DST " +
            "shifted after the data was recorded, the watch's local clock is all we have. Re-sync " +
            "after the clock settles; the report shows the drift it measured.",
        "Sleep shows no stages" to
            "Your watch may only report 3 sleep stages (light/deep/awake). That is a device limit, " +
            "not a bug; the session is still written with all stages the watch provided.",
    )
}
