package app.cleantorrent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A video stream (HLS, the ".m3u8" kind) being saved as one file. */
data class StreamJob(
    val id: Long,
    val name: String,
    val file: String,
    val segDone: Int,
    val segTotal: Int,
    val bytes: Long,
    val state: String,      // "Downloading", "Done", "Failed: …", "Cancelled"
) {
    val finished get() = state == "Done"
    val failed get() = state.startsWith("Failed") || state == "Cancelled"
    val progress get() = if (segTotal > 0) segDone.toFloat() / segTotal else 0f
}

/**
 * Saves normal (unprotected) HLS video streams by downloading every piece and joining them.
 * Streams that are encrypted/protected are refused with a clear message; we don't get around protection.
 */
object HlsDownloads {
    private const val TAG = "HlsDownloads"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<Long, Job>()

    private val _list = MutableStateFlow<List<StreamJob>>(emptyList())
    val list: StateFlow<List<StreamJob>> = _list.asStateFlow()

    private fun update(id: Long, f: (StreamJob) -> StreamJob) {
        _list.value = _list.value.map { if (it.id == id) f(it) else it }
    }

    private data class Playlist(val lines: List<String>, val base: URL)

    private fun fetchText(url: URL, referer: String?): Playlist {
        var current = url
        repeat(8) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", LinkResolver.UA)
            referer?.let { c.setRequestProperty("Referer", it) }
            val code = c.responseCode
            if (code in 300..399) {
                current = URL(current, c.getHeaderField("Location") ?: error("bad redirect")); c.disconnect()
            } else {
                if (code >= 400) error("site error $code")
                val text = c.inputStream.bufferedReader().use { it.readText() }
                val final = c.url
                c.disconnect()
                return Playlist(text.lines().map { it.trim() }.filter { it.isNotEmpty() }, final)
            }
        }
        error("too many redirects")
    }

    /** Checks a stream quickly. Returns null if it can be saved, or a reason it can't. */
    fun problemWith(url: String, referer: String?): String? = runCatching {
        val media = resolveMedia(URL(url), referer)
        protectionOf(media)
    }.getOrElse { "Couldn't read this stream (${it.message})." }

    /** If it's a "master" playlist, pick the best quality variant. */
    private fun resolveMedia(url: URL, referer: String?): Playlist {
        val p = fetchText(url, referer)
        if (p.lines.none { it.startsWith("#EXT-X-STREAM-INF") }) return p
        var best: String? = null
        var bestBw = -1L
        p.lines.forEachIndexed { i, line ->
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                val next = p.lines.drop(i + 1).firstOrNull { !it.startsWith("#") }
                if (next != null && bw > bestBw) { bestBw = bw; best = next }
            }
        }
        return fetchText(URL(p.base, best ?: error("no video inside")), referer)
    }

    private fun protectionOf(media: Playlist): String? {
        val key = media.lines.firstOrNull { it.startsWith("#EXT-X-KEY") || it.startsWith("#EXT-X-SESSION-KEY") }
        if (key != null && !key.contains("METHOD=NONE")) {
            return "This video stream is encrypted (copy-protected), so it can't be saved."
        }
        if (media.lines.none { it.startsWith("#EXT-X-ENDLIST") }) {
            return "This is a live broadcast with no end, so it can't be saved as a file."
        }
        return null
    }

    fun start(context: Context, url: String, name: String, referer: String?) {
        val id = System.currentTimeMillis()
        val dir = Storage.saveDir(context)
        val clean = name.replace(Regex("""[\\/:*?"<>|]"""), "_").take(120).ifBlank { "video" }
            .removeSuffix(".m3u8")
        _list.value = listOf(StreamJob(id, clean, "", 0, 0, 0, "Starting")) + _list.value
        jobs[id] = scope.launch {
            runCatching {
                val media = resolveMedia(URL(url), referer)
                protectionOf(media)?.let { error(it) }
                val segs = media.lines.filter { !it.startsWith("#") }.map { URL(media.base, it) }
                if (segs.isEmpty()) error("the stream is empty")
                val init = media.lines.firstOrNull { it.startsWith("#EXT-X-MAP") }
                    ?.let { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
                    ?.let { URL(media.base, it) }
                val ext = if (init != null || segs.first().path.endsWith(".m4s") || segs.first().path.endsWith(".mp4")) "mp4" else "ts"
                var out = File(dir, "$clean.$ext")
                var n = 1
                while (out.exists()) out = File(dir, "$clean (${n++}).$ext")
                update(id) { it.copy(file = out.absolutePath, segTotal = segs.size, state = "Downloading") }

                out.outputStream().buffered().use { os ->
                    var total = 0L
                    val all = listOfNotNull(init) + segs
                    all.forEachIndexed { i, seg ->
                        if (!isActive) error("Cancelled")
                        val bytes = downloadWithRetry(seg, referer)
                        os.write(bytes)
                        total += bytes.size
                        val done = if (init != null) i else i + 1
                        update(id) { it.copy(segDone = done.coerceAtMost(segs.size), bytes = total) }
                    }
                }
                update(id) { it.copy(segDone = segs.size, state = "Done") }
                TorrentEngine.notifyFinished(clean)
            }.onFailure { e ->
                Log.w(TAG, "stream failed", e)
                val msg = e.message ?: e.javaClass.simpleName
                update(id) { it.copy(state = if (msg == "Cancelled" || !isActive) "Cancelled" else "Failed: $msg") }
            }
        }
    }

    private suspend fun downloadWithRetry(url: URL, referer: String?): ByteArray {
        var last: Throwable? = null
        repeat(4) { attempt ->
            runCatching {
                val c = url.openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", LinkResolver.UA)
                referer?.let { c.setRequestProperty("Referer", it) }
                if (c.responseCode >= 400) error("site error ${c.responseCode}")
                return c.inputStream.use { it.readBytes() }.also { c.disconnect() }
            }.onFailure { last = it }
            delay(1000L * (attempt + 1))
        }
        throw last ?: IllegalStateException("download failed")
    }

    fun cancel(id: Long) {
        jobs.remove(id)?.cancel()
        update(id) { if (it.finished) it else it.copy(state = "Cancelled") }
    }

    fun remove(id: Long, deleteFile: Boolean) {
        val job = _list.value.firstOrNull { it.id == id } ?: return
        jobs.remove(id)?.cancel()
        if ((deleteFile || !job.finished) && job.file.isNotEmpty()) File(job.file).delete()
        _list.value = _list.value.filter { it.id != id }
    }
}
