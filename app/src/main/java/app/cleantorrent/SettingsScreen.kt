package app.cleantorrent

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(activity: MainActivity, onBack: () -> Unit) {
    val prefs = remember { Prefs(activity) }
    val hasAccess = remember { Storage.hasFullAccess(activity) }
    var dir by remember { mutableStateOf(Storage.saveDir(activity).absolutePath) }
    var downKb by remember { mutableStateOf(prefs.downLimitKb) }
    var upKb by remember { mutableStateOf(prefs.upLimitKb) }
    var maxActive by remember { mutableFloatStateOf(prefs.maxActive.toFloat()) }
    var wifiOnly by remember { mutableStateOf(prefs.wifiOnly) }
    var stopWhenDone by remember { mutableStateOf(prefs.stopWhenDone) }
    var notifyDone by remember { mutableStateOf(prefs.notifyDone) }
    var extraTrackers by remember { mutableStateOf(prefs.extraTrackers) }
    val batteryOk = remember { activity.isBatteryUnrestricted() }
    var editLimit by remember { mutableStateOf<String?>(null) } // "down" / "up"

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let { Storage.treeUriToPath(it) }
        if (path != null) {
            Storage.setSaveDir(activity, path)
            dir = Storage.saveDir(activity).absolutePath
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Section("Save folder") {
                    Text(dir, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    if (hasAccess) {
                        FilledTonalButton(onClick = { pickFolder.launch(null) }, Modifier.fillMaxWidth()) {
                            Text("Choose folder")
                        }
                    } else {
                        FilledTonalButton(onClick = { activity.openFileAccessSettings() }, Modifier.fillMaxWidth()) {
                            Text("Allow file access to choose a folder")
                        }
                    }
                    Hint("New downloads go here. Ones already added stay where they are.")
                }
            }
            item {
                Section("Speed") {
                    ClickRow("Download limit", limitText(downKb)) { editLimit = "down" }
                    ClickRow("Upload limit", limitText(upKb)) { editLimit = "up" }
                    Spacer(Modifier.height(4.dp))
                    SwitchRow(
                        "Find more peers",
                        "Add extra public trackers to every torrent so more people are found (faster)",
                        extraTrackers
                    ) { extraTrackers = it; prefs.extraTrackers = it }
                    if (!batteryOk) {
                        FilledTonalButton(onClick = { activity.askBatteryUnrestricted() }, Modifier.fillMaxWidth()) {
                            Text("Let it run freely in the background")
                        }
                        Hint("Stops Android from slowing downloads when the screen is off.")
                    }
                    Text("Download at the same time: ${maxActive.roundToInt()}", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = maxActive,
                        onValueChange = { maxActive = it },
                        onValueChangeFinished = {
                            prefs.maxActive = maxActive.roundToInt()
                            TorrentEngine.applySettings()
                        },
                        valueRange = 1f..10f,
                        steps = 8
                    )
                }
            }
            item {
                Section("Behaviour") {
                    SwitchRow(
                        "Wi-Fi only",
                        "Pause downloads when you're on mobile data",
                        wifiOnly
                    ) { wifiOnly = it; prefs.wifiOnly = it; NetworkWatcher.evaluate() }
                    SwitchRow(
                        "Stop when finished",
                        "Don't keep sharing (uploading) after a download completes",
                        stopWhenDone
                    ) { stopWhenDone = it; prefs.stopWhenDone = it }
                    SwitchRow(
                        "Notify when finished",
                        "Show a notification when a download is complete",
                        notifyDone
                    ) { notifyDone = it; prefs.notifyDone = it }
                }
            }
            item {
                Section("About") {
                    Text("Clean Torrent ${BuildConfigVersion.name}", style = MaterialTheme.typography.bodyMedium)
                    Hint("No ads. No tracking. Downloads keep running in the background until you quit.")
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(onClick = { quitApp(activity) }, Modifier.fillMaxWidth()) {
                        Text("Quit app")
                    }
                }
            }
        }
    }

    editLimit?.let { which ->
        LimitDialog(
            title = if (which == "down") "Download limit" else "Upload limit",
            current = if (which == "down") downKb else upKb,
            onDismiss = { editLimit = null },
            onSave = { v ->
                if (which == "down") { downKb = v; prefs.downLimitKb = v } else { upKb = v; prefs.upLimitKb = v }
                TorrentEngine.applySettings()
                editLimit = null
            }
        )
    }
}

private fun limitText(kb: Int) = if (kb <= 0) "No limit" else if (kb >= 1024 && kb % 1024 == 0) "${kb / 1024} MB/s" else "$kb KB/s"

@Composable
private fun LimitDialog(title: String, current: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var text by remember { mutableStateOf(if (current > 0) current.toString() else "") }
    val presets = listOf(0, 256, 512, 1024, 2048, 5120)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { s -> text = s.filter { it.isDigit() }.take(7) },
                    label = { Text("KB/s (empty = no limit)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                presets.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { p ->
                            TextButton(onClick = { text = if (p == 0) "" else p.toString() }, Modifier.weight(1f)) {
                                Text(limitText(p), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(text.toIntOrNull() ?: 0) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ClickRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun SwitchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Hint(hint)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
