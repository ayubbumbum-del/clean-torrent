package app.cleantorrent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun LinkDialogs(activity: MainActivity, state: LinkState) {
    val close = { activity.linkState.value = null }
    when (state) {
        is LinkState.Working -> AlertDialog(
            onDismissRequest = close,
            title = { Text("Opening link…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(state.url, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
        )

        is LinkState.Result -> when (val r = state.resolved) {
            is Resolved.Failed -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Can't download this") },
                text = { Text(r.message) },
                confirmButton = { Button(onClick = close) { Text("OK") } }
            )

            is Resolved.Direct -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Download file?") },
                text = {
                    Column {
                        Text(r.name, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            listOfNotNull(
                                if (r.size > 0) Format.size(r.size) else "Size unknown",
                                r.mime
                            ).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Saves to Download/CleanTorrent", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = { Button(onClick = { activity.startDirect(r) }) { Text("Download") } },
                dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
            )

            is Resolved.Choices -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Found on this page", maxLines = 1) },
                text = {
                    Column {
                        Text(r.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("Tap what you want to download:", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        LazyColumn(Modifier.heightIn(max = 400.dp)) {
                            items(r.items, key = { it.url }) { c ->
                                Card(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                        .clickable { activity.pickCandidate(r.pageUrl, c) },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(c.kind.label, style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary)
                                        Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium)
                                        Text(c.url, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = close) { Text("Close") } }
            )

            // Magnet / torrent results are handled straight away and never shown here.
            else -> close()
        }
    }
}
