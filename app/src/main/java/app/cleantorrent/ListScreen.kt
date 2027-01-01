package app.cleantorrent

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

private val filters = listOf("All", "Downloading", "Done", "Paused")
private val sorts = linkedMapOf(
    "newest" to "Newest first",
    "oldest" to "Oldest first",
    "name" to "Name",
    "progress" to "Progress",
    "size" to "Size",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(activity: MainActivity, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val all by TorrentEngine.torrents.collectAsState()
    val message by TorrentEngine.messages.collectAsState()
    val waitingWifi by TorrentEngine.waitingForWifi.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val prefs = remember { Prefs(activity) }

    var showAdd by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<TorrentItem?>(null) }
    var webToDelete by remember { mutableStateOf<WebDownload?>(null) }
    var web by remember { mutableStateOf<List<WebDownload>>(emptyList()) }
    val streams by HlsDownloads.list.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            web = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WebDownloads.list(activity) }
            kotlinx.coroutines.delay(1000)
        }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var sort by remember { mutableStateOf(prefs.sort) }
    var sortMenu by remember { mutableStateOf(false) }

    // Re-check file permission whenever the user comes back to the app.
    var resumeTick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val hasAccess = remember(resumeTick) { Storage.hasFullAccess(activity) }
    val batteryOk = remember(resumeTick) { activity.isBatteryUnrestricted() }
    var batteryDismissed by remember { mutableStateOf(prefs.batteryBannerDismissed) }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); TorrentEngine.clearMessage() }
    }

    val shown = all
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
        .filter {
            when (filter) {
                "Downloading" -> !it.finished && !it.paused
                "Done" -> it.finished
                "Paused" -> it.paused && !it.finished
                else -> true
            }
        }
        .let { list ->
            when (sort) {
                "oldest" -> list.sortedBy { it.addedTime }
                "name" -> list.sortedBy { it.name.lowercase() }
                "progress" -> list.sortedByDescending { it.progress }
                "size" -> list.sortedByDescending { it.total }
                else -> list.sortedByDescending { it.addedTime }
            }
        }

    val streamsShown = streams
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
        .filter {
            when (filter) {
                "Downloading" -> !it.finished && !it.failed
                "Done" -> it.finished
                "Paused" -> false
                else -> true
            }
        }
    val webShown = web
        .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
        .filter {
            when (filter) {
                "Downloading" -> !it.finished && !it.failed
                "Done" -> it.finished
                "Paused" -> false
                else -> true
            }
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search torrents") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text("Clean Torrent", fontWeight = FontWeight.SemiBold)
                    }
                },
                actions = {
                    IconButton(onClick = {
                        if (searching) query = ""
                        searching = !searching
                    }) {
                        Icon(
                            if (searching) Icons.Filled.Close else Icons.Filled.Search,
                            contentDescription = "Search"
                        )
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAdd = true },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add") }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!hasAccess) PermissionBanner { activity.openFileAccessSettings() }
            if (!batteryOk && !batteryDismissed && all.isNotEmpty()) {
                BatteryBanner(
                    onAllow = { activity.askBatteryUnrestricted() },
                    onDismiss = { batteryDismissed = true; prefs.batteryBannerDismissed = true }
                )
            }
            if (waitingWifi) InfoBanner("Wi-Fi only is on. Downloads will continue when you connect to Wi-Fi.")

            if (all.isNotEmpty() || web.isNotEmpty() || streams.isNotEmpty()) {
                StatsBar(all)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(filters) { f ->
                        val count = when (f) {
                            "Downloading" -> all.count { !it.finished && !it.paused } + web.count { !it.finished && !it.failed } + streams.count { !it.finished && !it.failed }
                            "Done" -> all.count { it.finished } + web.count { it.finished } + streams.count { it.finished }
                            "Paused" -> all.count { it.paused && !it.finished }
                            else -> all.size + web.size + streams.size
                        }
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = { Text("$f ($count)") }
                        )
                    }
                    item {
                        Box {
                            TextButton(onClick = { sortMenu = true }) { Text("Sort: ${sorts[sort]}") }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                sorts.forEach { (key, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = { sort = key; prefs.sort = key; sortMenu = false }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (shown.isEmpty() && webShown.isEmpty() && streamsShown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (all.isEmpty() && web.isEmpty()) "Nothing downloading yet" else "Nothing here",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (all.isEmpty() && web.isEmpty()) "Tap Add to paste a magnet link, a web link, or open a .torrent file"
                            else "Try another filter or search",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(streamsShown, key = { "hls-${it.id}" }) { s -> StreamCard(activity, s) }
                    items(webShown, key = { "web-${it.id}" }) { w ->
                        WebCard(
                            w,
                            onOpen = { WebDownloads.open(activity, w.id) },
                            onDelete = { webToDelete = w }
                        )
                    }
                    items(shown, key = { it.hash }) { t ->
                        TorrentCard(
                            t,
                            onClick = { onOpen(t.hash) },
                            onToggle = { if (t.paused) TorrentEngine.resume(t.hash) else TorrentEngine.pause(t.hash) },
                            onDelete = { toDelete = t }
                        )
                    }
                }
            }
        }
    }

    if (showAdd) AddDialog(activity, onDismiss = { showAdd = false })
    toDelete?.let { t -> DeleteDialog(t, onDismiss = { toDelete = null }) }
    webToDelete?.let { w ->
        var alsoFile by remember(w.id) { mutableStateOf(!w.finished) }
        AlertDialog(
            onDismissRequest = { webToDelete = null },
            title = { Text(if (w.finished) "Remove download?" else "Cancel download?") },
            text = {
                Column {
                    Text(w.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (w.finished) {
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.clickable { alsoFile = !alsoFile }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = alsoFile, onCheckedChange = { alsoFile = it })
                            Spacer(Modifier.width(4.dp))
                            Text("Also delete the file")
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    WebDownloads.remove(activity, w.id, alsoFile)
                    web = web.filter { it.id != w.id }
                    webToDelete = null
                }) { Text(if (w.finished) "Remove" else "Cancel download") }
            },
            dismissButton = { TextButton(onClick = { webToDelete = null }) { Text("Keep") } }
        )
    }
}

@Composable
private fun StreamCard(activity: MainActivity, s: StreamJob) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 6.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(s.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp))
                val c = when {
                    s.failed -> MaterialTheme.colorScheme.error
                    s.finished -> Color(0xFF8BC7FF)
                    else -> MaterialTheme.colorScheme.primary
                }
                Card(colors = CardDefaults.cardColors(containerColor = c.copy(alpha = 0.18f))) {
                    Text("Video • " + (if (s.failed) "Failed" else s.state), Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall, color = c)
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(end = 8.dp)) {
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
            }
            if (s.failed && s.state != "Cancelled") {
                Text(s.state.removePrefix("Failed: "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${(s.progress * 100).toInt()}%  •  ${Format.size(s.bytes)}",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (s.finished) TextButton(onClick = { Opener.openFile(activity, java.io.File(s.file)) }) { Text("Open") }
                if (!s.finished && !s.failed) TextButton(onClick = { HlsDownloads.cancel(s.id) }) { Text("Stop") }
                IconButton(onClick = { HlsDownloads.remove(s.id, deleteFile = !s.finished) }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Remove")
                }
            }
        }
    }
}

