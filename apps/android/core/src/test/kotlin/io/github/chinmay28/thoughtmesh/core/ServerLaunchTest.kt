package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ServerLaunchTest {
    private val files = "/data/user/0/io.github.chinmay28.thoughtmesh/files/thoughtmesh"
    private val launch = ServerLaunch(
        binary = File("/data/app/lib/arm64/libthoughtmesh.so"),
        dataDir = File(files),
        cacheDir = File("/data/user/0/io.github.chinmay28.thoughtmesh/cache/thoughtmesh"),
        port = 8881,
        shareOnNetwork = false,
        machineName = "Pixel 9",
        dnsFile = File("/data/user/0/io.github.chinmay28.thoughtmesh/files/dns.conf"),
        timeZone = "Europe/Berlin",
    )

    @Test
    fun loopbackByDefaultWithNoDiscovery() {
        assertEquals(
            listOf(
                "/data/app/lib/arm64/libthoughtmesh.so",
                "serve",
                "--port", "8881",
                "--host", "127.0.0.1",
                "--vault", "$files/vault",
                "--cloud-settings", "$files/thoughtmesh-cloud.json",
                "--discovery-port", "0",
                "--name", "Pixel 9",
            ),
            launch.command(),
        )
    }

    @Test
    fun sharingBindsEveryInterfaceAndAnswersDiscovery() {
        val cmd = launch.copy(shareOnNetwork = true, port = 9000).command()
        assertEquals("0.0.0.0", cmd[cmd.indexOf("--host") + 1])
        assertEquals("8882", cmd[cmd.indexOf("--discovery-port") + 1])
        assertEquals("9000", cmd[cmd.indexOf("--port") + 1])
    }

    /** The server's own rule: nothing but notes in the vault, settings beside it. */
    @Test
    fun cloudSettingsLiveOutsideTheVault() {
        val vault = launch.vault.absolutePath + "/"
        assertFalse(launch.cloudSettings.absolutePath.startsWith(vault))
        assertEquals(launch.vault.parentFile, launch.cloudSettings.parentFile)
    }

    @Test
    fun environmentPointsTheServerAtTheAppsOwnDirectoriesDnsAndZone() {
        val env = launch.environment()
        assertEquals(files, env["HOME"])
        assertEquals("/data/user/0/io.github.chinmay28.thoughtmesh/cache/thoughtmesh", env["TMPDIR"])
        assertEquals("/data/user/0/io.github.chinmay28.thoughtmesh/files/dns.conf", env["THOUGHTMESH_DNS_FILE"])
        assertEquals("1.1.1.1,8.8.8.8", env["THOUGHTMESH_DNS"])
        assertEquals("Europe/Berlin", env["THOUGHTMESH_TZ"])
    }

    @Test
    fun blankNameAndZoneAreLeftOut() {
        val l = launch.copy(machineName = " ", timeZone = "")
        assertFalse(l.command().contains("--name"))
        assertFalse(l.environment().containsKey("THOUGHTMESH_TZ"))
    }

    /** Every flag and variable passed is one the server declares. */
    @Test
    fun theFlagsAreTheServers() {
        // Tests run in apps/android/core.
        val main = File("../../../server/cmd/thoughtmesh/main.go")
        if (!main.isFile) return // :core built outside the repository
        val src = main.readText()
        val flags = launch.copy(shareOnNetwork = true).command().filter { it.startsWith("--") }
        for (flag in flags) {
            assertTrue("$flag is not a thoughtmesh flag", src.contains("\"${flag.removePrefix("--")}\""))
        }
        assertTrue("serve is not a thoughtmesh command", src.contains("\"serve\""))
        val hostenv = File("../../../server/internal/hostenv/hostenv.go").readText()
        for (env in listOf("THOUGHTMESH_DNS_FILE", "THOUGHTMESH_DNS", "THOUGHTMESH_TZ")) {
            assertTrue("$env is not read by hostenv", hostenv.contains("\"$env\""))
        }
    }

    @Test
    fun dnsListIsOneAddressPerLine() {
        val text = DnsList.render(listOf("/192.168.1.1", "fe80::1%wlan0", "192.168.1.1", " "))
        assertEquals(listOf("192.168.1.1", "fe80::1"), text.lines().filter { it.isNotBlank() && !it.startsWith("#") })
    }

    @Test
    fun machineNames() {
        assertEquals("Chinmay's phone", MachineName.of("Chinmay's phone", "Google", "Pixel 9"))
        assertEquals("Google Pixel 9", MachineName.of(null, "Google", "Pixel 9"))
        assertEquals("Samsung SM-S921B", MachineName.of("", "Samsung", "SM-S921B"))
        assertEquals("Google Pixel", MachineName.of(null, "Google", "Google Pixel"))
        assertEquals("phone", MachineName.of(null, null, null))
        assertEquals("a b", MachineName.of("a\n  b\u0007", null, null))
        assertEquals(48, MachineName.of("x".repeat(100), null, null).length)
    }
}
