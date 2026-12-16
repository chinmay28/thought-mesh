package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OneTapSwitchTest {
    private val phone = AppConfig(mode = AppMode.ON_PHONE, servers = ServerList.of("http://pi.local:8881"))
    private val phoneNoAddress = AppConfig(mode = AppMode.ON_PHONE)
    private val remote = AppConfig(mode = AppMode.REMOTE, servers = ServerList.of("https://notes.example.com"))

    @Test
    fun phoneToARememberedServerSwitches() {
        assertEquals(SwitchAction.Switch(AppMode.REMOTE), OneTapSwitch.toggle(phone, canRunHere = true))
        // Leaving the phone never depends on whether it could run the server.
        assertEquals(SwitchAction.Switch(AppMode.REMOTE), OneTapSwitch.toggle(phone, canRunHere = false))
    }

    @Test
    fun phoneWithNoAddressAsksForOneInsteadOfSaving() {
        assertEquals(SwitchAction.AskAddress, OneTapSwitch.toggle(phoneNoAddress, canRunHere = true))
        assertEquals(SwitchAction.AskAddress, OneTapSwitch.toggle(phoneNoAddress.copy(servers = ServerList.of("   ")), canRunHere = true))
    }

    @Test
    fun serverToPhoneNeedsAServerInTheBuild() {
        assertEquals(SwitchAction.Switch(AppMode.ON_PHONE), OneTapSwitch.toggle(remote, canRunHere = true))
        assertEquals(SwitchAction.Unavailable, OneTapSwitch.toggle(remote, canRunHere = false))
    }

    @Test
    fun aStaleShortcutForTheCurrentModeStays() {
        assertEquals(SwitchAction.Stay, OneTapSwitch.to(AppMode.ON_PHONE, phone, canRunHere = true))
        assertEquals(SwitchAction.Stay, OneTapSwitch.to(AppMode.REMOTE, remote, canRunHere = false))
        assertEquals(SwitchAction.Switch(AppMode.ON_PHONE), OneTapSwitch.to(AppMode.ON_PHONE, remote, canRunHere = true))
    }

    @Test
    fun notSetUpGoesToTheFirstScreen() {
        assertEquals(SwitchAction.Setup, OneTapSwitch.toggle(AppConfig(), canRunHere = true))
        assertEquals(SwitchAction.Setup, OneTapSwitch.to(AppMode.REMOTE, AppConfig(servers = ServerList.of("pi.local")), canRunHere = true))
        assertNull(OneTapSwitch.current(AppConfig()))
        assertNull(OneTapSwitch.target(AppConfig(), canRunHere = true))
    }

    @Test
    fun theStripNamesWhereItIsAndWhereItGoes() {
        assertEquals(Place.Phone, OneTapSwitch.current(phone))
        assertEquals(Place.Server("pi.local"), OneTapSwitch.target(phone, canRunHere = true))
        assertEquals(Place.Server("notes.example.com"), OneTapSwitch.current(remote))
        assertEquals(Place.Phone, OneTapSwitch.target(remote, canRunHere = true))
    }

    @Test
    fun noAddressIsAServerWithNoName() {
        assertEquals(Place.Server(null), OneTapSwitch.target(phoneNoAddress, canRunHere = true))
    }

    @Test
    fun nothingToOfferOnAThinClientThatCannotRunTheServer() {
        assertNull(OneTapSwitch.target(remote, canRunHere = false))
    }

    @Test
    fun switchingKeepsTheOtherModesSettings() {
        // The switch changes only the mode: the address, port and phone options ride along.
        val full = phone.copy(localPort = 9000, shareOnNetwork = true, keepRunning = true, deviceName = "pixel")
        val action = OneTapSwitch.toggle(full, canRunHere = true) as SwitchAction.Switch
        val after = full.copy(mode = action.to)
        assertEquals(full.copy(mode = AppMode.REMOTE), after)
        val back = OneTapSwitch.toggle(after, canRunHere = true) as SwitchAction.Switch
        assertEquals(full, after.copy(mode = back.to))
    }

    @Test
    fun switchingKeepsTheWholeRememberedList() {
        // Leaving for the phone and coming back: every server, their order,
        // their names and the one in use are exactly as they were.
        val list = ServerList.of("pi.local", "nas.local").edit(1, "nas.local", "NAS").getOrThrow().use(1)
        val r = AppConfig(mode = AppMode.REMOTE, servers = list)
        val toPhone = OneTapSwitch.toggle(r, canRunHere = true) as SwitchAction.Switch
        val onPhone = r.copy(mode = toPhone.to)
        assertEquals(list, onPhone.servers)
        val back = OneTapSwitch.toggle(onPhone, canRunHere = true) as SwitchAction.Switch
        assertEquals(r, onPhone.copy(mode = back.to))
    }

    @Test
    fun theStripNamesTheServerInUseByItsName() {
        val list = ServerList.of("pi.local", "nas.local").edit(1, "nas.local", "NAS").getOrThrow()
        assertEquals(Place.Server("pi.local"), OneTapSwitch.current(AppConfig(mode = AppMode.REMOTE, servers = list)))
        assertEquals(Place.Server("NAS"), OneTapSwitch.current(AppConfig(mode = AppMode.REMOTE, servers = list.use(1))))
        assertEquals(Place.Server("NAS"), OneTapSwitch.target(AppConfig(mode = AppMode.ON_PHONE, servers = list.use(1)), canRunHere = true))
    }
}
