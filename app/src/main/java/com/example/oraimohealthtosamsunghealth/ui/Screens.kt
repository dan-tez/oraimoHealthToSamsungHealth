package com.example.oraimohealthtosamsunghealth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.oraimohealthtosamsunghealth.hc.Availability
import com.example.oraimohealthtosamsunghealth.hc.HcType

/**
 * Everything the UI needs to draw itself. Held by MainActivity, so the composables stay dumb and
 * previewable.
 */
class AppState {
    var availability by androidx.compose.runtime.mutableStateOf(Availability.NOT_SUPPORTED)
    var granted by androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())
    var bluetoothGranted by androidx.compose.runtime.mutableStateOf(false)
    var watchMac by androidx.compose.runtime.mutableStateOf("")
    var setupCompleted by androidx.compose.runtime.mutableStateOf(false)
    var dryRun by androidx.compose.runtime.mutableStateOf(true)
    var enabledTypes by androidx.compose.runtime.mutableStateOf(HcType.DEFAULT_ENABLED)
    var report by androidx.compose.runtime.mutableStateOf("")
    var busy by androidx.compose.runtime.mutableStateOf(false)
    var clockDriftSeconds by androidx.compose.runtime.mutableStateOf(0)
    var companionSupported by androidx.compose.runtime.mutableStateOf(false)
    var companionPaired by androidx.compose.runtime.mutableStateOf(false)

    fun stepsDone(): Set<Int> {
        val done = mutableSetOf<Int>()
        if (availability == Availability.INSTALLED) done += 1
        if (granted.isNotEmpty()) done += 2
        if (bluetoothGranted) done += 3
        done += 4 // releasing the other app is a user action we cannot observe
        if (watchMac.isNotBlank()) done += 5
        if (watchMac.isNotBlank() && report.contains("Watch connected")) done += 6
        if (report.contains("DRY RUN")) done += 7
        if (!dryRun && report.contains("SYNC COMPLETE")) done += 8
        if (companionPaired) done += 10
        return done
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    state: AppState,
    onRequestHealthPermissions: () -> Unit,
    onRequestBluetooth: () -> Unit,
    onScanWatch: () -> Unit,
    onSetMac: (String) -> Unit,
    onTestConnection: () -> Unit,
    onSyncNow: () -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onToggleType: (HcType, Boolean) -> Unit,
    onAssociateCompanion: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onOpenSamsungHealth: () -> Unit,
    onFinishSetup: () -> Unit,
    onShareDiagnostics: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            TopAppBar(title = {
                Column {
                    Text("oraimo → Health Connect", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Watch 6R (OSW-823) · local only, no account",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                listOf("Setup", "Sync", "Settings").forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) })
                }
            }
            when (tab) {
                0 -> SetupScreen(
                    state = state,
                    onRequestHealthPermissions = onRequestHealthPermissions,
                    onRequestBluetooth = onRequestBluetooth,
                    onScanWatch = onScanWatch,
                    onSetMac = onSetMac,
                    onTestConnection = onTestConnection,
                    onToggleDryRun = onToggleDryRun,
                    onSyncNow = onSyncNow,
                    onAssociateCompanion = onAssociateCompanion,
                    onOpenHealthConnect = onOpenHealthConnect,
                    onOpenSamsungHealth = onOpenSamsungHealth,
                    onFinishSetup = onFinishSetup,
                )

                1 -> SyncScreen(state = state, onSyncNow = onSyncNow, onTestConnection = onTestConnection)
                else -> SettingsScreen(
                    state = state,
                    onSetMac = onSetMac,
                    onToggleDryRun = onToggleDryRun,
                    onToggleType = onToggleType,
                    onShareDiagnostics = onShareDiagnostics,
                )
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Box(
            Modifier
                .size(10.dp)
                .background(if (ok) Color(0xFF2E7D32) else Color(0xFFB00020), RoundedCornerShape(50))
        )
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(6.dp))
        Text(detail, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun SetupScreen(
    state: AppState,
    onRequestHealthPermissions: () -> Unit,
    onRequestBluetooth: () -> Unit,
    onScanWatch: () -> Unit,
    onSetMac: (String) -> Unit,
    onTestConnection: () -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onAssociateCompanion: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onOpenSamsungHealth: () -> Unit,
    onFinishSetup: () -> Unit,
) {
    val done = state.stepsDone()
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp)) {
                    Text("What this app does", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(SetupGuide.intro, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Text("Limits, stated up front:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                    SetupGuide.limits.forEach {
                        Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
        items(SetupGuide.steps) { step ->
            val isDone = done.contains(step.index)
            Card {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${step.index}. ${step.title}",
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.weight(1f))
                        if (step.optional) AssistChip(onClick = {}, label = { Text("optional") })
                        if (isDone) Text("done", color = Color(0xFF2E7D32), style = MaterialTheme.typography.labelMedium)
                    }
                    Text(step.subtitle, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(8.dp))
                    step.actions.forEach { a ->
                        Text("→ $a", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 1.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("You should see: ${step.expect}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    step.ifItFails?.let {
                        Text("If not: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (step.index) {
                            1 -> Button(onClick = onOpenHealthConnect) { Text("Open Health Connect") }
                            2 -> Button(onClick = onRequestHealthPermissions) { Text("Choose data to write") }
                            3 -> Button(onClick = onRequestBluetooth) { Text("Allow Bluetooth") }
                            5 -> {
                                Button(onClick = onScanWatch) { Text("Scan for watch") }
                                OutlinedTextField(
                                    value = state.watchMac,
                                    onValueChange = onSetMac,
                                    label = { Text("or type MAC") },
                                    singleLine = true,
                                    modifier = Modifier.width(200.dp),
                                )
                            }

                            6 -> Button(onClick = onTestConnection, enabled = !state.busy) { Text("Test connection") }
                            7 -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(checked = state.dryRun, onCheckedChange = onToggleDryRun)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Dry run")
                                }
                                Button(onClick = onSyncNow, enabled = !state.busy) { Text("Sync now") }
                            }

                            8 -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(checked = !state.dryRun, onCheckedChange = { onToggleDryRun(!it) })
                                    Spacer(Modifier.width(8.dp))
                                    Text("Write to Health Connect")
                                }
                                Button(onClick = onSyncNow, enabled = !state.busy && !state.dryRun) { Text("Sync and write") }
                            }

                            9 -> {
                                Button(onClick = onOpenSamsungHealth) { Text("Open Samsung Health") }
                                TextButton(onClick = onFinishSetup) { Text("I see my data") }
                            }

                            10 -> Button(onClick = onAssociateCompanion, enabled = state.companionSupported) {
                                Text(if (state.companionPaired) "Re-associate" else "Set up automatic sync")
                            }
                        }
                    }
                    if (step.index == 5 && state.watchMac.isNotBlank()) {
                        Text("Selected: ${state.watchMac}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Card {
                Column(Modifier.padding(16.dp)) {
                    Text("Troubleshooting", fontWeight = FontWeight.Bold)
                    SetupGuide.troubleshooting.forEach { (problem, fix) ->
                        Text(problem, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        Text(fix, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
fun SyncScreen(state: AppState, onSyncNow: () -> Unit, onTestConnection: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        StatusRow("Health Connect", state.availability == Availability.INSTALLED, state.availability.name)
        StatusRow("Write permissions", state.granted.isNotEmpty(), "${state.granted.size} granted")
        StatusRow("Bluetooth", state.bluetoothGranted, if (state.bluetoothGranted) "allowed" else "not allowed")
        StatusRow("Watch", state.watchMac.isNotBlank(), state.watchMac.ifBlank { "none selected" })
        StatusRow("Clock drift", state.clockDriftSeconds == 0, "${state.clockDriftSeconds}s")
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onTestConnection, enabled = !state.busy) { Text("Test connection") }
            Button(onClick = onSyncNow, enabled = !state.busy) {
                Text(if (state.dryRun) "Sync (dry run)" else "Sync and write")
            }
        }
        if (state.busy) {
            Spacer(Modifier.height(12.dp))
            Text("Working… a history sync can take 1-3 minutes. Keep the watch nearby.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(16.dp))
        Text("Last report", fontWeight = FontWeight.SemiBold)
        Card {
            Text(
                state.report.ifBlank { "No sync run yet." },
                modifier = Modifier.padding(12.dp).fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
fun SettingsScreen(
    state: AppState,
    onSetMac: (String) -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onToggleType: (HcType, Boolean) -> Unit,
    onShareDiagnostics: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("Watch", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = state.watchMac,
            onValueChange = onSetMac,
            label = { Text("Bluetooth address (AA:BB:CC:DD:EE:FF)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = state.dryRun, onCheckedChange = onToggleDryRun)
            Spacer(Modifier.width(8.dp))
            Column {
                Text("Dry run")
                Text(
                    "Parse and map everything, write nothing. Turn off only when the report looks right.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Data types written to Health Connect", fontWeight = FontWeight.SemiBold)
        HcType.entries.forEach { type ->
            val checked = type in state.enabledTypes
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Switch(checked = checked, onCheckedChange = { onToggleType(type, it) })
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(type.label)
                    Text(type.oraimeSource, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Divider()
        Spacer(Modifier.height(16.dp))
        Button(onClick = onShareDiagnostics) { Text("Share diagnostics") }
        Spacer(Modifier.height(8.dp))
        Text(
            "Diagnostics contain the last sync report, the watch address and the measured clock " +
                "drift. No health values are included.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
