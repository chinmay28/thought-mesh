package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale

/** apps/web/src/lib/time.test.ts. */
class RelativeTimeTest {
    private val now = java.time.LocalDateTime.of(2026, 8, 23, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun rel(agoMs: Long) = RelativeTime.of(now - agoMs, now, ZoneOffset.UTC, Locale.US)

    @Test
    fun bucketsRecentTimes() {
        assertEquals("just now", rel(10_000))
        assertEquals("5m ago", rel(5 * 60_000))
        assertEquals("3h ago", rel(3 * 3_600_000))
        assertEquals("2d ago", rel(2 * 86_400_000))
    }

    @Test
    fun fallsBackToADateForOlderTimes() {
        assertFalse(rel(30L * 86_400_000).contains("ago"))
        assertEquals("Jul 24", rel(30L * 86_400_000))
        assertEquals("Aug 23, 2025", rel(365L * 86_400_000))
    }
}
