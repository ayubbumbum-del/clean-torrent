package app.cleantorrent

import android.webkit.URLUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL

/** Something on a web page we can download. */
data class Candidate(
    val kind: Kind,
    val url: String,
    val name: String,
) {
    enum class Kind(val label: String) { MAGNET("Magnet link"), TORRENT(".torrent file"), VIDEO("Video"), STREAM("Video (stream)"), AUDIO("Audio"), IMAGE("Image"), FILE("File") }
}

sealed class Resolved {
    data class Magnet(val link: String) : Resolved()
    data class TorrentFile(val bytes: ByteArray) : Resolved()
    data class Direct(val url: String, val name: String, val size: Long, val mime: String?) : Resolved()
    data class Choices(val pageUrl: String, val title: String, val items: List<Candidate>) : Resolved()
    data class Failed(val message: String) : Resolved()
}

/**
 * Figures out what a web link points to. Works with:
 *  - direct file links (videos, music, zips, apks, pdfs…)
 *  - .torrent links and magnet links
 *  - pages that contain a normal video/audio file or links to files/torrents
 * It does not get around DRM or other copy protection; those sites get a clear message.
 */
object LinkResolver {
    const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    private const val MAX_PAGE = 3 * 1024 * 1024
    private const val MAX_TORRENT = 10 * 1024 * 1024

