package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppConfigTest {
    @Test
    fun unconfiguredHasNoOrigin() {
        assertFalse(AppConfig().configured)
        assertTrue(AppConfig().origin().isFailure)
    }

    @Test
    fun remoteOpensTheTypedServer() {
        val c = AppConfig(mode = AppMode.REMOTE, serverAddress = "pi.local")
        assertEquals("http://pi.local:8881", c.origin().getOrThrow().toString())
        assertTrue(AppConfig(mode = AppMode.REMOTE, serverAddress = "").origin().isFailure)
    }

    @Test
    fun onThePhoneThereIsNoServerToOpenButTheAddressIsRemembered() {
        val c = AppConfig(mode = AppMode.ON_PHONE, serverAddress = "pi.local")
        assertTrue(c.origin().isFailure)
        assertEquals("http://pi.local:8881", c.rememberedServer().toString())
        assertNull(AppConfig(mode = AppMode.ON_PHONE).rememberedServer())
    }

    // The settings and tokens live beside the vault, never in it — the
    // server's rule, and the same paths the full-stack server used.
    @Test
    fun phoneDataKeepsTheCloudSettingsOutsideTheVault() {
        val d = PhoneData(File("/data/files/thoughtmesh"))
        assertEquals("/data/files/thoughtmesh/vault", d.vault.path)
        assertEquals("/data/files/thoughtmesh/thoughtmesh-cloud.json", d.cloudSettings.path)
        assertFalse(d.cloudSettings.path.startsWith(d.vault.path + "/"))
    }
}
