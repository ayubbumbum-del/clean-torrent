package app.cleantorrent

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import java.io.File

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TorrentService.start(this)
        handleIncoming(intent)
        setContent {
            MaterialTheme(colorScheme = AppColors) { MainScreen() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    /** Magnet links / .torrent files opened from other apps (browser, file manager, share). */
    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                if (uri.scheme.equals("magnet", true)) addMagnet(uri.toString())
                else addTorrentUri(uri)
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE).find(text)?.let { addMagnet(it.value) }
            }
        }
        intent.action = null
    }

    fun addMagnet(link: String) {
        TorrentEngine.addMagnet(link, Storage.saveDir(this))
        Toast.makeText(this, "Added", Toast.LENGTH_SHORT).show()
    }

    fun addTorrentUri(uri: Uri) {
        val bytes = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            Toast.makeText(this, "Couldn't read that file", Toast.LENGTH_LONG).show()
            return
        }
        TorrentEngine.addTorrentFile(bytes, Storage.saveDir(this))
        Toast.makeText(this, "Added", Toast.LENGTH_SHORT).show()
    }

    fun openFileAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(i) }
                .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
    }

    fun clipboardMagnet(): String? {
        val cm = getSystemService(ClipboardManager::class.java) ?: return null
        val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull() ?: return null
        return text.trim().takeIf { it.startsWith("magnet:", true) }
    }
}

private val AppColors = darkColorScheme(
    primary = Color(0xFF5FD4A8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF1E6B52),
    onPrimaryContainer = Color(0xFFD5FFEE),
    secondaryContainer = Color(0xFF26332E),
    background = Color(0xFF101418),
    surface = Color(0xFF101418),
    surfaceVariant = Color(0xFF1C2228),
    surfaceContainerHighest = Color(0xFF1C2228),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen() {
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    val torrents by TorrentEngine.torrents.collectAsState()
    val message by TorrentEngine.messages.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    var showAdd by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<TorrentItem?>(null) }

    // Re-check file permission whenever the user comes back to the app.
    var resumeTick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val hasAccess = remember(resumeTick) { Storage.hasFullAccess(activity) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); TorrentEngine.clearMessage() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Clean Torrent", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Filled.Add, contentDescription = "Add torrent")
            }
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!hasAccess) PermissionBanner { activity.openFileAccessSettings() }
            if (torrents.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No torrents yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Tap + to add a magnet link or .torrent file",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 8.dp, 12.dp, 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(torrents, key = { it.hash }) { t ->
                        TorrentCard(
                            t,
                            onToggle = { if (t.paused) TorrentEngine.resume(t.hash) else TorrentEngine.pause(t.hash) },
                            onDelete = { toDelete = t }
                        )
                    }
                }
            }
        }
    }

    if (showAdd) AddDialog(activity, onDismiss = { showAdd = false })
    if (showSettings) SettingsDialog(activity, hasAccess, onDismiss = { showSettings = false })
    toDelete?.let { t -> DeleteDialog(t, onDismiss = { toDelete = null }) }
}

@Composable
private fun PermissionBanner(onAllow: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Allow file access", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "So downloads can be saved to your Download folder where you can find them. " +
                    "Until then they're kept inside the app's own folder.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onAllow) { Text("Allow") }
        }
    }
}

@Composable
private fun TorrentCard(t: TorrentItem, onToggle: () -> Unit, onDelete: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(t.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { t.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = if (t.finished) Color(0xFF8BC7FF) else MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            val pct = (t.progress * 100).toInt()
            val sizeText = if (t.total > 0) "${Format.size(t.done)} of ${Format.size(t.total)}" else ""
            Text(
                listOf("${t.state} • $pct%", sizeText).filter { it.isNotBlank() }.joinToString("  •  "),
                style = MaterialTheme.typography.bodySmall
            )
            if (!t.paused && !t.finished) {
                Text(
                    listOf(
                        "↓ ${Format.speed(t.downRate.toLong())}",
                        "↑ ${Format.speed(t.upRate.toLong())}",
                        "${t.peers} peers",
                        Format.eta(t.total - t.done, t.downRate)
                    ).filter { it.isNotBlank() }.joinToString("  •  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            t.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.savePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onToggle) { Text(if (t.paused) "Resume" else "Pause") }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
            }
        }
    }
}

@Composable
private fun AddDialog(activity: MainActivity, onDismiss: () -> Unit) {
    var link by remember { mutableStateOf(activity.clipboardMagnet() ?: "") }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { activity.addTorrentUri(uri); onDismiss() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add torrent") },
        text = {
            Column {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Magnet link") },
                    placeholder = { Text("magnet:?xt=…") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { pickFile.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Pick a .torrent file") }
            }
        },
        confirmButton = {
            Button(enabled = link.isNotBlank(), onClick = { activity.addMagnet(link); onDismiss() }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SettingsDialog(activity: MainActivity, hasAccess: Boolean, onDismiss: () -> Unit) {
    var dir by remember { mutableStateOf(Storage.saveDir(activity).absolutePath) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let { Storage.treeUriToPath(it) }
        if (path != null) {
            Storage.setSaveDir(activity, path)
            dir = Storage.saveDir(activity).absolutePath
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column {
                Text("Save new downloads to:", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                Text(dir, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                if (hasAccess) {
                    FilledTonalButton(onClick = { pickFolder.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Choose folder")
                    }
                } else {
                    FilledTonalButton(onClick = { activity.openFileAccessSettings() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Allow file access to choose a folder")
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "Downloads keep running in the background. Use Quit to stop everything.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { quitApp(activity) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Quit app")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun DeleteDialog(t: TorrentItem, onDismiss: () -> Unit) {
    var alsoFiles by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove torrent?") },
        text = {
            Column {
                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = alsoFiles, onCheckedChange = { alsoFiles = it })
                    Spacer(Modifier.width(4.dp))
                    Text("Also delete downloaded files")
                }
            }
        },
        confirmButton = {
            Button(onClick = { TorrentEngine.remove(t.hash, alsoFiles); onDismiss() }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
