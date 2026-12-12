package com.example.oraimohealthtosamsunghealth.service

import android.companion.CompanionDeviceService
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.oraimohealthtosamsunghealth.data.SettingsStore
import java.util.concurrent.atomic.AtomicLong

/**
 * Android 12+ entry point: the system starts this when the associated watch appears.
 *
 * The vendor app does not use this API (it keeps a foreground service alive instead), so the
 * association itself is set up by this app — see setup step 10.
 *
 * Rate limit: Health Connect inserts are cheap, but a BLE history sync is not, and a watch that
 * flaps in and out of range would otherwise sync continuously. MIN_INTERVAL_MS = 15 min.
 */
@RequiresApi(Build.VERSION_CODES.S)
class OraimoCompanionService : CompanionDeviceService() {

    private val lastSyncAt = AtomicLong(0L)

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "companion service created")
    }

    override fun onDeviceAppeared(associationInfo: android.companion.AssociationInfo) {
        val mac = associationInfo.deviceMacAddress?.toString()?.uppercase().orEmpty()
        val settings = SettingsStore(this)
        Log.d(TAG, "watch appeared: $mac")
        if (!settings.setupCompleted) return
        if (settings.watchMac.isNotBlank() && mac.isNotBlank() && !mac.equals(settings.watchMac, ignoreCase = true)) {
            Log.d(TAG, "ignoring a different device than the configured watch")
            return
        }
        val now = System.currentTimeMillis()
        val previous = lastSyncAt.get()
        if (now - previous < MIN_INTERVAL_MS) {
            Log.d(TAG, "rate limited, last sync ${(now - previous) / 1000}s ago")
            return
        }
        if (!lastSyncAt.compareAndSet(previous, now)) return
        SyncService.start(this)
    }

    override fun onDeviceDisappeared(associationInfo: android.companion.AssociationInfo) {
        Log.d(TAG, "watch disappeared")
    }

    private companion object {
        const val TAG = "OraimoCompanion"
        const val MIN_INTERVAL_MS = 15 * 60 * 1000L
    }
}
