package io.github.chinmay28.thoughtmesh.core.sync

/**
 * The three-way comparison at the heart of sync — server/internal/cloud's
 * buildPlan and decide(), written out with no I/O so it is tested case by
 * case. Per path, against the version both sides held when they last agreed:
 *
 *     local == remote                 → nothing; just record the agreement
 *     local == base, remote != base   → pull
 *     local != base, remote == base   → push
 *     both differ, differently        → conflict; touch neither side
 *
 * Absence is a value ("" hash), which is what makes deletions propagate; with
 * no base, whichever side has a file added it, and both having it differently
 * is a conflict.
 */
object Plan {
    enum class Kind { NOTHING, PUSH, PULL, DELETE_REMOTE, DELETE_LOCAL, CONFLICT }

    data class Local(val rel: String, val size: Long, val mtimeMs: Long, val hash: String)

    data class Item(val rel: String, val kind: Kind, val local: Local?, val remote: RemoteFile?, val base: FileState?)

    fun decide(localHash: String, remoteHash: String, base: FileState?): Kind {
        if (localHash == remoteHash) return Kind.NOTHING
        if (base == null) {
            return when {
                localHash.isEmpty() -> Kind.PULL
                remoteHash.isEmpty() -> Kind.PUSH
                else -> Kind.CONFLICT
            }
        }
        val localChanged = localHash != base.hash
        val remoteChanged = remoteHash != base.hash
        return when {
            localChanged && remoteChanged -> Kind.CONFLICT
            localChanged -> if (localHash.isEmpty()) Kind.DELETE_REMOTE else Kind.PUSH
            remoteChanged -> if (remoteHash.isEmpty()) Kind.DELETE_LOCAL else Kind.PULL
            else -> Kind.CONFLICT // can't happen; take the safe reading
        }
    }

    /** One item per path any side knows of — contested paths included — in path order. */
    fun build(local: Map<String, Local>, remote: Map<String, RemoteFile>, state: SyncState): List<Item> {
        val paths = sortedSetOf<String>()
        paths += local.keys
        paths += remote.keys
        paths += state.files.keys
        paths += state.conflicts.keys
        return paths.map { rel ->
            val l = local[rel]
            val r = remote[rel]
            val b = state.files[rel]
            Item(rel, decide(l?.hash.orEmpty(), r?.hash.orEmpty(), b), l, r, b)
        }
    }
}
