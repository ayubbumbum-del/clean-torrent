package app.cleantorrent

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.net.wifi.WifiManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Keeps downloads going when the app is in the background, with a quiet progress notification. */
class TorrentService : Service() {
    companion object {
        const val CHANNEL_ID = "downloads"
        const val DONE_CHANNEL_ID = "finished"
        private const val NOTIF_ID = 1
        const val ACTION_QUIT = "app.cleantorrent.QUIT"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TorrentService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_QUIT) {
            quitApp(this)
            return START_NOT_STICKY
        }
        val n = build("Ready", "No active downloads")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CleanTorrent:downloads")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLock == null) {
            // Stops Wi-Fi from slowing down / sleeping while the screen is off.
            @Suppress("DEPRECATION")
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CleanTorrent:wifi")
                .apply { setReferenceCounted(false); runCatching { acquire() } }
        }
        if (job == null) {
            scope.launch {
                TorrentEngine.finished.collect { name ->
                    if (Prefs(this@TorrentService).notifyDone) notifyFinished(name)
                }
            }
            job = scope.launch {
                TorrentEngine.torrents.collectLatest { list ->
                    val active = list.filter { !it.paused && !it.finished }
                    val waiting = TorrentEngine.waitingForWifi.value
                    val down = list.sumOf { it.downRate.toLong() }
                    val title = if (waiting && active.isNotEmpty()) "Waiting for Wi-Fi"
                    else if (active.isEmpty()) "No active downloads"
                    else "Downloading ${active.size} • ${Format.speed(down)}"
                    val text = active.firstOrNull()?.let {
                        "${it.name} — ${(it.progress * 100).toInt()}%"
                    } ?: "${list.size} torrent(s)"
                    runCatching {
                        NotificationManagerCompat.from(this@TorrentService)
                            .notify(NOTIF_ID, build(title, text))
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun build(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val quit = PendingIntent.getService(
            this, 1, Intent(this, TorrentService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, "Quit", quit)
            .build()
    }

    private var doneId = 100

    private fun notifyFinished(name: String) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, DONE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Download finished")
            .setContentText(name)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(doneId++, n) }
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.release()
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }
}

/** Stops everything and closes the app completely. */
fun quitApp(context: Context) {
    TorrentEngine.stop()
    context.stopService(Intent(context, TorrentService::class.java))
    android.os.Process.killProcess(android.os.Process.myPid())
}
