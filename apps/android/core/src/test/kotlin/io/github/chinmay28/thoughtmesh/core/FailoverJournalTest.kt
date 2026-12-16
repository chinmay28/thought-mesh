package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverJournalTest {
    private val a = ServerRef("Attic", "http://a.local:8881")
    private val b = ServerRef("", "https://b.example.com")

    private fun failover(at: Long) = FailoverEvent(at, FailoverEvent.Kind.FAILOVER, a, b, Reasons.TIMED_OUT)
    private fun none(at: Long) = FailoverEvent(at, FailoverEvent.Kind.NONE_REACHABLE, b, null, Reasons.http(503))

    @Test
    fun newestFirst() {
        val j = FailoverJournal.EMPTY.add(failover(1)).add(none(2))
        assertEquals(listOf(2L, 1L), j.events.map { it.atMs })
    }

    @Test
    fun keepsTheLastTwenty() {
        var j = FailoverJournal.EMPTY
        for (t in 1L..20L) j = j.add(failover(t))
        assertEquals(20, j.events.size)
        j = j.add(failover(21))
        assertEquals(20, j.events.size)
        assertEquals(21L, j.events.first().atMs)
        assertEquals(2L, j.events.last().atMs) // the oldest went
    }

    @Test
    fun roundTripsThroughJson() {
        val j = FailoverJournal.EMPTY.add(failover(1_700_000_000_000)).add(none(1_700_000_100_000))
        assertEquals(j, FailoverJournal.parse(j.toJson()))
        val wire = j.toJson()
        assertTrue(wire.contains("\"kind\":\"none-reachable\""))
        assertTrue(wire.contains("\"kind\":\"failover\""))
    }

    @Test
    fun corruptStoresAreDroppedNeverThrown() {
        for (bad in listOf(null, "", "   ", "{", "{}", "\"x\"", "42", "[1,\"x\",null]")) {
            assertEquals(bad.toString(), FailoverJournal.EMPTY, FailoverJournal.parse(bad))
        }
    }

    @Test
    fun badEntriesAreSkippedAndTheRestKept() {
        val good = FailoverJournal.EMPTY.add(failover(5)).toJson()
        val extras = listOf(
            "{\"kind\":\"failover\",\"at\":6,\"from\":{\"address\":\"x\"}}", // a failover with nowhere to
            "{\"kind\":\"teleport\",\"at\":7,\"from\":{\"address\":\"x\"}}", // a kind nobody wrote
            "{\"kind\":\"none-reachable\",\"at\":\"soon\",\"from\":{\"address\":\"x\"}}", // a time that is not one
            "{\"kind\":\"none-reachable\",\"at\":8,\"from\":{\"name\":\"n\",\"address\":\"x\"},\"to\":{\"address\":\"y\"},\"reason\":\"r\"}",
        )
        val mixed = good.dropLast(1) + "," + extras.joinToString(",") + "]"
        val j = FailoverJournal.parse(mixed)
        assertEquals(listOf(8L, 5L), j.events.map { it.atMs })
        assertNull(j.events.first().to) // none-reachable never has a destination
    }

    @Test
    fun aHandEditedOversizedJournalIsCappedNewestFirst() {
        var j = FailoverJournal.EMPTY
        for (t in 1L..20L) j = j.add(failover(t))
        val extra = j.toJson().dropLast(1) + "," + FailoverJournal.EMPTY.add(failover(100)).toJson().drop(1)
        val parsed = FailoverJournal.parse(extra)
        assertEquals(FailoverJournal.CAP, parsed.events.size)
        assertEquals(100L, parsed.events.first().atMs)
    }

    @Test
    fun labelsPreferTheName() {
        assertEquals("Attic", a.label)
        assertEquals("https://b.example.com", b.label)
        assertEquals(ServerRef("N", "http://n.local:8881"), ServerRef.of(ServerEntry("http://n.local:8881", "N")))
    }
}
