package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeSwitchTest {
    private val phoneWithServer = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "http://pi.local:8881")
    private val phoneNoServer = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "")

    @Test
    fun theOneTapSwitchGoesToTheOtherMode() {
        assertEquals(AppMode.REMOTE, ModeSwitch.other(AppMode.ON_PHONE))
        assertEquals(AppMode.ON_PHONE, ModeSwitch.other(AppMode.REMOTE))
        assertEquals(AppMode.REMOTE, ModeSwitch.other(null))
    }

    @Test
    fun toThePhoneAlwaysApplies_andKeepsTheServerAddress() {
        val remote = AppConfig(mode = AppMode.REMOTE, serverAddress = "http://pi.local:8881")
        assertEquals(ModeChange.Apply(remote.copy(mode = AppMode.ON_PHONE)), ModeSwitch.check(AppMode.ON_PHONE, remote))
    }

    @Test
    fun toAServerWithAKnownAddressApplies() {
        assertEquals(ModeChange.Apply(phoneWithServer.copy(mode = AppMode.REMOTE)), ModeSwitch.check(AppMode.REMOTE, phoneWithServer))
    }

    @Test
    fun toAServerWithoutAnAddressAsksForOne_withoutSwitching() {
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, phoneNoServer))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, phoneNoServer.copy(serverAddress = "   ")))
        assertEquals(ModeChange.NeedsAddress, ModeSwitch.check(AppMode.REMOTE, phoneNoServer.copy(serverAddress = "ftp://x")))
    }

    @Test
    fun anAddressThatParsesSwitchesAndIsStoredSpelledOut() {
        val next = ModeSwitch.withAddress(phoneNoServer, "pi.local").getOrThrow()
        assertEquals(AppConfig(mode = AppMode.REMOTE, serverAddress = "http://pi.local:8881"), next)
        assertTrue(ModeSwitch.withAddress(phoneNoServer, "").isFailure)
    }

    @Test
    fun theCurrentModeAndTheSwitchSayWhereTheyAre() {
        assertEquals("On this phone", ModeSwitch.currentLabel(phoneWithServer))
        assertEquals("pi.local:8881", ModeSwitch.currentLabel(phoneWithServer.copy(mode = AppMode.REMOTE)))
        assertEquals("notes.example.com", ModeSwitch.currentLabel(AppConfig(AppMode.REMOTE, "https://notes.example.com")))
        assertEquals("Use the server · pi.local:8881", ModeSwitch.switchLabel(phoneWithServer))
        assertEquals("Use a server…", ModeSwitch.switchLabel(phoneNoServer))
        assertEquals("Use this phone", ModeSwitch.switchLabel(phoneWithServer.copy(mode = AppMode.REMOTE)))
        assertEquals("Switch to server", ModeSwitch.shortcutLabel(phoneNoServer))
        assertEquals("Switch to phone", ModeSwitch.shortcutLabel(phoneWithServer.copy(mode = AppMode.REMOTE)))
    }
}