@Composable
private fun WebCard(w: WebDownload, onOpen: () -> Unit, onDelete: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(enabled = w.finished, onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 6.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    w.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                val c = when {
                    w.failed -> MaterialTheme.colorScheme.error
                    w.finished -> Color(0xFF8BC7FF)
                    else -> MaterialTheme.colorScheme.primary
                }
                Card(colors = CardDefaults.cardColors(containerColor = c.copy(alpha = 0.18f))) {
                    Text("Web • ${w.stateText}", Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall, color = c)
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(end = 8.dp)) {
                LinearProgressIndicator(
                    progress = { w.progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (w.finished) Color(0xFF8BC7FF) else MaterialTheme.colorScheme.primary,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (w.total > 0) "${(w.progress * 100).toInt()}%  •  ${Format.size(w.done)} of ${Format.size(w.total)}"
                    else Format.size(w.done),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                if (w.finished) TextButton(onClick = onOpen) { Text("Open") }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Remove") }
            }
        }
    }
}

@Composable
private fun StatsBar(all: List<TorrentItem>) {
    val down = all.sumOf { it.downRate.toLong() }
    val up = all.sumOf { it.upRate.toLong() }
    val anyRunning = all.any { !it.paused }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "↓ ${Format.speed(down)}   ↑ ${Format.speed(up)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = { if (anyRunning) TorrentEngine.pauseAll() else TorrentEngine.resumeAll() }) {
            Text(if (anyRunning) "Pause all" else "Resume all")
        }
    }
}

