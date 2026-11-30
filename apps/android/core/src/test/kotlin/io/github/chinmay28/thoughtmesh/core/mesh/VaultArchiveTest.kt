package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Export and import in server/internal/vault's archive layout (archive_test.go's guarantees). */
class VaultArchiveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, body) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(body.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun roundTripsEveryNonHiddenFileAtItsPath() {
        val a = FileVault(File(tmp.newFolder("a"), "vault"))
        a.write("Idea.md", "one")
        a.write("journal/2026-11-30.md", "two")
        a.writeFile("pics/cat.png", byteArrayOf(1, 2, 3))
        File(a.root, ".obsidian").mkdirs()
        File(a.root, ".obsidian/app.json").writeText("{}")
        val out = ByteArrayOutputStream()
        VaultArchive.write(a, out)

        val names = ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertEquals(listOf("Idea.md", "journal/2026-11-30.md", "pics/cat.png"), names)

        val b = FileVault(File(tmp.newFolder("b"), "vault"))
        b.write("Old.md", "replaced")
        File(b.root, ".keep").writeText("hidden stays")
        assertEquals(3, VaultArchive.restore(b, ByteArrayInputStream(out.toByteArray())))
        assertEquals(listOf("Idea.md", "journal/2026-11-30.md", "pics/cat.png"), b.files().map { it.path })
        assertTrue(File(b.root, ".keep").exists())
    }

    @Test
    fun aHostileArchiveLeavesTheVaultUntouched() {
        for (bad in listOf("../escape.md", "/abs.md", ".git/config", "a/.hidden", "back\\slash.md")) {
            val v = FileVault(File(tmp.newFolder(), "vault"))
            v.write("Keep.md", "mine")
            try {
                VaultArchive.restore(v, ByteArrayInputStream(zip("ok.md" to "x", bad to "evil")))
                fail("$bad should be refused")
            } catch (_: ValidationException) {
            }
            assertEquals(listOf("Keep.md"), v.list().map { it.path })
        }
    }

    @Test
    fun notAZipIsRefused() {
        val v = FileVault(File(tmp.newFolder(), "vault"))
        v.write("Keep.md", "mine")
        try {
            VaultArchive.restore(v, ByteArrayInputStream("not a zip".toByteArray()))
            fail("garbage should be refused")
        } catch (_: ValidationException) {
        }
        assertEquals("mine", v.read("Keep.md").first)
    }
}
