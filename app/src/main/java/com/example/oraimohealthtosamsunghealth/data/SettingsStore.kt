package com.example.oraimohealthtosamsunghealth.data

import android.content.Context
import com.example.oraimohealthtosamsunghealth.hc.HcType
import java.time.Instant

/**
 * All persistent state of this app. Deliberately SharedPreferences: the data set is ~10 scalars,
 * and a database here would be architecture for its own sake.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("oraimo_bridge", Context.MODE_PRIVATE)

    var watchMac: String
        get() = prefs.getString(KEY_MAC, "") ?: ""
        set(v) = prefs.edit().putString(KEY_MAC, v.uppercase()).apply()

    /**
     * The `userId` string the watch's AES key is derived from (analysis/02_ble_protocol.md §4.1).
     * The vendor app uses its account id; for a watch that never set the encrypted flag this can
     * stay empty. Never sent to any server by this app.
     */
    var watchUserId: String
        get() = prefs.getString(KEY_USER_ID, "") ?: ""
        set(v) = prefs.edit().putString(KEY_USER_ID, v).apply()

    var setupCompleted: Boolean
        get() = prefs.getBoolean(KEY_SETUP_DONE, false)
        set(v) = prefs.edit().putBoolean(KEY_SETUP_DONE, v).apply()

    var dryRun: Boolean
        get() = prefs.getBoolean(KEY_DRY_RUN, true)
        set(v) = prefs.edit().putBoolean(KEY_DRY_RUN, v).apply()

    /** Clock drift in seconds: watch time minus phone time, measured at the last sync. */
    var clockDriftSeconds: Int
        get() = prefs.getInt(KEY_DRIFT, 0)
        set(v) = prefs.edit().putInt(KEY_DRIFT, v).apply()

    var lastSyncEpochMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC, 0L)
        set(v) = prefs.edit().putLong(KEY_LAST_SYNC, v).apply()

    var lastSyncReport: String
        get() = prefs.getString(KEY_LAST_REPORT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LAST_REPORT, v).apply()

    var enabledTypes: Set<HcType>
        get() {
            val stored = prefs.getStringSet(KEY_TYPES, null) ?: return HcType.DEFAULT_ENABLED
            return stored.mapNotNull { name -> HcType.entries.firstOrNull { it.name == name } }.toSet()
        }
        set(v) = prefs.edit().putStringSet(KEY_TYPES, v.map { it.name }.toSet()).apply()

    /** Per-type "last successfully uploaded cumulative total", used only for today's reconciliation. */
    fun lastTotal(type: HcType): Int = prefs.getInt("total_${type.name}", 0)
    fun setLastTotal(type: HcType, value: Int) =
        prefs.edit().putInt("total_${type.name}", value).apply()

    fun lastSync(): Instant? = lastSyncEpochMs.takeIf { it > 0 }?.let(Instant::ofEpochMilli)

    private companion object {
        const val KEY_MAC = "watch_mac"
        const val KEY_USER_ID = "watch_user_id"
        const val KEY_SETUP_DONE = "setup_done"
        const val KEY_DRY_RUN = "dry_run"
        const val KEY_DRIFT = "clock_drift_seconds"
        const val KEY_LAST_SYNC = "last_sync_ms"
        const val KEY_LAST_REPORT = "last_report"
        const val KEY_TYPES = "enabled_types"
    }
}
