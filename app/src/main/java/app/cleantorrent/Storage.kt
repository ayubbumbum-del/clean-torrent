package app.cleantorrent

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import java.io.File

/** Where downloads go, and whether we're allowed to write there. */
object Storage {
    private const val PREFS = "settings"
    private const val KEY_DIR = "save_dir"

    fun hasFullAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    private fun defaultPublicDir(): File =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "CleanTorrent"
        )

    /** Private folder that always works, even without file permission. */
    private fun fallbackDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "Downloads")

    fun saveDir(context: Context): File {
        val chosen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DIR, null)
        val dir = when {
            !hasFullAccess(context) -> fallbackDir(context)
            chosen != null -> File(chosen)
            else -> defaultPublicDir()
        }
        dir.mkdirs()
        return dir
    }

    fun setSaveDir(context: Context, path: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DIR, path).apply()
    }

    /** Turns a folder picked in the system picker into a normal file path. */
    fun treeUriToPath(uri: Uri): String? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val parts = docId.split(":", limit = 2)
        val volume = parts[0]
        val rel = parts.getOrElse(1) { "" }
        val root = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        return if (rel.isEmpty()) root else "$root/$rel"
    }
}
