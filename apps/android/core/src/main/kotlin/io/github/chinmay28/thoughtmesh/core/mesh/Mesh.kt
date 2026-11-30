package io.github.chinmay28.thoughtmesh.core.mesh

/** A link out of a note, resolved: [path] is null when no note matches yet. */
data class Link(val target: String, val path: String?, val name: String?)

/** A note that links here, with the first mention's line and how many there are. */
data class Backlink(val path: String, val name: String, val snippet: String, val count: Int)

/** One search hit: a name match has no snippet; a content match its first line. */
data class SearchResult(val path: String, val name: String, val snippet: String, val line: Int)

/** A node of the vault graph; [missing] for a target no note satisfies yet. */
data class GraphNode(val id: String, val name: String, val missing: Boolean, val linksIn: Int, val linksOut: Int)

data class GraphEdge(val from: String, val to: String)

/** A folder — a category — with the notes directly in it and in all below. */
data class Folder(val path: String, val name: String, val depth: Int, val count: Int, val total: Int)

/** What a folder rename or removal did. */
data class FolderMove(val moved: Int, val updated: Int)

/**
 * One consistent view of the vault's link structure — server/internal/mesh's
 * Snapshot, with the same answers: a bare name resolves case-insensitively to
 * any note of that name, the shortest path winning a tie (then the alphabet);
 * a target with "/" is tried as a path first and then by its last segment.
 */
class Snapshot internal constructor(
    val notes: List<NoteInfo>,
    private val links: Map<String, List<Links.Raw>>,
) {
    private val byPath = notes.associateBy { it.path }
    private val lowerPaths = notes.associate { it.path.lowercase() to it.path }
    private val byLower: Map<String, List<String>> = notes.groupBy({ it.name.lowercase() }, { it.path })
        .mapValues { (_, paths) -> paths.sortedWith(compareBy<String> { it.toByteArray().size }.then(Utf8Order)) }

    fun info(path: String): NoteInfo? = byPath[path]

    fun rawLinks(path: String): List<Links.Raw> = links[path].orEmpty()

    /** The path of the note [target] names, or null. */
    fun resolve(target: String): String? {
        val t = target.trim()
        if (t.isEmpty()) return null
        var lower = t.removeSuffix(".md").lowercase()
        if (lower.contains('/')) {
            lowerPaths["$lower.md"]?.let { return it }
            lower = lower.substringAfterLast('/')
        }
        return byLower[lower]?.firstOrNull()
    }

    /** Outgoing links, one per distinct target, in order of first appearance. */
    fun links(path: String): List<Link> {
        val seen = HashSet<String>()
        return rawLinks(path).mapNotNull { raw ->
            if (!seen.add(raw.target.lowercase())) return@mapNotNull null
            val p = resolve(raw.target)
            Link(raw.target, p, p?.let { byPath[it]?.name })
        }
    }

    fun backlinks(path: String): List<Backlink> = notes.mapNotNull { src ->
        if (src.path == path) return@mapNotNull null
        val hits = rawLinks(src.path).filter { resolve(it.target) == path }
        if (hits.isEmpty()) null else Backlink(src.path, src.name, hits.first().snippet, hits.size)
    }

    /** The whole vault: notes, ghost nodes for missing targets, deduplicated edges. */
    fun graph(): Pair<List<GraphNode>, List<GraphEdge>> {
        val nodes = ArrayList<GraphNode>()
        val index = HashMap<String, Int>()
        for (n in notes) {
            index[n.path] = nodes.size
            nodes += GraphNode(n.path, n.name, false, 0, 0)
        }
        val edges = ArrayList<GraphEdge>()
        val seen = HashSet<String>()
        for (src in notes) {
            for (raw in rawLinks(src.path)) {
                var to = resolve(raw.target)
                if (to == null) {
                    val ghost = "missing:" + raw.target.lowercase()
                    if (ghost !in index) {
                        index[ghost] = nodes.size
                        nodes += GraphNode(ghost, raw.target.trim(), true, 0, 0)
                    }
                    to = ghost
                }
                if (to == src.path) continue
                if (!seen.add(src.path + "\u0000" + to)) continue
                edges += GraphEdge(src.path, to)
                val i = index.getValue(src.path)
                nodes[i] = nodes[i].copy(linksOut = nodes[i].linksOut + 1)
                val j = index.getValue(to)
                nodes[j] = nodes[j].copy(linksIn = nodes[j].linksIn + 1)
            }
        }
        return nodes to edges
    }

    /**
     * Every folder, ancestors included and the root ("") always first,
     * sorted case-insensitively — the tree in walking order.
     */
    fun folders(): List<Folder> {
        data class Acc(val path: String, var count: Int = 0, var total: Int = 0)
        val byPath = linkedMapOf("" to Acc(""))
        for (n in notes) {
            byPath.getOrPut(n.dir) { Acc(n.dir) }.count++
            var p = n.dir
            while (true) {
                byPath.getOrPut(p) { Acc(p) }.total++
                if (p.isEmpty()) break
                p = VaultPaths.dirOf(p)
            }
        }
        return byPath.values
            .map { Folder(it.path, it.path.substringAfterLast('/'), if (it.path.isEmpty()) 0 else it.path.count { c -> c == '/' } + 1, it.count, it.total) }
            .sortedWith(compareBy<Folder, String>(Utf8Order) { it.path.lowercase() }.thenBy(Utf8Order) { it.path })
    }

    /** Notes in [folder] and below, with the part of their path after it. */
    internal fun under(folder: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (n in notes) {
            val p = n.path
            when {
                folder.isEmpty() -> out[p] = p
                p.length > folder.length && p.substring(0, folder.length + 1).equals("$folder/", ignoreCase = true) ->
                    out[p] = p.substring(folder.length + 1)
            }
        }
        return out
    }
}

