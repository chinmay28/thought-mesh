package io.github.chinmay28.thoughtmesh.core.mesh

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A note without its content. */
data class NoteInfo(
    /** Vault-relative, "/" separated, ends ".md". */
    val path: String,
    /** The file name without ".md". */
    val name: String,
    /** The folder it is in — its category; "" at the vault root. */
    val dir: String,
    val size: Long,
    /** Modification time, unix milliseconds. */
    val mtimeMs: Long,
)

/** Any file in the vault, note or not. */
data class VaultFile(val path: String, val size: Long, val mtimeMs: Long)

/**
 * The note store: a folder of plain markdown files, nothing else — the phone
 * port of server/internal/vault. The files ARE the data: no database, no index
 * on disk, no sidecar metadata, so the folder can be zipped, synced, copied to
 * a server's `--vault` directory or opened in Obsidian as it stands.
 *
 * [VaultStore] is what the mesh and sync need; [FileVault] is the one
 * implementation, over java.io (plain JVM, so the server's tests run against
 * it on any machine).
 */
interface VaultStore {
    fun list(): List<NoteInfo>
    fun stat(path: String): NoteInfo
    fun read(path: String): Pair<String, NoteInfo>
    fun write(path: String, content: String): NoteInfo
    fun create(path: String, content: String): NoteInfo
    fun delete(path: String)
    fun rename(oldPath: String, newPath: String): NoteInfo

    /** Every non-hidden file, notes and attachments — what sync and the archive carry. */
    fun files(): List<VaultFile>
    fun readFile(path: String): ByteArray
    fun writeFile(path: String, data: ByteArray): VaultFile
    fun removeFile(path: String)
}

class FileVault(root: File) : VaultStore {
    val root: File = root.absoluteFile.also { it.mkdirs() }

    private fun abs(rel: String) = File(root, rel)

    private fun info(rel: String, f: File) = NoteInfo(
        path = rel,
        name = VaultPaths.nameOf(rel),
        dir = VaultPaths.dirOf(rel),
        size = f.length(),
        mtimeMs = f.lastModified(),
    )

    /**
     * Hidden entries (.git, .obsidian, .trash) are skipped, so a vault that
     * another tool also manages lists cleanly. Sorted by path, as the server
     * sorts (byte order, which is code-point order).
     */
    override fun list(): List<NoteInfo> = walk { rel, f ->
        if (rel.endsWith(".md", ignoreCase = true)) info(rel, f) else null
    }.sortedWith(compareBy(Utf8Order) { it.path })

    override fun files(): List<VaultFile> = walk { rel, f ->
        if (f.name.endsWith(".tmp~")) null else VaultFile(rel, f.length(), f.lastModified())
    }.sortedWith(compareBy(Utf8Order) { it.path })

    private fun <T> walk(take: (String, File) -> T?): List<T> {
        val out = ArrayList<T>()
        fun visit(dir: File, prefix: String) {
            val entries = dir.listFiles() ?: return
            for (e in entries) {
                if (e.name.startsWith(".")) continue
                val rel = if (prefix.isEmpty()) e.name else "$prefix/${e.name}"
                if (e.isDirectory) visit(e, rel) else take(rel, e)?.let(out::add)
            }
        }
        visit(root, "")
        return out
    }

    override fun stat(path: String): NoteInfo {
        val rel = VaultPaths.cleanPath(path)
        val f = abs(rel)
        if (!f.isFile) throw NotFoundException(rel)
        return info(rel, f)
    }

    override fun read(path: String): Pair<String, NoteInfo> {
        val i = stat(path)
        val text = try {
            abs(i.path).readText(Charsets.UTF_8)
        } catch (_: IOException) {
            throw NotFoundException(i.path)
        }
        return text to i
    }

    override fun write(path: String, content: String): NoteInfo {
        val rel = VaultPaths.cleanPath(path)
        replace(abs(rel), content.toByteArray(Charsets.UTF_8))
        return stat(rel)
    }

    override fun create(path: String, content: String): NoteInfo {
        val rel = VaultPaths.cleanPath(path)
        if (abs(rel).exists()) throw ExistsException(rel)
        return write(rel, content)
    }

    override fun delete(path: String) {
        val i = stat(path)
        if (!abs(i.path).delete()) throw IOException("could not delete ${i.path}")
        pruneEmptyDirs(i.dir)
    }

    override fun rename(oldPath: String, newPath: String): NoteInfo {
        val old = stat(oldPath)
        val newRel = VaultPaths.cleanPath(newPath)
        if (newRel == old.path) return old
        // Same path in another case is a rename too, not a clash with itself.
        if (!newRel.equals(old.path, ignoreCase = true) && abs(newRel).exists()) throw ExistsException(newRel)
        val target = abs(newRel)
        target.parentFile?.mkdirs()
        Files.move(abs(old.path).toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        pruneEmptyDirs(old.dir)
        return stat(newRel)
    }

    override fun readFile(path: String): ByteArray {
        val rel = VaultPaths.cleanFilePath(path)
        val f = abs(rel)
        if (!f.isFile) throw NotFoundException(rel)
        return f.readBytes()
    }

    override fun writeFile(path: String, data: ByteArray): VaultFile {
        val rel = VaultPaths.cleanFilePath(path)
        val f = abs(rel)
        replace(f, data)
        return VaultFile(rel, f.length(), f.lastModified())
    }

    override fun removeFile(path: String) {
        val rel = VaultPaths.cleanFilePath(path)
        val f = abs(rel)
        if (f.exists() && !f.delete()) throw IOException("could not delete $rel")
        pruneEmptyDirs(VaultPaths.dirOf(rel))
    }

    /**
     * Write-then-rename, so a crash mid-write never truncates a note. The
     * modification time is kept moving forward: two saves inside one
     * millisecond would otherwise share an mtime, and the mtime is what an
     * editor's save is checked against and what the link index caches by.
     */
    private fun replace(f: File, data: ByteArray) {
        f.parentFile?.mkdirs()
        val before = if (f.exists()) f.lastModified() else 0L
        val tmp = File(f.parentFile, f.name + ".tmp~")
        tmp.writeBytes(data)
        try {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
        if (before != 0L && f.lastModified() <= before) f.setLastModified(before + 1)
    }

    /** Emptied folders go, up to the root: a folder exists while a note is in it. */
    private fun pruneEmptyDirs(start: String) {
        var dir = start
        while (dir.isNotEmpty()) {
            val f = abs(dir)
            val entries = f.list() ?: return
            if (entries.isNotEmpty() || !f.delete()) return
            dir = VaultPaths.dirOf(dir)
        }
    }
}

/** Go compares strings by bytes; UTF-16 order differs above U+FFFF, so compare code points. */
internal object Utf8Order : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val x = a.codePoints().toArray()
        val y = b.codePoints().toArray()
        for (i in 0 until minOf(x.size, y.size)) {
            if (x[i] != y[i]) return x[i].compareTo(y[i])
        }
        return x.size.compareTo(y.size)
    }
}
