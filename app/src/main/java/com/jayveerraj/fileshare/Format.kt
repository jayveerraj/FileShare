package com.jayveerraj.fileshare

import java.util.Locale

object Format {
    /** 1536 -> "1.5 KB", 5_368_709_120 -> "5.0 GB". */
    fun size(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes / 1024.0
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        return String.format(Locale.US, if (value < 10) "%.1f %s" else "%.0f %s", value, units[unit])
    }

    fun speed(bytesPerSecond: Long) = "${size(bytesPerSecond)}/s"

    /** 75 -> "1 min 15 s", 3700 -> "1 h 2 min". */
    fun duration(seconds: Long): String = when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> if (seconds % 60 == 0L) "${seconds / 60} min" else "${seconds / 60} min ${seconds % 60} s"
        else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
    }
}
