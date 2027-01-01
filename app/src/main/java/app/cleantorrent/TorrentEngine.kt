package app.cleantorrent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.AnnounceEntry
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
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
    val addedTime: Long,
    val sequential: Boolean,
    val uploaded: Long,
    val downloaded: Long,
    val hasMetadata: Boolean,
)

data class FileEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val done: Long,
    val wanted: Boolean,
)

data class PeerEntry(
    val ip: String,
    val client: String,
    val down: Int,
    val up: Int,
    val progress: Float,
)

data class TorrentDetails(
    val item: TorrentItem,
    val files: List<FileEntry>,
    val peers: List<PeerEntry>,
    val magnet: String,
)

/** A file inside a .torrent before it's added, for the "pick files" screen. */
data class PreviewFile(val index: Int, val path: String, val size: Long)

/**
 * Wraps libtorrent. Keeps a list of torrents in memory, refreshes it every second,
 * and remembers torrents (and their progress) between app restarts.
 */
object TorrentEngine {
    private const val TAG = "TorrentEngine"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var session: SessionManager? = null
    private lateinit var appDir: File
    private lateinit var prefs: Prefs

    private val _torrents = MutableStateFlow<List<TorrentItem>>(emptyList())
    val torrents: StateFlow<List<TorrentItem>> = _torrents.asStateFlow()

    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages.asStateFlow()
    fun clearMessage() { _messages.value = null }

    /** Lets other downloaders (video streams) use the same "finished" notification. */
    fun notifyFinished(name: String) { _finished.tryEmit(name) }

    /** Names of torrents that just finished downloading. */
    private val _finished = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val finished: SharedFlow<String> = _finished.asSharedFlow()

    /** True while Wi-Fi-only mode is holding downloads back. */
    private val _waitingForWifi = MutableStateFlow(false)
    val waitingForWifi: StateFlow<Boolean> = _waitingForWifi.asStateFlow()

    private val resumeDir get() = File(appDir, "resume").apply { mkdirs() }
    private val legacyStateFile get() = File(appDir, "torrents.json")
    private val legacyMetaDir get() = File(appDir, "meta")

