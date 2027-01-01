package app.cleantorrent

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import android.webkit.CookieManager

data class WebDownload(
    val id: Long,
    val name: String,
    val url: String,
    val done: Long,
    val total: Long,
    val status: Int,
    val reason: Int,
) {
    val finished get() = status == DownloadManager.STATUS_SUCCESSFUL
    val failed get() = status == DownloadManager.STATUS_FAILED
    val progress get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else if (finished) 1f else 0f
    val stateText get() = when (status) {
        DownloadManager.STATUS_PENDING -> "Starting"
        DownloadManager.STATUS_RUNNING -> "Downloading"
        DownloadManager.STATUS_PAUSED -> when (reason) {
            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi"
            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for internet"
            else -> "Retrying"
        }
        DownloadManager.STATUS_SUCCESSFUL -> "Done"
        DownloadManager.STATUS_FAILED -> when (reason) {
            DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Failed: phone is full"
            DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "Failed: file already exists"
            in 400..599 -> "Failed: site error $reason"
            else -> "Failed"
        }
        else -> ""
    }
}

/**
 * Normal web downloads, done by Android's own download service so they keep going
 * in the background and resume after network drops. Files go to Download/CleanTorrent.
 */
object WebDownloads {
    private const val PREFS = "web_downloads"

    private fun ids(context: Context): MutableSet<Long> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("ids", emptySet())!!.mapNotNull { it.toLongOrNull() }.toMutableSet()

    private fun saveIds(context: Context, ids: Set<Long>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet("ids", ids.map { it.toString() }.toSet()).apply()
    }

    fun enqueue(context: Context, url: String, fileName: String, referer: String?) {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return
        val safeName = fileName.replace(Regex("""[\\/:*?"<>|]"""), "_").take(150).ifBlank { "download" }
        runCatching {
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(safeName)
                .setDescription("Clean Torrent")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "CleanTorrent/$safeName")
                .addRequestHeader("User-Agent", LinkResolver.UA)
                .setAllowedOverMetered(!Prefs(context).wifiOnly)
                .setAllowedOverRoaming(true)
            referer?.let { req.addRequestHeader("Referer", it) }
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.let { req.addRequestHeader("Cookie", it) }
            val id = dm.enqueue(req)
            saveIds(context, ids(context).apply { add(id) })
            Toast.makeText(context, "Downloading $safeName", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Couldn't start download: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun list(context: Context): List<WebDownload> {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return emptyList()
        val wanted = ids(context)
        if (wanted.isEmpty()) return emptyList()
        val out = ArrayList<WebDownload>()
        runCatching {
            dm.query(DownloadManager.Query().setFilterById(*wanted.toLongArray()))?.use { c ->
                val iId = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val iTitle = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                val iUri = c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
                val iDone = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val iTotal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val iStatus = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val iReason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                while (c.moveToNext()) {
                    out += WebDownload(
                        c.getLong(iId), c.getString(iTitle) ?: "download", c.getString(iUri) ?: "",
                        c.getLong(iDone), c.getLong(iTotal), c.getInt(iStatus), c.getInt(iReason)
                    )
                }
            }
        }
        // Forget ones the user deleted from the system Downloads app.
        val present = out.map { it.id }.toSet()
        if (present.size != wanted.size) saveIds(context, present)
        return out.sortedByDescending { it.id }
    }

    /** Removes from the list; with deleteFile also deletes the downloaded file. */
    fun remove(context: Context, id: Long, deleteFile: Boolean) {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return
        val item = list(context).firstOrNull { it.id == id }
        if (item != null && (deleteFile || !item.finished)) runCatching { dm.remove(id) }
        saveIds(context, ids(context).apply { remove(id) })
    }

    fun open(context: Context, id: Long) {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return
        runCatching {
            val uri = dm.getUriForDownloadedFile(id) ?: error("missing")
            val mime = dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(Intent.createChooser(i, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(context, "Couldn't open that file", Toast.LENGTH_SHORT).show()
        }
    }
}
