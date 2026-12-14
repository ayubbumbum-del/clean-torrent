package app.cleantorrent

import java.util.Locale

object Format {
    fun size(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, units[i])
    }

    fun speed(bytesPerSec: Long): String = size(bytesPerSec) + "/s"

    fun eta(remaining: Long, rate: Int): String {
        if (rate <= 0 || remaining <= 0) return ""
        val s = remaining / rate
        return when {
            s < 60 -> "${s}s left"
            s < 3600 -> "${s / 60}m left"
            s < 86400 -> "${s / 3600}h ${(s % 3600) / 60}m left"
            else -> "${s / 86400}d left"
        }
    }
}