    private val videoExt = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "3gp", "ts", "mpg", "mpeg")
    private val audioExt = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma")
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val fileExt = setOf(
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk", "xapk", "apks", "pdf", "epub", "mobi", "cbz", "cbr",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "iso", "img", "exe", "msi", "dmg", "deb", "srt", "ass"
    )
    private val streamExt = setOf("m3u8", "mpd", "ism", "f4m")

    fun looksLikeWebLink(text: String) = text.trim().let { it.startsWith("http://", true) || it.startsWith("https://", true) }

    suspend fun resolve(rawUrl: String): Resolved = withContext(Dispatchers.IO) {
        val url = rawUrl.trim()
        runCatching { resolveInner(url) }.getOrElse { e ->
            Resolved.Failed(
                when (e) {
                    is java.net.UnknownHostException -> "Couldn't reach that site. Check the link and your internet."
                    is java.net.SocketTimeoutException -> "The site took too long to answer. Try again."
                    is javax.net.ssl.SSLException -> "Couldn't make a secure connection to that site."
                    else -> "Couldn't open that link (${e.message ?: e.javaClass.simpleName})."
                }
            )
        }
    }

    private fun resolveInner(url: String): Resolved {
        if (url.startsWith("magnet:", true)) return Resolved.Magnet(url)
        if (extOf(url) == "m3u8") return streamChoice(url, url)
        if (extOf(url) in streamExt) return streamMessage()

        val conn = open(url)
        val code = conn.responseCode
        if (code == 401 || code == 403) {
            conn.disconnect()
            return Resolved.Failed("That site blocked the download (it needs a login or doesn't allow apps). Error $code.")
        }
        if (code == 404 || code == 410) { conn.disconnect(); return Resolved.Failed("Nothing found at that link (error $code).") }
        if (code >= 400) { conn.disconnect(); return Resolved.Failed("The site answered with an error ($code).") }

        val finalUrl = conn.url.toString()
        val mime = conn.contentType?.substringBefore(';')?.trim()?.lowercase()
        val disposition = conn.getHeaderField("Content-Disposition")
        val length = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        val ext = extOf(finalUrl)

        // .torrent file
        if (mime == "application/x-bittorrent" || ext == "torrent" || disposition?.contains(".torrent", true) == true) {
            val bytes = conn.inputStream.use { it.readNBytesCompat(MAX_TORRENT) }
            conn.disconnect()
            return if (TorrentEngine.preview(bytes) != null) Resolved.TorrentFile(bytes)
            else Resolved.Failed("That .torrent file looks broken.")
        }

        // Streams (HLS / DASH): not a single file.
        if (ext == "m3u8" || mime in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl")) {
            conn.disconnect()
            return streamChoice(finalUrl, url)
        }
        if (ext in streamExt || mime == "application/dash+xml") {
            conn.disconnect()
            return streamMessage()
        }

        // Anything that isn't a web page is a file: download it directly.
        val isHtml = mime == null || mime.contains("html") || mime == "application/xhtml+xml"
        if (!isHtml || disposition?.contains("attachment", true) == true) {
            conn.disconnect()
            val name = URLUtil.guessFileName(finalUrl, disposition, mime)
            return Resolved.Direct(finalUrl, name, length, mime)
        }

        // A web page: look for things to download on it.
        val html = conn.inputStream.use { it.readNBytesCompat(MAX_PAGE) }.toString(Charsets.UTF_8)
        conn.disconnect()
        return scanPage(finalUrl, html)
    }

    private fun scanPage(pageUrl: String, html: String): Resolved {
        val doc = Jsoup.parse(html, pageUrl)
        val title = doc.title().ifBlank { URL(pageUrl).host }
        val found = LinkedHashMap<String, Candidate>()
        var sawStream = false
        var sawDrm = false

        fun add(kind: Candidate.Kind, rawUrl: String, label: String?) {
            val u = rawUrl.trim()
            if (u.isEmpty() || u.startsWith("blob:") || u.startsWith("data:") || u.startsWith("javascript:")) {
                if (u.startsWith("blob:")) sawStream = true
                return
            }
            if (extOf(u) == "m3u8" && kind != Candidate.Kind.STREAM) { add(Candidate.Kind.STREAM, u, label ?: title); return }
            if (extOf(u) in streamExt && kind != Candidate.Kind.STREAM) { sawStream = true; return }
            if (found.containsKey(u)) return
            val name = label?.trim()?.takeIf { it.isNotEmpty() && it.length < 120 }
                ?: URLUtil.guessFileName(u, null, null)
            found[u] = Candidate(kind, u, name)
        }

        // Magnet and .torrent links
        doc.select("a[href^=magnet:]").forEach { add(Candidate.Kind.MAGNET, it.attr("href"), it.text().ifBlank { null }) }
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href")
            if (extOf(href) == "torrent") add(Candidate.Kind.TORRENT, href, a.text().ifBlank { null })
        }

        // <video>/<audio> tags
        doc.select("video[src], video source[src]").forEach { add(Candidate.Kind.VIDEO, it.absUrl("src"), null) }
        doc.select("audio[src], audio source[src]").forEach { add(Candidate.Kind.AUDIO, it.absUrl("src"), null) }

        // Social/share tags many sites use for their main video or audio
        listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream").forEach { p ->
            doc.select("meta[property=$p], meta[name=$p]").forEach { m ->
                val c = m.absUrl("content").ifBlank { m.attr("content") }
                if (c.isNotBlank() && (extOf(c) in videoExt || extOf(c) in streamExt)) add(Candidate.Kind.VIDEO, c, title)
            }
        }
        doc.select("meta[property=og:audio], meta[property=og:audio:url]").forEach {
            add(Candidate.Kind.AUDIO, it.absUrl("content"), title)
        }

        // Plain links to files
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href")
            val label = a.text().ifBlank { null }
            when (extOf(href)) {
                in videoExt -> add(Candidate.Kind.VIDEO, href, label)
                in audioExt -> add(Candidate.Kind.AUDIO, href, label)
                in fileExt -> add(Candidate.Kind.FILE, href, label)
                in imageExt -> if (a.selectFirst("img") != null) add(Candidate.Kind.IMAGE, href, label)
                "m3u8" -> add(Candidate.Kind.STREAM, href, label ?: title)
                in streamExt -> sawStream = true
            }
        }

        // Direct file URLs written inside the page's scripts (common for simple video players)
        Regex("""https?://[^\s"'<>\\]+?\.(mp4|webm|m4v|mov|mp3|m4a|m3u8)(\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(html).take(40).forEach { m ->
                val u = m.value.replace("\\/", "/")
                when (m.groupValues[1].lowercase()) {
                    "m3u8" -> add(Candidate.Kind.STREAM, u, title)
                    "mp3", "m4a" -> add(Candidate.Kind.AUDIO, u, null)
                    else -> add(Candidate.Kind.VIDEO, u, null)
                }
            }

        if (html.contains("widevine", true) || html.contains("playready", true) || html.contains("fairplay", true)) sawDrm = true

        val items = found.values
            .sortedBy { listOf(Candidate.Kind.MAGNET, Candidate.Kind.TORRENT, Candidate.Kind.VIDEO, Candidate.Kind.STREAM, Candidate.Kind.AUDIO, Candidate.Kind.FILE, Candidate.Kind.IMAGE).indexOf(it.kind) }
            .take(60)

        if (items.isNotEmpty()) return Resolved.Choices(pageUrl, title, items)
        return when {
            sawDrm -> Resolved.Failed(
                "This site protects its videos with copy protection (DRM), so they can't be downloaded by any app."
            )
            sawStream -> streamMessage()
            else -> Resolved.Failed(
                "No downloadable file found on this page. Many big video and social sites load their videos " +
                    "in a protected way that can't be saved. Try a direct link to the file, or a torrent/magnet link."
            )
        }
    }

    private fun streamChoice(url: String, page: String): Resolved {
        val name = URLUtil.guessFileName(url, null, null).removeSuffix(".m3u8").removeSuffix(".bin")
        return Resolved.Choices(page, "Video stream", listOf(Candidate(Candidate.Kind.STREAM, url, name.ifBlank { "video" })))
    }

    private fun streamMessage() = Resolved.Failed(
        "This video is a live stream split into many small pieces, not one file, so Clean Torrent can't save it."
    )

    private fun open(url: String): HttpURLConnection {
        var current = URL(url)
        repeat(8) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: return c
                c.disconnect()
                current = URL(current, loc) // handles http->https and relative redirects
            } else return c
        }
        error("Too many redirects")
    }

    fun extOf(url: String): String =
        url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
