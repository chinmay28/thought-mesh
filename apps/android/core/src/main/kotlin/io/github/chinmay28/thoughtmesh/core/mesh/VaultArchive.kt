package io.github.chinmay28.thoughtmesh.core.mesh

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The vault as one zip, in server/internal/vault's layout (Zip / RestoreZip):
 * every non-hidden file at its vault-relative path, folders implied by the
 * files in them. So an export from the phone is a vault a server can be
 * started on (unzip it into `--vault`), and a server's pre-sync backup — or a
 * zip of any Obsidian vault — imports here.
 *
 * Import is a true restore, as on the server: afterwards the vault's
 * non-hidden contents are exactly the archive's. The archive is validated and
 * unpacked to a staging folder beside the vault before anything is removed,
 * so a corrupt or hostile one (traversal, absolute or hidden paths, a zip
 * bomb) leaves the vault untouched.
 */
object VaultArchive {
    const val MAX_ENTRIES = 100_000
    const val MAX_BYTES = 2L shl 30

    fun write(vault: FileVault, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for (f in vault.files()) {
                val e = ZipEntry(f.path)
                e.time = f.mtimeMs
                zip.putNextEntry(e)
                File(vault.root, f.path).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** Replaces the vault with the archive; returns how many files it now holds. */
    fun restore(vault: FileVault, input: InputStream): Int {
        val parent = vault.root.parentFile ?: throw ValidationException("the vault has no parent folder to stage in")
        val tmp = Files.createTempDirectory(parent.toPath(), ".thoughtmesh-restore-").toFile()
        try {
            var count = 0
            var total = 0L
            var entries = 0
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw ValidationException("archive has more than $MAX_ENTRIES entries")
                    val name = e.name
                    if (e.isDirectory || name.endsWith("/")) continue
                    validate(name)
                    val dst = File(tmp, name)
                    dst.parentFile?.mkdirs()
                    dst.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw ValidationException("archive decompresses past the restore size limit")
                            out.write(buf, 0, n)
                        }
                    }
                    count++
                }
            }
            if (entries == 0) throw ValidationException("not a readable zip archive (or an empty one)")
            for (e in vault.root.listFiles().orEmpty()) {
                if (!e.name.startsWith(".")) e.deleteRecursively()
            }
            for (e in tmp.listFiles().orEmpty()) {
                Files.move(e.toPath(), File(vault.root, e.name).toPath())
            }
            return count
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** As the server's validateArchivePath: no absolute, traversing, hidden or control-character paths. */
    fun validate(name: String) {
        if (name.isEmpty() || name.startsWith("/") || name.contains('\\')) throw bad(name)
        for (seg in name.split('/')) {
            if (seg.isEmpty() || seg == "." || seg == ".." || seg.startsWith(".")) throw bad(name)
            if (seg.any { it < ' ' || it == '\u007f' }) throw bad(name)
        }
    }

    private fun bad(name: String) = ValidationException("archive entry has an unusable path: \"$name\"")
}
