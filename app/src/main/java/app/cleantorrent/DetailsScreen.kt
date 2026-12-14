package app.cleantorrent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(activity: MainActivity, hash: String, onBack: () -> Unit) {
    var details by remember { mutableStateOf<TorrentDetails?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(hash, refreshTick) {
        while (true) {
            details = TorrentEngine.details(hash)
            loaded = true
            delay(1000)
        }
    }
    // Torrent was removed (or never existed): go back.
    LaunchedEffect(details, loaded) { if (loaded && details == null) onBack() }

    val d = details
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(d?.item?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete")
                    }
                }
            )
        }
    ) { pad ->
        if (d == null) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                listOf("Info", "Files (${d.files.size})", "Peers (${d.peers.size})").forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) })
                }
            }
            when (tab) {
                0 -> InfoTab(activity, d) { refreshTick++ }
                1 -> FilesTab(activity, d) { refreshTick++ }
                else -> PeersTab(d)
            }
        }
    }

    if (confirmDelete && d != null) {
        DeleteDialog(d.item, onDismiss = { confirmDelete = false }, onDeleted = onBack)
    }
}

@Composable
private fun InfoTab(activity: MainActivity, d: TorrentDetails, changed: () -> Unit) {
    val t = d.item
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${(t.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(t)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { t.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = progressColor(t)
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { if (t.paused) TorrentEngine.resume(t.hash) else TorrentEngine.pause(t.hash); changed() },
                            modifier = Modifier.weight(1f)
                        ) { Text(if (t.paused) "Resume" else "Pause") }
                        val single = d.files.singleOrNull()
                        if (t.finished && single != null) {
                            FilledTonalButton(
                                onClick = { Opener.openFile(activity, File(t.savePath, single.path)) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Open") }
                        }
                    }
                    t.error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            InfoCard {
                Row2("Downloaded", "${Format.size(t.done)} of ${Format.size(t.total)}")
                Row2("Download speed", Format.speed(t.downRate.toLong()))
                Row2("Upload speed", Format.speed(t.upRate.toLong()))
                if (!t.paused && !t.finished) Row2("Time left", Format.eta(t.total - t.done, t.downRate).ifBlank { "—" })
                Row2("Peers", "${t.peers} connected (${t.seeds} with the full file)")
                Row2("Shared", "${Format.size(t.uploaded)} uploaded • ratio ${ratio(t)}")
                if (t.addedTime > 0) Row2("Added", DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t.addedTime * 1000)))
            }
        }
        item {
            InfoCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Download in order", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Gets the start of files first, so you can begin watching videos sooner",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = t.sequential, onCheckedChange = { TorrentEngine.setSequential(t.hash, it); changed() })
                }
            }
        }
        item {
            InfoCard {
                Text("Saved in", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(t.savePath, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Text("Info hash", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(t.hash, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { Opener.copy(activity, "Magnet link", d.magnet) }, Modifier.weight(1f)) {
                    Text("Copy link")
                }
                OutlinedButton(onClick = { Opener.share(activity, d.magnet) }, Modifier.weight(1f)) {
                    Text("Share link")
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { TorrentEngine.reannounce(t.hash) }, Modifier.weight(1f)) {
                    Text("Find more peers")
                }
                OutlinedButton(onClick = { TorrentEngine.recheck(t.hash) }, Modifier.weight(1f)) {
                    Text("Check files")
                }
            }
        }
    }
}

private fun ratio(t: TorrentItem): String =
    if (t.downloaded <= 0) "—" else String.format(Locale.US, "%.2f", t.uploaded.toDouble() / t.downloaded)

@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

@Composable
private fun Row2(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f))
        Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.6f))
    }
}

@Composable
private fun FilesTab(activity: MainActivity, d: TorrentDetails, changed: () -> Unit) {
    if (d.files.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Getting the file list…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val allWanted = d.files.all { it.wanted }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${d.files.count { it.wanted }} of ${d.files.size} selected • tap a finished file to open it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 8.dp)
            )
            TextButton(onClick = { TorrentEngine.setAllFilesWanted(d.item.hash, !allWanted); changed() }) {
                Text(if (allWanted) "Select none" else "Select all")
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(d.files, key = { it.index }) { f ->
                val pct = if (f.size > 0) f.done.toFloat() / f.size else 1f
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = f.done >= f.size) {
                            Opener.openFile(activity, File(d.item.savePath, f.path))
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = f.wanted,
                        onCheckedChange = { TorrentEngine.setFileWanted(d.item.hash, f.index, it); changed() }
                    )
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(progress = { pct.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${(pct * 100).toInt()}% of ${Format.size(f.size)}" + if (f.done >= f.size) " • tap to open" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PeersTab(d: TorrentDetails) {
    if (d.peers.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (d.item.paused) "Paused" else "Looking for peers…",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(d.peers) { p ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row {
                        Text(p.ip, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text("${(p.progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "${p.client}  •  ↓ ${Format.speed(p.down.toLong())}  ↑ ${Format.speed(p.up.toLong())}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
