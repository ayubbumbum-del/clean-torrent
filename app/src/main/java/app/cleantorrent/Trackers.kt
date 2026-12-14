package app.cleantorrent

import android.content.Context
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL

/**
 * Extra public trackers added to every torrent. More trackers = more people found = faster downloads.
 * A fresh list is fetched once a day; a built-in list is used until then.
 */
object Trackers {
    private const val LIST_URL = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val builtIn = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://opentracker.io:6969/announce",
        "udp://tracker.theoks.net:6969/announce",
        "udp://tracker-udp.gbitt.info:80/announce",
        "udp://tracker.qu.ax:6969/announce",
        "udp://tracker.0x7c0.com:6969/announce",
        "udp://open.free-tracker.ga:6969/announce",
        "http://tracker.opentrackr.org:1337/announce",
        "https://tracker.tamersunion.org:443/announce",
        "http://tracker.bt4g.com:2095/announce",
    )

    @Volatile private var cached: List<String>? = null

    fun list(context: Context): List<String> {
        cached?.let { return it }
        val saved = context.getSharedPreferences("trackers", Context.MODE_PRIVATE).getString("list", null)
        val parsed = saved?.lines()?.map { it.trim() }?.filter { it.contains("://") }.orEmpty()
        return (parsed + builtIn).distinct().also { cached = it }
    }

    /** Call from a background thread. */
    fun refreshIfOld(context: Context) {
        val sp = context.getSharedPreferences("trackers", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong("fetched", 0) < DAY_MS) return
        runCatching {
            val conn = URL(LIST_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val urls = text.lines().map { it.trim() }.filter { it.contains("://") }
            if (urls.size >= 5) {
                sp.edit().putString("list", urls.joinToString("\n"))
                    .putLong("fetched", System.currentTimeMillis()).apply()
                cached = null
            }
        }.onFailure { Log.w("Trackers", "refresh failed", it) }
    }
}
