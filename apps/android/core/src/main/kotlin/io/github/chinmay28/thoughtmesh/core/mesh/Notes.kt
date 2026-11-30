package io.github.chinmay28.thoughtmesh.core.mesh

import io.github.chinmay28.thoughtmesh.core.Journal
import io.github.chinmay28.thoughtmesh.core.NoteName
import java.time.LocalDate
import java.time.LocalDateTime

/** A note with what links out of it and what links to it — the server's GET /api/notes/{path}. */
data class Note(val info: NoteInfo, val content: String, val links: List<Link>, val backlinks: List<Backlink>)

/**
 * What the phone's screens do with notes, as the server's API handlers do it
 * (server/internal/api): create by name and folder or by path, save with an
 * optional base mtime (a mismatch is a [StaleException] — the editor then
 * offers keep mine / take theirs / merge), today's journal note, and the share
 * sheet's two captures. One place, so the screens hold no rules of their own.
 */
class Notes(val mesh: Mesh) {
    private val vault get() = mesh.vault

    fun get(path: String): Note {
        val (content, info) = vault.read(path)
        val snap = mesh.snapshot()
        return Note(info, content, snap.links(info.path), snap.backlinks(info.path))
    }

    /** POST /api/notes: [path] wins; otherwise [name] (sanitized) in [dir]. */
    fun create(name: String = "", dir: String = "", content: String = "", path: String = ""): NoteInfo {
        val p = path.ifEmpty {
            val stem = VaultPaths.sanitizeName(name)
            val d = dir.trim('/')
            if (d.isEmpty()) "$stem.md" else "$d/$stem.md"
        }
        return vault.create(p, content)
    }

    /** PUT /api/notes/{path}. */
    fun save(path: String, content: String, baseMtimeMs: Long?): NoteInfo {
        val info = vault.stat(path)
        if (baseMtimeMs != null && baseMtimeMs != info.mtimeMs) throw StaleException(info.path)
        return vault.write(info.path, content)
    }

    /** /today: journal/YYYY-MM-DD.md, made with its heading on the first visit. Returns it and whether it is new. */
    fun today(day: LocalDate = LocalDate.now()): Pair<NoteInfo, Boolean> {
        val path = Journal.path(day)
        return try {
            vault.stat(path) to false
        } catch (_: NotFoundException) {
            try {
                vault.create(path, Journal.fresh(day)) to true
            } catch (_: ExistsException) {
                vault.stat(path) to false
            }
        }
    }

    /** The composer: named from the first line, stepping " 2", " 3" … past names taken. */
    fun newFromBody(body: String, dir: String = "", now: LocalDateTime = LocalDateTime.now()): NoteInfo {
        val base = NoteName.fromBody(body, now)
        val content = body.trimEnd() + "\n"
        for (i in 0 until MAX_NAME_TRIES) {
            val name = if (i == 0) base else "$base ${i + 1}"
            try {
                return create(name = name, dir = dir, content = content)
            } catch (_: ExistsException) {
                continue
            }
        }
        throw ExistsException("“$base” and ${MAX_NAME_TRIES - 1} numbered variants all exist already.")
    }

    /** Shared text as a new paragraph at the end of today's note. */
    fun appendToToday(text: String, day: LocalDate = LocalDate.now()): NoteInfo {
        val (info, _) = today(day)
        repeat(MAX_RACES) {
            val (content, at) = vault.read(info.path)
            try {
                return save(at.path, Journal.append(content, text), at.mtimeMs)
            } catch (_: StaleException) {
                // changed under us: read it again
            }
        }
        throw StaleException(info.path)
    }

    private companion object {
        const val MAX_NAME_TRIES = 20
        const val MAX_RACES = 3
    }
}