@Composable
private fun BatteryBanner(onAllow: () -> Unit, onDismiss: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Faster downloads with the screen off", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Android slows apps down to save battery. Let Clean Torrent run freely so downloads " +
                    "don't crawl when your phone is locked.",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = onAllow) { Text("Allow") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onDismiss) { Text("Not now") }
            }
        }
    }
}

@Composable
fun InfoBanner(text: String) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Text(text, Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
    }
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
private fun TorrentCard(t: TorrentItem, onClick: () -> Unit, onToggle: () -> Unit, onDelete: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 6.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    t.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                StatusPill(t)
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(end = 8.dp)) {
                LinearProgressIndicator(
                    progress = { t.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = progressColor(t),
                )
            }
            Spacer(Modifier.height(8.dp))
            val pct = (t.progress * 100).toInt()
            val sizeText = if (t.total > 0) "${Format.size(t.done)} of ${Format.size(t.total)}" else ""
            Text(
                listOf("$pct%", sizeText, if (!t.paused && !t.finished) Format.eta(t.total - t.done, t.downRate) else "")
                    .filter { it.isNotBlank() }.joinToString("  •  "),
                style = MaterialTheme.typography.bodySmall
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (t.paused) "" else listOf(
                        "↓ ${Format.speed(t.downRate.toLong())}",
                        "↑ ${Format.speed(t.upRate.toLong())}",
                        "${t.peers} peers",
                    ).joinToString("  •  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onToggle) {
                    if (t.paused) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    } else Text("Pause")
                }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
            }
            t.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
fun progressColor(t: TorrentItem): Color = when {
    t.error != null -> MaterialTheme.colorScheme.error
    t.finished -> Color(0xFF8BC7FF)
    t.paused -> Color(0xFF8A939C)
    else -> MaterialTheme.colorScheme.primary
}

@Composable
fun StatusPill(t: TorrentItem) {
    val c = progressColor(t)
    Card(colors = CardDefaults.cardColors(containerColor = c.copy(alpha = 0.18f))) {
        Text(
            t.state,
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = c
        )
    }
}

@Composable
private fun AddDialog(activity: MainActivity, onDismiss: () -> Unit) {
    var link by remember { mutableStateOf(activity.clipboardLink() ?: "") }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { onDismiss(); activity.addTorrentUri(uri) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add torrent") },
        text = {
            Column {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Magnet or web link") },
                    placeholder = { Text("magnet:?… or https://…") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
                if (link.isBlank()) {
                    Text(
                        "Paste a magnet link, a link to a file, or a web page with a video or file on it. " +
                            "Tip: copy the link first and it's pasted here for you.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { pickFile.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open a .torrent file") }
            }
        },
        confirmButton = {
            Button(enabled = link.isNotBlank(), onClick = { activity.addLink(link); onDismiss() }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun PickFilesDialog(p: PendingTorrent, onConfirm: (Set<Int>) -> Unit, onDismiss: () -> Unit) {
    var wanted by remember(p) { mutableStateOf(p.files.map { it.index }.toSet()) }
    val total = p.files.filter { it.index in wanted }.sumOf { it.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${wanted.size} of ${p.files.size} files • ${Format.size(total)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = {
                        wanted = if (wanted.size == p.files.size) emptySet() else p.files.map { it.index }.toSet()
                    }) { Text(if (wanted.size == p.files.size) "None" else "All") }
                }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(p.files, key = { it.index }) { f ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                wanted = if (f.index in wanted) wanted - f.index else wanted + f.index
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = f.index in wanted, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(Format.size(f.size), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = wanted.isNotEmpty(), onClick = { onConfirm(wanted) }) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun DeleteDialog(t: TorrentItem, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    var alsoFiles by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove torrent?") },
        text = {
            Column {
                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.clickable { alsoFiles = !alsoFiles },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = alsoFiles, onCheckedChange = { alsoFiles = it })
                    Spacer(Modifier.width(4.dp))
                    Text("Also delete downloaded files")
                }
            }
        },
        confirmButton = {
            Button(onClick = { TorrentEngine.remove(t.hash, alsoFiles); onDismiss(); onDeleted() }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
