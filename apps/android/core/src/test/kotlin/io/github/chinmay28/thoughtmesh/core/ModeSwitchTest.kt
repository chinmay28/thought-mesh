package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ModeSwitchTest {
    private val withServer = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.of("pi.local"))
    private val noServer = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.of(""))

    @Test
    fun onPhoneNeedsAServerInTheBuild() {
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.ON_PHONE, noServer, canRunHere = true))
        assertEquals(ModeChange.Unavailable, ModeSwitch.check(AppMode.ON_PHONE, noServer, canRunHere = false))
    }

    @Test
    fun remoteWithAKnownAddressApplies() {
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, withServer.copy(mode = AppMode.ON_PHONE), canRunHere = true))
        // Whether the phone could run a server has no bearing on leaving it.
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, withServer, canRunHere = false))
    }

    @Test
    fun remoteWithoutAnAddressAsksForOne() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, noServer, canRunHere = true))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, noServer.copy(servers = ServerList.of("   ")), canRunHere = true))
    }

    @Test
    fun anUpgradedSingleAddressIsTheRememberedList() {
        // The first launch after the update: the one saved address becomes
        // the list's only entry, and the switch treats it exactly as before.
        val upgraded = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.load(json = null, legacyAddress = "http://pi.local:8881"))
        assertEquals(listOf("http://pi.local:8881"), upgraded.servers.entries.map { it.address })
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, upgraded, canRunHere = false))
        assertEquals("http://pi.local:8881", upgraded.copy(mode = AppMode.REMOTE).origin().getOrThrow().toString())
        // Nothing saved before the update: still nothing, still asked for.
        val fresh = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.load(json = null, legacyAddress = ""))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, fresh, canRunHere = true))
    }

    @Test
    fun remoteOpensTheServerInUseNotTheFirst() {
        val two = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.of("pi.local", "nas.local").use(1))
        assertEquals(ModeChange.Apply, ModeSwitch.check(AppMode.REMOTE, two, canRunHere = true))
        assertEquals("http://nas.local:8881", two.copy(mode = AppMode.REMOTE).origin().getOrThrow().toString())
    }
}