/**
 * The mesh: derived from the files on every [snapshot], never persisted, so
 * it is right even when a sync or another app changed the folder behind our
 * back. Each note's parse is cached by (mtime, size), so a snapshot of an
 * unchanged vault costs a directory walk and no reads.
 *
 * Every write that moves a note goes through [rename], which rewrites the
 * links that pointed at it — the reason a note is never moved any other way.
 */
class Mesh(val vault: VaultStore) {
    private data class Parsed(val mtimeMs: Long, val size: Long, val links: List<Links.Raw>)

    private val cache = HashMap<String, Parsed>()

    @Synchronized
    fun snapshot(): Snapshot {
        val notes = vault.list()
        val links = HashMap<String, List<Links.Raw>>(notes.size)
        val seen = HashSet<String>()
        for (n in notes) {
            seen += n.path
            val c = cache[n.path]
            if (c != null && c.mtimeMs == n.mtimeMs && c.size == n.size) {
                links[n.path] = c.links
                continue
            }
            val (content, info) = try {
                vault.read(n.path)
            } catch (_: NotFoundException) {
                continue // gone between the walk and the read; the next snapshot heals
            }
            val parsed = Links.parse(content)
            cache[n.path] = Parsed(info.mtimeMs, info.size, parsed)
            links[n.path] = parsed
        }
        cache.keys.retainAll(seen)
        return Snapshot(notes, links)
    }

