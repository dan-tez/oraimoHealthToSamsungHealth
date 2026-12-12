package com.example.oraimohealthtosamsunghealth.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.health.connect.client.HealthConnectClient
import com.example.oraimohealthtosamsunghealth.MainActivity
import com.example.oraimohealthtosamsunghealth.data.SettingsStore
import com.example.oraimohealthtosamsunghealth.hc.HealthConnectWriter
import com.example.oraimohealthtosamsunghealth.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Foreground service that performs one sync (connectedDevice type).
 *
 * A sync is 1-3 minutes of BLE traffic, which is longer than the platform tolerates for background
 * work without a foreground service, and the watch connection must not be interrupted mid-transfer.
 */
class SyncService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var settings: SettingsStore

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_SYNC
        startForegroundCompat(if (action == ACTION_TEST) "Testing watch connection" else "Syncing watch")

        scope.launch {
            try {
                val engine = SyncEngine(
                    context = applicationContext,
                    settings = settings,
                    writerFactory = {
                        if (HealthConnectClient.getSdkStatus(applicationContext) == HealthConnectClient.SDK_AVAILABLE) {
                            HealthConnectWriter(HealthConnectClient.getOrCreate(applicationContext))
                        } else {
                            null
                        }
                    },
                    log = { android.util.Log.d(TAG, it) },
                )
                val report = if (action == ACTION_TEST) engine.testConnection() else engine.run()
                settings.lastSyncReport = report.toText()
                if (action != ACTION_TEST) settings.lastSyncEpochMs = System.currentTimeMillis()
                notifyDone(report.toText().lineSequence().firstOrNull() ?: "Sync finished")
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "sync crashed", t)
                settings.lastSyncReport = "ERROR: ${t.message}"
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Watch sync",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Shows progress while health data is copied from the watch" }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(text: String) {
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("oraimo → Health Connect")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun notifyDone(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Sync finished")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(
                android.app.PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIF_ID + 1, notification)
    }

    companion object {
        const val TAG = "SyncService"
        const val CHANNEL_ID = "oraimo_sync"
        const val NOTIF_ID = 1001
        const val ACTION_SYNC = "com.example.oraimohealthtosamsunghealth.SYNC"
        const val ACTION_TEST = "com.example.oraimohealthtosamsunghealth.TEST"

        private val syncMutex = Mutex()

        fun start(context: Context, test: Boolean = false) {
            val intent = Intent(context, SyncService::class.java).apply {
                action = if (test) ACTION_TEST else ACTION_SYNC
            }
            context.startForegroundService(intent)
        }

        /** Used by the companion service so two triggers cannot run a sync at once. */
        suspend fun runExclusive(block: suspend () -> Unit) = syncMutex.withLock { block() }
    }
}