    private val alertListener = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.METADATA_RECEIVED.swig(),
        )

        override fun alert(alert: Alert<*>) {
            runCatching {
                when (alert.type()) {
                    AlertType.SAVE_RESUME_DATA -> {
                        val a = alert as SaveResumeDataAlert
                        val hash = a.handle().infoHash().toHex()
                        val bytes = AddTorrentParams.writeResumeDataBuf(a.params())
                        val tmp = File(resumeDir, "$hash.tmp")
                        tmp.writeBytes(bytes)
                        tmp.renameTo(File(resumeDir, "$hash.resume"))
                    }
                    AlertType.TORRENT_FINISHED -> {
                        val h = (alert as TorrentAlert<*>).handle()
                        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                        // Ignore the "finished" that fires right after loading an already-complete torrent.
                        if (System.currentTimeMillis() - startedAt > 15_000) {
                            _finished.tryEmit(h.status().name())
                        }
                    }
                    AlertType.METADATA_RECEIVED -> {
                        (alert as TorrentAlert<*>).handle().saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                    }
                    else -> Unit
                }
            }.onFailure { Log.w(TAG, "alert failed", it) }
        }
    }

    private var startedAt = 0L
    private lateinit var appContext: Context
    /** Torrents we've already given the extra trackers to (this run). */
    private val boosted = HashSet<String>()

    private const val BOOTSTRAP =
        "dht.libtorrent.org:25401,router.bittorrent.com:6881,router.utorrent.com:6881," +
            "dht.transmissionbt.com:6881,dht.aelitis.com:6881"

    /** Settings tuned for speed: more peers, connect faster, use every way of finding people. */
    private fun fastSettings(): SettingsPack {
        val sp = SettingsPack()
        fun i(k: settings_pack.int_types, v: Int) = sp.setInteger(k.swigValue(), v)
        fun b(k: settings_pack.bool_types, v: Boolean) = sp.setBoolean(k.swigValue(), v)
        sp.setString(settings_pack.string_types.user_agent.swigValue(), "CleanTorrent/2.1")
        sp.setString(settings_pack.string_types.dht_bootstrap_nodes.swigValue(), BOOTSTRAP)
        i(settings_pack.int_types.connections_limit, 500)
        i(settings_pack.int_types.connection_speed, 50)
        i(settings_pack.int_types.torrent_connect_boost, 40)
        i(settings_pack.int_types.max_peerlist_size, 5000)
        i(settings_pack.int_types.peer_connect_timeout, 10)
        i(settings_pack.int_types.min_reconnect_time, 20)
        i(settings_pack.int_types.unchoke_slots_limit, 16)
        i(settings_pack.int_types.max_out_request_queue, 1500)
        i(settings_pack.int_types.max_allowed_in_request_queue, 2000)
        i(settings_pack.int_types.send_buffer_watermark, 3 * 1024)
        i(settings_pack.int_types.send_buffer_low_watermark, 1024)
        i(settings_pack.int_types.aio_threads, 4)
        i(settings_pack.int_types.hashing_threads, 2)
        i(settings_pack.int_types.checking_mem_usage, 2048)
        i(settings_pack.int_types.active_limit, 50)
        i(settings_pack.int_types.mixed_mode_algorithm, 1) // don't throttle uTP peers
        b(settings_pack.bool_types.announce_to_all_trackers, true)
        b(settings_pack.bool_types.announce_to_all_tiers, true)
        b(settings_pack.bool_types.enable_dht, true)
        b(settings_pack.bool_types.enable_lsd, true)
        b(settings_pack.bool_types.enable_upnp, true)
        b(settings_pack.bool_types.enable_natpmp, true)
        b(settings_pack.bool_types.enable_outgoing_utp, true)
        b(settings_pack.bool_types.enable_incoming_utp, true)
        b(settings_pack.bool_types.enable_outgoing_tcp, true)
        b(settings_pack.bool_types.enable_incoming_tcp, true)
        b(settings_pack.bool_types.smooth_connects, false)
        sp.activeDownloads(prefs.maxActive)
        return sp
    }

    /** Give a torrent the extra public trackers, once. */
    private fun boost(h: TorrentHandle, hash: String) {
        if (hash in boosted) return
        boosted.add(hash)
        if (!prefs.extraTrackers) return
        runCatching {
            val have = h.trackers().map { it.url() }.toHashSet()
            Trackers.list(appContext).filter { it !in have }.forEach { h.addTracker(AnnounceEntry(it)) }
            h.forceReannounce()
        }.onFailure { Log.w(TAG, "boost failed", it) }
    }

    fun start(context: Context) {
        if (session != null) return
        appDir = context.filesDir
        appContext = context.applicationContext
        prefs = Prefs(context)
        startedAt = System.currentTimeMillis()
        val settings = fastSettings()
        val sm = SessionManager(false)
        session = sm
        sm.addListener(alertListener)
        scope.launch {
            lock.withLock {
                sm.start(SessionParams(settings))
                applySettingsLocked(sm)
                restore(sm)
            }
            launch { Trackers.refreshIfOld(appContext) }
            var tick = 0
            while (true) {
                refresh()
                if (++tick % 30 == 0) saveAllResume(onlyIfNeeded = true)
                delay(1000)
            }
        }
    }

    fun stop() {
        val sm = session ?: return
        runBlocking {
            lock.withLock {
                runCatching {
                    handles(sm).forEach { it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) }
                }
            }
            delay(1500) // give libtorrent a moment to hand back the resume data
            lock.withLock { runCatching { sm.stop() } }
        }
        session = null
    }

    // ---------- settings ----------

    fun applySettings() {
        scope.launch { lock.withLock { session?.let { applySettingsLocked(it) } } }
    }

    private fun applySettingsLocked(sm: SessionManager) {
        runCatching {
            sm.downloadRateLimit(prefs.downLimitKb * 1024)
            sm.uploadRateLimit(prefs.upLimitKb * 1024)
            sm.maxActiveDownloads(prefs.maxActive)
        }.onFailure { Log.w(TAG, "settings failed", it) }
    }

    /** Called by the network watcher. */
    fun setNetworkAllowed(allowed: Boolean) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                _waitingForWifi.value = !allowed
                runCatching { if (allowed) sm.resume() else sm.pause() }
            }
        }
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
                }.onFailure { fail("Couldn't add magnet link", it) }
            }
            refresh()
        }
    }

    /** Reads the file list of a .torrent so the user can pick files before adding. */
    fun preview(bytes: ByteArray): Pair<String, List<PreviewFile>>? = runCatching {
        val ti = TorrentInfo(bytes)
        val fs = ti.files()
        ti.name() to (0 until fs.numFiles()).map { PreviewFile(it, fs.filePath(it), fs.fileSize(it)) }
    }.getOrNull()

    fun addTorrentFile(bytes: ByteArray, saveDir: File, wanted: Set<Int>? = null) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                runCatching {
                    val ti = TorrentInfo(bytes)
                    saveDir.mkdirs()
                    val prios = wanted?.let { w ->
                        Array(ti.numFiles()) { i -> if (i in w) Priority.DEFAULT else Priority.IGNORE }
                    }
                    sm.download(ti, saveDir, null, prios, null, torrent_flags_t())
                }.onFailure { fail("Couldn't open that .torrent file", it) }
            }
            refresh()
        }
    }

    // ---------- controls ----------

    fun pause(hash: String) = withHandle(hash) { h ->
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.pause()
        h.saveResumeData()
    }

    fun resume(hash: String) = withHandle(hash) { h ->
        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
        h.resume()
    }

    fun pauseAll() = forAll { if (!isPaused(it)) { it.unsetFlags(TorrentFlags.AUTO_MANAGED); it.pause() } }
    fun resumeAll() = forAll { if (isPaused(it)) { it.unsetFlags(TorrentFlags.AUTO_MANAGED); it.resume() } }

    fun setSequential(hash: String, on: Boolean) = withHandle(hash) { h ->
        if (on) h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) else h.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        h.saveResumeData()
    }

    fun setFileWanted(hash: String, index: Int, wanted: Boolean) = withHandle(hash) { h ->
        h.filePriority(index, if (wanted) Priority.DEFAULT else Priority.IGNORE)
        h.saveResumeData()
    }

    fun setAllFilesWanted(hash: String, wanted: Boolean) = withHandle(hash) { h ->
        val n = h.torrentFile()?.numFiles() ?: return@withHandle
        h.prioritizeFiles(Array(n) { if (wanted) Priority.DEFAULT else Priority.IGNORE })
        h.saveResumeData()
    }

    fun recheck(hash: String) = withHandle(hash) { it.forceRecheck() }
    fun reannounce(hash: String) = withHandle(hash) { it.forceReannounce() }

    fun remove(hash: String, deleteFiles: Boolean) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                val h = findHandle(sm, hash) ?: return@withLock
                runCatching {
                    if (deleteFiles) sm.remove(h, SessionHandle.DELETE_FILES) else sm.remove(h)
                    File(resumeDir, "$hash.resume").delete()
                }.onFailure { fail("Couldn't remove torrent", it) }
            }
            refresh()
        }
    }

    /** Everything the details screen shows. */
    suspend fun details(hash: String): TorrentDetails? = lock.withLock {
        val sm = session ?: return@withLock null
        val h = findHandle(sm, hash) ?: return@withLock null
        runCatching {
            val item = toItem(h)
            val files = h.torrentFile()?.let { ti ->
                val fs = ti.files()
                val progress = h.fileProgress(TorrentHandle.PIECE_GRANULARITY)
                val prios = h.filePriorities()
                (0 until fs.numFiles()).map { i ->
                    FileEntry(
                        index = i,
                        path = fs.filePath(i),
                        size = fs.fileSize(i),
                        done = progress.getOrElse(i) { 0L },
                        wanted = prios.getOrNull(i) != Priority.IGNORE,
                    )
                }
            } ?: emptyList()
            val peers = runCatching {
                h.peerInfo().map {
                    PeerEntry(it.ip(), it.client().ifBlank { "Unknown" }, it.downSpeed(), it.upSpeed(), it.progress())
                }.sortedByDescending { it.down }
            }.getOrDefault(emptyList())
            TorrentDetails(item, files, peers, h.makeMagnetUri())
        }.getOrNull()
    }

    private fun isPaused(h: TorrentHandle) = h.status().flags().and_(TorrentFlags.PAUSED).non_zero()

    private fun withHandle(hash: String, action: (TorrentHandle) -> Unit) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                findHandle(sm, hash)?.let { h -> runCatching { action(h) }.onFailure { Log.w(TAG, "action", it) } }
            }
            refresh()
        }
    }

    private fun forAll(action: (TorrentHandle) -> Unit) {
        scope.launch {
            lock.withLock {
                val sm = session ?: return@withLock
                handles(sm).forEach { h -> runCatching { action(h) } }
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
            handles(sm).mapNotNull { h ->
                runCatching {
                    val item = toItem(h)
                    boost(h, item.hash)
                    // "Stop when finished": don't keep uploading after the download completes.
                    if (prefs.stopWhenDone && item.finished && !item.paused) {
                        h.unsetFlags(TorrentFlags.AUTO_MANAGED)
                        h.pause()
                        item.copy(paused = true, state = "Done", upRate = 0)
                    } else item
                }.getOrNull()
            }
        }
        _torrents.value = list
    }

    private fun toItem(h: TorrentHandle): TorrentItem {
        val s = h.status()
        val hash = h.infoHash().toHex()
        val flags = s.flags()
        val paused = flags.and_(TorrentFlags.PAUSED).non_zero()
        val err = s.errorCode()
        val hasError = err != null && err.isError
        val finished = s.isFinished || s.isSeeding
        val state = when {
            hasError -> "Error"
            paused && finished -> "Done"
            paused -> "Paused"
            _waitingForWifi.value -> "Waiting for Wi-Fi"
            else -> when (s.state()) {
                TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA -> "Checking"
                TorrentStatus.State.DOWNLOADING_METADATA -> "Getting info"
                TorrentStatus.State.DOWNLOADING -> if (s.numPeers() == 0) "Looking for peers" else "Downloading"
                TorrentStatus.State.FINISHED -> "Done"
                TorrentStatus.State.SEEDING -> "Sharing"
                else -> "Waiting"
            }
        }
        return TorrentItem(
            hash = hash,
            name = s.name().ifBlank { "Getting info…" },
            progress = s.progress(),
            done = s.totalWantedDone(),
            total = s.totalWanted(),
            downRate = s.downloadPayloadRate(),
            upRate = s.uploadPayloadRate(),
            peers = s.numPeers(),
            seeds = s.numSeeds(),
            state = state,
            paused = paused,
            finished = finished,
            error = if (hasError) err.message else null,
            savePath = h.savePath(),
            addedTime = s.addedTime(),
            sequential = flags.and_(TorrentFlags.SEQUENTIAL_DOWNLOAD).non_zero(),
            uploaded = s.allTimeUpload(),
            downloaded = s.allTimeDownload(),
            hasMetadata = s.hasMetadata(),
        )
    }

    private suspend fun saveAllResume(onlyIfNeeded: Boolean) = lock.withLock {
        val sm = session ?: return@withLock
        handles(sm).forEach { h ->
            runCatching {
                if (!onlyIfNeeded || h.needSaveResumeData()) h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
            }
        }
    }

    private fun restore(sm: SessionManager) {
        val sh = SessionHandle(sm.swig())
        resumeDir.listFiles { f -> f.name.endsWith(".resume") }?.forEach { f ->
            runCatching {
                val ec = error_code()
                val p = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
                if (ec.value() != 0) error(ec.message())
                sh.addTorrent(AddTorrentParams(p), ErrorCode(ec))
            }.onFailure { Log.w(TAG, "restore ${f.name} failed", it) }
        }
        restoreLegacy(sm)
    }

    /** Version 1 kept a simple JSON list; bring those torrents over once. */
    private fun restoreLegacy(sm: SessionManager) {
        val file = legacyStateFile
        if (!file.exists()) return
        val arr = runCatching { JSONArray(file.readText()) }.getOrNull()
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            runCatching {
                val hash = o.getString("hash")
                if (findHandle(sm, hash) != null) return@runCatching
                val dir = File(o.getString("savePath")).apply { mkdirs() }
                val flags = if (o.optBoolean("paused")) TorrentFlags.PAUSED else torrent_flags_t()
                val meta = File(legacyMetaDir, "$hash.torrent")
                if (meta.exists()) sm.download(TorrentInfo(meta), dir, null, null, null, flags)
                else sm.download(o.getString("magnet"), dir, flags)
            }.onFailure { Log.w(TAG, "legacy restore failed", it) }
        }
        file.delete()
        legacyMetaDir.deleteRecursively()
        handles(sm).forEach { runCatching { it.saveResumeData(TorrentHandle.SAVE_INFO_DICT) } }
    }

    private fun fail(msg: String, t: Throwable) {
        Log.w(TAG, msg, t)
        _messages.value = "$msg: ${t.message ?: t.javaClass.simpleName}"
    }
}
