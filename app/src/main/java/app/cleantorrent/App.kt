package app.cleantorrent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                TorrentService.CHANNEL_ID,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Shows download progress" }
            val done = NotificationChannel(
                TorrentService.DONE_CHANNEL_ID,
                "Finished downloads",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Tells you when a download is complete" }
            getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(channel, done))
        }
        TorrentEngine.start(this)
        NetworkWatcher.start(this)
    }
}