    /** Name matches first (no snippet), then content matches with their first line; at most 100. */
    fun search(query: String): List<SearchResult> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val names = ArrayList<SearchResult>()
        val contents = ArrayList<SearchResult>()
        for (n in vault.list()) {
            if (n.name.contains(q, ignoreCase = true)) {
                names += SearchResult(n.path, n.name, "", 0)
                continue
            }
            val content = try {
                vault.read(n.path).first
            } catch (_: NotFoundException) {
                continue
            }
            val idx = content.indexOf(q, ignoreCase = true)
            if (idx < 0) continue
            val lineNo = content.substring(0, idx).count { it == '\n' } + 1
            val start = content.lastIndexOf('\n', idx).let { if (it < 0) 0 else it + 1 }
            val end = content.indexOf('\n', idx).let { if (it < 0) content.length else it }
            contents += SearchResult(n.path, n.name, content.substring(start, end).trim().take(Links.SNIPPET_MAX), lineNo)
        }
        return (names + contents).take(MAX_SEARCH)
    }

    /**
     * Moves a note and rewrites the wikilinks that pointed at it — to its bare
     * name when that now means this note unambiguously, else its full path.
     * Returns the note and how many other notes were rewritten.
     */
    fun rename(oldPath: String, newPath: String): Pair<NoteInfo, Int> {
        val pre = snapshot()
        val old = vault.stat(oldPath)
        val referrers = pre.notes.filter { n -> pre.rawLinks(n.path).any { pre.resolve(it.target) == old.path } }.map { it.path }
        val moved = vault.rename(old.path, newPath)
        val post = snapshot()
        val newTarget = if (post.resolve(moved.name) == moved.path) moved.name else moved.path.removeSuffix(".md")
        var updated = 0
        for (r in referrers) {
            val ref = if (r == old.path) moved.path else r
            val content = try {
                vault.read(ref).first
            } catch (_: NotFoundException) {
                continue
            }
            val (next, changed) = Links.rewrite(content, { pre.resolve(it) == old.path }, newTarget)
            // A link rewritten to exactly what it said is not a change worth a write.
            if (!changed || next == content) continue
            vault.write(ref, next)
            updated++
        }
        return moved to updated
    }

    /**
     * Moves a folder and everything under it, one note at a time through
     * [rename], so no link into it is left dangling. Onto an existing folder
     * it merges; a note whose name is taken there stays where it is.
     */
    fun renameFolder(from: String, to: String): FolderMove {
        val f = VaultPaths.cleanFolder(from)
        val t = VaultPaths.cleanFolder(to)
        if (f.isEmpty()) throw ValidationException("the vault root is not a folder that can be renamed")
        if (f == t) return FolderMove(0, 0)
        if (t.isNotEmpty() && "${t.lowercase()}/".startsWith("${f.lowercase()}/")) {
            throw ValidationException("a folder cannot be moved inside itself")
        }
        val under = snapshot().under(f)
        if (under.isEmpty()) throw NotFoundException(f)
        return moveAll(under, t)
    }

    /** Unfiles a folder: its notes move up one level, keeping their own substructure. Never deletes a note. */
    fun deleteFolder(path: String): FolderMove {
        val f = VaultPaths.cleanFolder(path)
        if (f.isEmpty()) throw ValidationException("the vault root is not a folder that can be removed")
        val under = snapshot().under(f)
        if (under.isEmpty()) throw NotFoundException(f)
        return moveAll(under, VaultPaths.dirOf(f))
    }

    /** Files a note under [folder], keeping its name; "" is the vault root. */
    fun moveNote(path: String, folder: String): Pair<NoteInfo, Int> {
        val dest = VaultPaths.cleanFolder(folder)
        val info = vault.stat(path)
        return rename(info.path, VaultPaths.join(dest, info.name))
    }

    private fun moveAll(under: Map<String, String>, dest: String): FolderMove {
        var moved = 0
        var updated = 0
        // Deepest first, so no move passes through a path a shallower one claimed.
        for (p in under.keys.sortedWith(Utf8Order.reversed())) {
            val target = VaultPaths.join(dest, under.getValue(p))
            if (target == p) continue
            try {
                updated += rename(p, target).second
                moved++
            } catch (_: ExistsException) {
                // taken there; it stays where it is
            }
        }
        return FolderMove(moved, updated)
    }

    private companion object {
        const val MAX_SEARCH = 100
    }
}
