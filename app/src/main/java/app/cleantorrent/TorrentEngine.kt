package app.cleantorrent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File

/** One row in the list. */
data class TorrentItem(
    val hash: String,
    val name: String,
    val progress: Float,
    val done: Long,
    val total: Long,
    val downRate: Int,
    val upRate: Int,
    val peers: Int,
    val seeds: Int,
    val state: String,
    val paused: Boolean,
    val finished: Boolean,
    val error: String?,
    val savePath: String,
)

/**
 * Wraps libtorrent. Keeps a list of torrents in memory, refreshes it every second,
 * and remembers torrents between app restarts.
 */
object TorrentEngine {
    private const val TAG = "TorrentEngine"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var session: SessionManager? = null
    private lateinit var appDir: File

    private val _torrents = MutableStateFlow<List<TorrentItem>>(emptyList())
    val torrents: StateFlow<List<TorrentItem>> = _torrents.asStateFlow()

    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages.asStateFlow()
    fun clearMessage() { _messages.value = null }

    private val stateFile get() = File(appDir, "torrents.json")
    private val metaDir get() = File(appDir, "meta").apply { mkdirs() }

    fun start(context: Context) {
        if (session != null) return
        appDir = context.filesDir
        val settings = SettingsPack()
            .setString(settings_pack.string_types.user_agent.swigValue(), "CleanTorrent/1.0")
            .activeDownloads(4)
        val sm = SessionManager(false)
        session = sm
        scope.launch {
            lock.withLock {
                sm.start(SessionParams(settings))
                restore(sm)
            }
            var tick = 0
            while (true) {
                refresh()
                if (++tick % 10 == 0) persist()
                delay(1000)
            }
        }
    }

    fun stop() {
        val sm = session ?: return
        runBlocking {
            lock.withLock {
                persistLocked(sm)
                runCatching { sm.stop() }
            }
        }
        session = null
    }

    // ---------- adding ----------

    fun addMagnet(magnet: String, saveDir: File) {
        val link = magnet.trim()
        if (!link.startsWith("magnet:", ignoreCase = true)) {
            _messages.value = "That doesn't look like a magnet link."
            return
        }
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                runCatching {
                    saveDir.mkdirs()
                    sm.download(link, saveDir, torrent_flags_t())
                    persistLocked(sm)
                }.onFailure { fail("Couldn't add magnet link", it) }
            }
            refresh()
        }
    }

    fun addTorrentFile(bytes: ByteArray, saveDir: File) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                runCatching {
                    val ti = TorrentInfo(bytes)
                    saveDir.mkdirs()
                    File(metaDir, ti.infoHash().toHex() + ".torrent").writeBytes(bytes)
                    sm.download(ti, saveDir, null, null, null, torrent_flags_t())
                    persistLocked(sm)
                }.onFailure { fail("Couldn't open that .torrent file", it) }
            }
            refresh()
        }
    }

    // ---------- controls ----------

    fun pause(hash: String) = withHandle(hash) { h ->
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.pause()
    }

    fun resume(hash: String) = withHandle(hash) { h ->
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.resume()
    }

    fun remove(hash: String, deleteFiles: Boolean) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                val h = findHandle(sm, hash) ?: return@withLock
                runCatching {
                    if (deleteFiles) sm.remove(h, SessionHandle.DELETE_FILES) else sm.remove(h)
                    File(metaDir, "$hash.torrent").delete()
                    persistLocked(sm)
                }.onFailure { fail("Couldn't remove torrent", it) }
            }
            refresh()
        }
    }

    private fun withHandle(hash: String, action: (TorrentHandle) -> Unit) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                findHandle(sm, hash)?.let { runCatching { action(it) } }
            }
            refresh()
        }
    }

    // ---------- internals ----------

    private fun handles(sm: SessionManager): List<TorrentHandle> =
        sm.swig().get_torrents().map { TorrentHandle(it) }.filter { it.isValid }

    private fun findHandle(sm: SessionManager, hash: String): TorrentHandle? =
        handles(sm).firstOrNull { it.infoHash().toHex() == hash }

    private suspend fun refresh() {
        val list = lock.withLock {
            val sm = session ?: return
            handles(sm).mapNotNull { h -> runCatching { toItem(h) }.getOrNull() }
        }
        _torrents.value = list.sortedBy { it.name.lowercase() }
    }

    private fun toItem(h: TorrentHandle): TorrentItem {
        val s = h.status()
        val hash = h.infoHash().toHex()
        val paused = s.flags().and_(TorrentFlags.PAUSED).non_zero()
        val err = s.errorCode()
        val name = s.name().ifBlank { "Getting info… ($hash)".take(40) }

        // Keep the .torrent once we know it, so restarts don't need to fetch it again.
        if (s.hasMetadata()) {
            val f = File(metaDir, "$hash.torrent")
            if (!f.exists()) h.torrentFile()?.let { ti -> runCatching { f.writeBytes(ti.bencode()) } }
        }

        val state = when {
            err != null && err.isError -> "Error"
            paused -> "Paused"
            else -> when (s.state()) {
                TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking"
                TorrentStatus.State.DOWNLOADING_METADATA -> "Getting info"
                TorrentStatus.State.DOWNLOADING -> "Downloading"
                TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING -> "Done"
                else -> "Waiting"
            }
        }
        return TorrentItem(
            hash = hash,
            name = name,
            progress = s.progress(),
            done = s.totalWantedDone(),
            total = s.totalWanted(),
            downRate = s.downloadPayloadRate(),
            upRate = s.uploadPayloadRate(),
            peers = s.numPeers(),
            seeds = s.numSeeds(),
            state = state,
            paused = paused,
            finished = s.isFinished || s.isSeeding,
            error = if (err != null && err.isError) err.message else null,
            savePath = h.savePath(),
        )
    }

    private suspend fun persist() = lock.withLock { session?.let { persistLocked(it) } }

    private fun persistLocked(sm: SessionManager) {
        runCatching {
            val arr = JSONArray()
            handles(sm).forEach { h ->
                val s = h.status()
                arr.put(
                    JSONObject()
                        .put("hash", h.infoHash().toHex())
                        .put("magnet", h.makeMagnetUri())
                        .put("savePath", h.savePath())
                        .put("paused", s.flags().and_(TorrentFlags.PAUSED).non_zero())
                )
            }
            val tmp = File(appDir, "torrents.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(stateFile)
        }.onFailure { Log.w(TAG, "save failed", it) }
    }

    private fun restore(sm: SessionManager) {
        if (!stateFile.exists()) return
        val arr = runCatching { JSONArray(stateFile.readText()) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            runCatching {
                val dir = File(o.getString("savePath")).apply { mkdirs() }
                val flags = if (o.optBoolean("paused")) TorrentFlags.PAUSED else torrent_flags_t()
                val meta = File(metaDir, o.getString("hash") + ".torrent")
                if (meta.exists()) {
                    sm.download(TorrentInfo(meta), dir, null, null, null, flags)
                } else {
                    sm.download(o.getString("magnet"), dir, flags)
                }
            }.onFailure { Log.w(TAG, "restore failed", it) }
        }
    }

    private fun fail(msg: String, t: Throwable) {
        Log.w(TAG, msg, t)
        _messages.value = "$msg: ${t.message ?: t.javaClass.simpleName}"
    }
}
