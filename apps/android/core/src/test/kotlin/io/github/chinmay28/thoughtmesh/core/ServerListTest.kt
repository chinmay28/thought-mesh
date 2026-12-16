package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerListTest {
    private fun addresses(l: ServerList) = l.entries.map { it.address }

    @Test
    fun addressesAreStoredAsOriginsAreRead() {
        val l = ServerList.EMPTY.add("pi.local", "  Pi  ").getOrThrow()
        assertEquals(listOf(ServerEntry("http://pi.local:8881", "Pi")), l.entries)
        assertEquals(0, l.active)
        assertEquals("http://pi.local:8881", l.activeOrigin().getOrThrow().toString())
    }

    @Test
    fun addingKeepsTheServerInUse() {
        val l = ServerList.of("pi.local").add("https://notes.example.com").getOrThrow()
        assertEquals(listOf("http://pi.local:8881", "https://notes.example.com"), addresses(l))
        assertEquals(0, l.active)
    }

    @Test
    fun duplicatesAreRefusedByOriginNotBySpelling() {
        val l = ServerList.of("pi.local").edit(0, "pi.local", "Pi").getOrThrow()
        for (same in listOf("pi.local", "http://pi.local:8881", "HTTP://PI.LOCAL:8881/notes")) {
            val r = l.add(same)
            assertTrue(same, r.isFailure)
            assertEquals("That server is already in the list as “Pi”.", r.exceptionOrNull()!!.message)
        }
        // A different port or scheme is a different server.
        assertTrue(l.add("pi.local:9000").isSuccess)
        assertTrue(l.add("https://pi.local").isSuccess)
    }

    @Test
    fun notAnAddressIsRefusedWithOriginsOwnMessage() {
        assertEquals("Enter the server's address.", ServerList.EMPTY.add("  ").exceptionOrNull()!!.message)
        assertTrue(ServerList.EMPTY.add("ftp://x").isFailure)
        assertTrue(ServerList.EMPTY.add("http://user:pw@x").isFailure)
    }

    @Test
    fun editingCanRenameInPlaceButNotCollide() {
        val l = ServerList.of("a.local", "b.local")
        val renamed = l.edit(0, "a.local", "Attic").getOrThrow()
        assertEquals(ServerEntry("http://a.local:8881", "Attic"), renamed.entries[0])
        assertTrue(l.edit(0, "b.local", "").isFailure)
        assertTrue(l.edit(5, "c.local", "").isFailure)
        assertEquals(listOf("http://c.local:8881", "http://b.local:8881"), addresses(l.edit(0, "c.local", "").getOrThrow()))
    }

    @Test
    fun theLastServerStaysWhileOneIsNeeded() {
        val one = ServerList.of("a.local")
        assertTrue(one.remove(0, keepOne = true).exceptionOrNull() is ServerList.LastServer)
        // On the phone the list may empty: the switch asks for an address then.
        assertTrue(one.remove(0, keepOne = false).getOrThrow().isEmpty())
    }

    @Test
    fun removingFollowsTheServerInUse() {
        val l = ServerList.of("a.local", "b.local", "c.local").use(1)
        // Before it: same server, one place up.
        assertEquals(0, l.remove(0, keepOne = true).getOrThrow().active)
        assertEquals("http://b.local:8881", l.remove(0, keepOne = true).getOrThrow().current!!.address)
        // After it: unchanged.
        assertEquals(1, l.remove(2, keepOne = true).getOrThrow().active)
        // It: the next one takes its place, or the one before at the end.
        assertEquals("http://c.local:8881", l.remove(1, keepOne = true).getOrThrow().current!!.address)
        assertEquals("http://b.local:8881", l.use(2).remove(2, keepOne = true).getOrThrow().current!!.address)
    }

    @Test
    fun movingReordersAndKeepsTheServerInUse() {
        val l = ServerList.of("a.local", "b.local", "c.local").use(2)
        val up = l.moveUp(2)
        assertEquals(listOf("http://a.local:8881", "http://c.local:8881", "http://b.local:8881"), addresses(up))
        assertEquals("http://c.local:8881", up.current!!.address)
        assertEquals(l, l.moveUp(0))
        assertEquals(l, l.moveDown(2))
        assertEquals(listOf("http://b.local:8881", "http://a.local:8881", "http://c.local:8881"), addresses(l.moveDown(0)))
        assertEquals(2, l.moveDown(0).active)
    }

    @Test
    fun usingPicksWithoutReordering() {
        val l = ServerList.of("a.local", "b.local")
        assertEquals(1, l.use(1).active)
        assertEquals(addresses(l), addresses(l.use(1)))
        assertEquals(l, l.use(7))
    }

    @Test
    fun useOrAddFindsTheListedOneOrAppendsIt() {
        val l = ServerList.of("a.local", "b.local")
        assertEquals(l.use(1), l.useOrAdd("http://b.local:8881").getOrThrow())
        val added = l.useOrAdd("c.local").getOrThrow()
        assertEquals(3, added.size)
        assertEquals(2, added.active)
        assertEquals(0, ServerList.EMPTY.useOrAdd("a.local").getOrThrow().active)
    }

    @Test
    fun roundTripsThroughJson() {
        val l = ServerList.of("a.local", "https://b.example.com").edit(1, "https://b.example.com", "Bee").getOrThrow().use(1)
        assertEquals(l, ServerList.load(l.toJson(), legacyAddress = "ignored.local"))
    }

    @Test
    fun upgradesTheSavedSingleAddress() {
        val l = ServerList.load(json = null, legacyAddress = "http://pi.local:8881")
        assertEquals(listOf(ServerEntry("http://pi.local:8881")), l.entries)
        assertEquals(0, l.active)
        assertTrue(ServerList.load(json = "", legacyAddress = "").isEmpty())
        // Once a list is stored, the old key no longer counts.
        assertEquals(listOf("http://a.local:8881"), addresses(ServerList.load(ServerList.of("a.local").toJson(), "http://pi.local:8881")))
    }

    @Test
    fun garbageIsReadAsTheLegacyAddressNotThrown() {
        assertEquals(listOf("http://pi.local:8881"), addresses(ServerList.load("{not json", "pi.local")))
        assertEquals(listOf("http://pi.local:8881"), addresses(ServerList.load("[1,2]", "pi.local")))
        // Bad entries are skipped; an active index out of range is the first.
        val mixed = """{"active":9,"servers":[{"address":"ftp://x"},7,{"address":"a.local","name":"A"},{"address":"a.local"}]}"""
        val l = ServerList.load(mixed, "")
        assertEquals(listOf(ServerEntry("http://a.local:8881", "A")), l.entries)
        assertEquals(0, l.active)
    }

    @Test
    fun labels() {
        val e = ServerEntry("http://pi.local:8881")
        assertEquals("http://pi.local:8881", e.label)
        assertEquals("pi.local", e.shortLabel)
        assertEquals("Pi", e.copy(name = "Pi").label)
        assertEquals("Pi", e.copy(name = "Pi").shortLabel)
        assertNull(ServerList.EMPTY.current)
        assertTrue(ServerList.EMPTY.activeOrigin().isFailure)
    }
}
