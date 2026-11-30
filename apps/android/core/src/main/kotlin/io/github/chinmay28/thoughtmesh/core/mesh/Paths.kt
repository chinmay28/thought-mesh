package io.github.chinmay28.thoughtmesh.core.mesh

/**
 * Vault paths, validated exactly as the server validates them
 * (server/internal/vault: CleanPath, SanitizeName, CleanFilePath;
 * internal/mesh: CleanFolder), so a vault written on the phone is one the
 * server opens without a complaint, and the other way round.
 *
 * A note is named by its vault-relative path with forward slashes, always
 * ending in ".md" ("journal/2026-08-23.md"). No escaping the root, no hidden
 * segments, none of `#|[]\:*?"<>` (they break wikilinks, or the filesystems a
 * vault gets synced to), no control characters.
 *
 * Lengths are counted in UTF-8 bytes, as Go's len() counts them.
 */
object VaultPaths {
    /** Wikilink syntax (# | [ ]) and what Windows and most sync targets refuse. */
    const val FORBIDDEN = "#|[]\\:*?\"<>"
    const val MAX_SEGMENT = 200
    const val MAX_PATH = 512

    /** The canonical form of a note path, or a [ValidationException]. */
    fun cleanPath(raw: String): String {
        var p = raw.trim()
        if (p.isEmpty()) throw ValidationException("note path is empty")
        if (bytes(p) > MAX_PATH) throw ValidationException("note path longer than $MAX_PATH characters")
        if (!p.lowercase().endsWith(".md")) p += ".md"
        val segs = p.split('/')
        segs.forEachIndexed { i, seg ->
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw ValidationException("note path has an empty, '.' or '..' segment")
            }
            if (seg.startsWith(".")) throw ValidationException("note path segments must not start with '.'")
            if (bytes(seg) > MAX_SEGMENT) throw ValidationException("path segment longer than $MAX_SEGMENT characters")
            if (seg.any { it in FORBIDDEN }) throw ValidationException("note path must not contain any of $FORBIDDEN")
            if (seg.any(::isControl)) throw ValidationException("note path contains a control character")
            if (i == segs.lastIndex && seg.equals(".md", ignoreCase = true)) throw ValidationException("note name is empty")
        }
        return segs.joinToString("/")
    }

    /** A free-form title as a usable file stem: forbidden characters become "-". */
    fun sanitizeName(raw: String): String {
        val b = StringBuilder()
        for (c in raw.trim()) {
            b.append(if (c in FORBIDDEN || c == '/' || isControl(c)) '-' else c)
        }
        var out = b.toString().trim(' ', '.', '-')
        if (out.isEmpty()) throw ValidationException("note name is empty")
        out = truncateBytes(out, MAX_SEGMENT - 3) // leave room for ".md"
        return out
    }

    /**
     * Any file in the vault, notes or not (attachments, for sync and the
     * archive): looser than [cleanPath] about characters, as strict about
     * escaping the root and hidden segments.
     */
    fun cleanFilePath(raw: String): String {
        val p = raw.removePrefix("./").trim()
        if (p.isEmpty()) throw ValidationException("file path is empty")
        if (bytes(p) > MAX_PATH) throw ValidationException("file path longer than $MAX_PATH characters")
        if (p.startsWith("/") || p.contains('\\')) throw ValidationException("unusable file path: \"$p\"")
        for (seg in p.split('/')) {
            if (seg.isEmpty() || seg == "." || seg == ".." || seg.startsWith(".")) {
                throw ValidationException("unusable file path: \"$p\"")
            }
            if (bytes(seg) > MAX_SEGMENT) throw ValidationException("path segment longer than $MAX_SEGMENT characters")
            if (seg.any(::isControl)) throw ValidationException("unusable file path: \"$p\"")
        }
        return p
    }

    /** A folder path, validated as a note path would be; "" is the vault root. */
    fun cleanFolder(raw: String): String {
        val p = raw.trim().trim('/')
        if (p.isEmpty()) return ""
        return cleanPath("$p/x.md").removeSuffix("/x.md")
    }

    /** The file name without ".md". */
    fun nameOf(path: String): String {
        val base = path.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(0, dot) else if (dot == 0) "" else base
    }

    /** The folder a path is in ("" at the root). */
    fun dirOf(path: String): String = path.substringBeforeLast('/', "")

    /** A folder and the rest, with "" as the root. */
    fun join(folder: String, rest: String): String = if (folder.isEmpty()) rest else "$folder/$rest"

    private fun isControl(c: Char) = c < ' ' || c == '\u007f'

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size

    private fun truncateBytes(s: String, max: Int): String {
        if (bytes(s) <= max) return s
        var n = 0
        val b = StringBuilder()
        for (cp in s.codePoints().toArray()) {
            val str = String(Character.toChars(cp))
            val len = bytes(str)
            if (n + len > max) break
            b.append(str)
            n += len
        }
        return b.toString()
    }
}

/** What the server maps to a status: 400, 404 and 409 (twice). */
sealed class VaultException(message: String) : Exception(message)

/** Input the person can fix. */
class ValidationException(message: String) : VaultException(message)

/** A note (or folder) that is not there. */
class NotFoundException(val path: String) : VaultException("note not found: $path")

/** A create or rename onto a name already taken. */
class ExistsException(val path: String) : VaultException("note already exists: $path")

/** A save made against a version of a note that has since changed. */
class StaleException(val path: String) : VaultException("note changed on disk since it was loaded: $path")
