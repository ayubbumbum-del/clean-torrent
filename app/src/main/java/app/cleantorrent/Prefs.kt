package app.cleantorrent

import android.content.Context
import android.content.SharedPreferences

/** All user settings in one place. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** KB/s, 0 = no limit */
    var downLimitKb: Int
        get() = sp.getInt("down_limit", 0)
        set(v) = sp.edit().putInt("down_limit", v.coerceAtLeast(0)).apply()

    /** KB/s, 0 = no limit */
    var upLimitKb: Int
        get() = sp.getInt("up_limit", 0)
        set(v) = sp.edit().putInt("up_limit", v.coerceAtLeast(0)).apply()

    var maxActive: Int
        get() = sp.getInt("max_active", 4)
        set(v) = sp.edit().putInt("max_active", v.coerceIn(1, 20)).apply()

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", false)
        set(v) = sp.edit().putBoolean("wifi_only", v).apply()

    var stopWhenDone: Boolean
        get() = sp.getBoolean("stop_when_done", false)
        set(v) = sp.edit().putBoolean("stop_when_done", v).apply()

    var notifyDone: Boolean
        get() = sp.getBoolean("notify_done", true)
        set(v) = sp.edit().putBoolean("notify_done", v).apply()

    var extraTrackers: Boolean
        get() = sp.getBoolean("extra_trackers", true)
        set(v) = sp.edit().putBoolean("extra_trackers", v).apply()

    var batteryBannerDismissed: Boolean
        get() = sp.getBoolean("battery_banner_dismissed", false)
        set(v) = sp.edit().putBoolean("battery_banner_dismissed", v).apply()

    var sort: String
        get() = sp.getString("sort", "newest") ?: "newest"
        set(v) = sp.edit().putString("sort", v).apply()

    var saveDir: String?
        get() = sp.getString("save_dir", null)
        set(v) = sp.edit().putString("save_dir", v).apply()
}
