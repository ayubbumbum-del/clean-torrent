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
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        TorrentEngine.start(this)
    }
}
