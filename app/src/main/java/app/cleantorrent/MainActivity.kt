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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Where a pasted/shared web link is in being handled. */
sealed class LinkState {
    data class Working(val url: String) : LinkState()
    data class Result(val resolved: Resolved) : LinkState()
}

/** A .torrent waiting for the user to pick which files to download. */
class PendingTorrent(val bytes: ByteArray, val name: String, val files: List<PreviewFile>)

class MainActivity : ComponentActivity() {

    val pending = mutableStateOf<PendingTorrent?>(null)
    val linkState = mutableStateOf<LinkState?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TorrentService.start(this)
        handleIncoming(intent)
        setContent {
            MaterialTheme(colorScheme = AppColors) {
                Surface(color = MaterialTheme.colorScheme.background) { AppRoot(this) }
            }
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
                val magnet = Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE).find(text)?.value
                val web = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text)?.value
                when {
                    magnet != null -> addMagnet(magnet)
                    web != null -> addLink(web)
                    else -> Toast.makeText(this, "No link found in what you shared", Toast.LENGTH_SHORT).show()
                }
            }
        }
        intent.action = null
    }

    /** Any link: magnet, .torrent URL, direct file, or a web page to look through. */
    fun addLink(text: String) {
        val link = text.trim()
        when {
            link.startsWith("magnet:", true) -> addMagnet(link)
            LinkResolver.looksLikeWebLink(link) -> {
                linkState.value = LinkState.Working(link)
                lifecycleScope.launch {
                    val r = LinkResolver.resolve(link)
                    // User may have cancelled while we were looking.
                    if (linkState.value == LinkState.Working(link)) handleResolved(r)
                }
            }
            else -> Toast.makeText(this, "Paste a magnet link or a web link (starting with http)", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleResolved(r: Resolved) {
        when (r) {
            is Resolved.Magnet -> { linkState.value = null; addMagnet(r.link) }
            is Resolved.TorrentFile -> { linkState.value = null; addTorrentBytes(r.bytes) }
            else -> linkState.value = LinkState.Result(r)
        }
    }

    /** User picked something from a page. */
    fun pickCandidate(pageUrl: String, c: Candidate) {
        when (c.kind) {
            Candidate.Kind.MAGNET -> { linkState.value = null; addMagnet(c.url) }
            Candidate.Kind.TORRENT -> {
                linkState.value = LinkState.Working(c.url)
                lifecycleScope.launch {
                    val r = LinkResolver.resolve(c.url)
                    if (linkState.value == LinkState.Working(c.url)) handleResolved(r)
                }
            }
            Candidate.Kind.STREAM -> {
                linkState.value = LinkState.Working(c.url)
                lifecycleScope.launch {
                    val problem = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        HlsDownloads.problemWith(c.url, pageUrl)
                    }
                    if (linkState.value != LinkState.Working(c.url)) return@launch
                    if (problem != null) {
                        linkState.value = LinkState.Result(Resolved.Failed(problem))
                    } else {
                        linkState.value = null
                        HlsDownloads.start(this@MainActivity, c.url, c.name, pageUrl)
                        Toast.makeText(this@MainActivity, "Saving video…", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            else -> {
                linkState.value = null
                WebDownloads.enqueue(this, c.url, fileNameFor(c), pageUrl)
            }
        }
    }

    private fun fileNameFor(c: Candidate): String {
        val fromUrl = android.webkit.URLUtil.guessFileName(c.url, null, null)
        val ext = LinkResolver.extOf(c.url)
        // Prefer a readable name from the page, keeping the real file extension.
        val nice = c.name.takeIf { it != fromUrl && ext.isNotEmpty() && !it.endsWith(".$ext", true) }
        return if (nice != null) "$nice.$ext" else fromUrl
    }

    fun startDirect(d: Resolved.Direct) {
        linkState.value = null
        WebDownloads.enqueue(this, d.url, d.name, null)
    }

    fun addMagnet(link: String) {
        TorrentEngine.addMagnet(link, Storage.saveDir(this))
        Toast.makeText(this, "Added", Toast.LENGTH_SHORT).show()
    }

    /** Reads a .torrent; if it has several files, asks which ones to download. */
    fun addTorrentUri(uri: Uri) {
        val bytes = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            Toast.makeText(this, "Couldn't read that .torrent file", Toast.LENGTH_LONG).show()
            return
        }
        addTorrentBytes(bytes)
    }

    fun addTorrentBytes(bytes: ByteArray) {
        val preview = TorrentEngine.preview(bytes)
        if (preview == null) {
            Toast.makeText(this, "Couldn't read that .torrent file", Toast.LENGTH_LONG).show()
            return
        }
        if (preview.second.size > 1) {
            pending.value = PendingTorrent(bytes, preview.first, preview.second)
        } else {
            TorrentEngine.addTorrentFile(bytes, Storage.saveDir(this))
            Toast.makeText(this, "Added", Toast.LENGTH_SHORT).show()
        }
    }

    fun confirmPending(wanted: Set<Int>) {
        val p = pending.value ?: return
        pending.value = null
        TorrentEngine.addTorrentFile(p.bytes, Storage.saveDir(this), wanted)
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

    fun isBatteryUnrestricted(): Boolean =
        getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true

    @android.annotation.SuppressLint("BatteryLife")
    fun askBatteryUnrestricted() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    fun clipboardLink(): String? {
        val cm = getSystemService(ClipboardManager::class.java) ?: return null
        val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull() ?: return null
        return text.trim().takeIf { it.startsWith("magnet:", true) || LinkResolver.looksLikeWebLink(it) }
    }
}

val AppColors = darkColorScheme(
    primary = Color(0xFF5FD4A8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF1E6B52),
    onPrimaryContainer = Color(0xFFD5FFEE),
    secondaryContainer = Color(0xFF26332E),
    onSecondaryContainer = Color(0xFFCDE9DC),
    background = Color(0xFF101418),
    surface = Color(0xFF101418),
    surfaceVariant = Color(0xFF1C2228),
    surfaceContainer = Color(0xFF171C21),
    surfaceContainerHigh = Color(0xFF1C2228),
    surfaceContainerHighest = Color(0xFF222930),
)

/** Simple screen switching: list, details of one torrent, or settings. */
@Composable
private fun AppRoot(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf("list") }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    BackHandler(enabled = screen != "list") { screen = "list" }

    when {
        screen == "settings" -> SettingsScreen(activity, onBack = { screen = "list" })
        screen.startsWith("details:") -> DetailsScreen(
            activity,
            hash = screen.removePrefix("details:"),
            onBack = { screen = "list" }
        )
        else -> ListScreen(
            activity,
            onOpen = { screen = "details:$it" },
            onSettings = { screen = "settings" }
        )
    }

    activity.linkState.value?.let { s -> LinkDialogs(activity, s) }

    activity.pending.value?.let { p ->
        PickFilesDialog(
            p,
            onConfirm = { activity.confirmPending(it) },
            onDismiss = { activity.pending.value = null }
        )
    }
}
