package com.example.oraimohealthtosamsunghealth

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import com.example.oraimohealthtosamsunghealth.data.SettingsStore
import com.example.oraimohealthtosamsunghealth.hc.Availability
import com.example.oraimohealthtosamsunghealth.hc.HcType
import com.example.oraimohealthtosamsunghealth.hc.HealthConnectGate
import com.example.oraimohealthtosamsunghealth.service.SyncService
import com.example.oraimohealthtosamsunghealth.ui.AppRoot
import com.example.oraimohealthtosamsunghealth.ui.AppState
import com.example.oraimohealthtosamsunghealth.ui.theme.OraimoHealthToSamsungHealthTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var settings: SettingsStore
    private val state = AppState()

    private val healthPermissionContract =
        PermissionController.createRequestPermissionResultContract()

    private val healthPermissionLauncher =
        registerForActivityResult(healthPermissionContract) { granted ->
            state.granted = granted
            if (granted.isEmpty()) toast("No Health Connect permission granted — see setup step 2.")
        }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            state.bluetoothGranted = result.values.all { it }
        }

    private val associationLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != RESULT_OK) {
                toast("Watch not associated")
                return@registerForActivityResult
            }
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE)
            }
            device?.address?.let { mac ->
                settings.watchMac = mac
                state.watchMac = mac
                state.companionPaired = true
                toast("Watch $mac selected")
            } ?: toast("Associated, but the address was not returned — type it in Settings.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = SettingsStore(this)
        state.watchMac = settings.watchMac
        state.setupCompleted = settings.setupCompleted
        state.dryRun = settings.dryRun
        state.enabledTypes = settings.enabledTypes
        state.report = settings.lastSyncReport
        state.clockDriftSeconds = settings.clockDriftSeconds
        state.companionSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        setContent {
            OraimoHealthToSamsungHealthTheme {
                AppRoot(
                    state = state,
                    onRequestHealthPermissions = ::requestHealthPermissions,
                    onRequestBluetooth = ::requestBluetooth,
                    onScanWatch = ::associateWatch,
                    onSetMac = { mac ->
                        state.watchMac = mac
                        settings.watchMac = mac
                    },
                    onTestConnection = { runSync(test = true) },
                    onSyncNow = { runSync(test = false) },
                    onToggleDryRun = {
                        state.dryRun = it
                        settings.dryRun = it
                    },
                    onToggleType = { type, enabled ->
                        val next = state.enabledTypes.toMutableSet().apply {
                            if (enabled) add(type) else remove(type)
                        }
                        state.enabledTypes = next
                        settings.enabledTypes = next
                    },
                    onAssociateCompanion = ::associateWatch,
                    onOpenHealthConnect = ::openHealthConnect,
                    onOpenSamsungHealth = ::openSamsungHealth,
                    onFinishSetup = {
                        settings.setupCompleted = true
                        state.setupCompleted = true
                        toast("Setup saved — automatic sync is now allowed")
                    },
                    onShareDiagnostics = ::shareDiagnostics,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    private fun refreshState() {
        state.availability = HealthConnectGate.availability(this)
        state.bluetoothGranted = hasBluetoothPermissions()
        state.report = settings.lastSyncReport
        state.dryRun = settings.dryRun
        if (state.availability == Availability.INSTALLED) {
            lifecycleScope.launch {
                runCatching {
                    val client = HealthConnectClient.getOrCreate(this@MainActivity)
                    state.granted = client.permissionController.getGrantedPermissions()
                }
            }
        }
    }

    private fun hasBluetoothPermissions(): Boolean {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return needed.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestBluetooth() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        bluetoothPermissionLauncher.launch(needed)
    }

    private fun requestHealthPermissions() {
        if (state.availability != Availability.INSTALLED) {
            toast("Health Connect is not available — see setup step 1.")
            return
        }
        // Ask only for the types the user actually enabled, so the dialog matches their choice.
        val permissions = settings.enabledTypes.map { it.permission }.toSet()
        healthPermissionLauncher.launch(permissions)
    }

    private fun associateWatch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            toast("Automatic association needs Android 12+. Type the address instead.")
            return
        }
        if (!hasBluetoothPermissions()) {
            requestBluetooth()
            return
        }
        val filter = BluetoothLeDeviceFilter.Builder()
            // The watch advertises with its model name; the filter is only a hint for the chooser.
            .setNamePattern(java.util.regex.Pattern.compile("(?i).*(OSW|watch|oraimo).*"))
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()
        val manager = getSystemService(CompanionDeviceManager::class.java)
        try {
            manager.associate(request, object : CompanionDeviceManager.Callback() {
                override fun onDeviceFound(chooserLauncher: IntentSender) {
                    associationLauncher.launch(IntentSenderRequest.Builder(chooserLauncher).build())
                }

                override fun onFailure(error: CharSequence?) {
                    toast("Scan failed: ${error ?: "unknown"} — type the address in Settings instead.")
                }
            }, null)
        } catch (t: Throwable) {
            toast("Association unavailable: ${t.message}")
        }
    }

    private fun runSync(test: Boolean) {
        if (!hasBluetoothPermissions()) {
            requestBluetooth()
            return
        }
        if (settings.watchMac.isBlank()) {
            toast("Select your watch first (setup step 5)")
            return
        }
        if (!test && state.availability != Availability.INSTALLED) {
            toast("Health Connect is not available")
            return
        }
        state.busy = true
        SyncService.start(this, test = test)
        lifecycleScope.launch {
            // Poll until the service finished (it writes the report to settings).
            var waited = 0
            while (waited < 240_000) {
                kotlinx.coroutines.delay(1_000)
                waited += 1_000
                val report = settings.lastSyncReport
                if (report.isNotBlank() && report != state.report) {
                    state.report = report
                    state.dryRun = settings.dryRun
                    state.clockDriftSeconds = settings.clockDriftSeconds
                    break
                }
            }
            state.busy = false
        }
    }

    private fun openHealthConnect() {
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
        } else {
            packageManager.getLaunchIntentForPackage("com.google.android.apps.healthdata")
                ?: Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
        }
        runCatching { startActivity(intent) }
            .onFailure { toast("Health Connect app not found — install it from the Play Store") }
    }

    private fun openSamsungHealth() {
        val intent = packageManager.getLaunchIntentForPackage("com.sec.android.app.shealth")
        if (intent == null) {
            toast("Samsung Health is not installed")
        } else {
            startActivity(intent)
        }
    }

    private fun shareDiagnostics() {
        val text = buildString {
            appendLine("oraimo → Health Connect diagnostics")
            appendLine("watch: ${settings.watchMac.ifBlank { "none" }}")
            appendLine("clock drift: ${settings.clockDriftSeconds}s")
            appendLine("dry run: ${settings.dryRun}")
            appendLine("types: ${settings.enabledTypes.joinToString { it.name }}")
            appendLine("health connect: ${state.availability}")
            appendLine("granted: ${state.granted.size}")
            appendLine()
            appendLine(settings.lastSyncReport)
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "oraimo bridge diagnostics")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "Share diagnostics"))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
