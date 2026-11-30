package io.github.chinmay28.thoughtmesh.core.mesh

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** "how long ago", as the web's lib/time.ts says it under a note's name. */
object RelativeTime {
    fun of(mtimeMs: Long, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val s = maxOf(0L, (nowMs - mtimeMs) / 1000)
        if (s < 45) return "just now"
        val m = s / 60
        if (m < 60) return "${m}m ago"
        val h = m / 60
        if (h < 24) return "${h}h ago"
        val d = h / 24
        if (d < 7) return "${d}d ago"
        val date = Instant.ofEpochMilli(mtimeMs).atZone(zone)
        val sameYear = date.year == Instant.ofEpochMilli(nowMs).atZone(zone).year
        return date.format(DateTimeFormatter.ofPattern(if (sameYear) "MMM d" else "MMM d, yyyy", locale))
    }
}
