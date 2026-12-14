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

/** A .torrent waiting for the user to pick which files to download. */
class PendingTorrent(val bytes: ByteArray, val name: String, val files: List<PreviewFile>)

class MainActivity : ComponentActivity() {

    val pending = mutableStateOf<PendingTorrent?>(null)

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
                Regex("magnet:\\?\\S+", RegexOption.IGNORE_CASE).find(text)?.let { addMagnet(it.value) }
            }
        }
        intent.action = null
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
        val preview = bytes?.let { TorrentEngine.preview(it) }
        if (bytes == null || preview == null) {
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

    fun clipboardMagnet(): String? {
        val cm = getSystemService(ClipboardManager::class.java) ?: return null
        val text = runCatching { cm.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull() ?: return null
        return text.trim().takeIf { it.startsWith("magnet:", true) }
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

    activity.pending.value?.let { p ->
        PickFilesDialog(
            p,
            onConfirm = { activity.confirmPending(it) },
            onDismiss = { activity.pending.value = null }
        )
    }
}
