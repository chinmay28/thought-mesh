package io.github.chinmay28.thoughtmesh.core

import org.json.JSONArray
import org.json.JSONObject

/** A server as the journal remembers it: what it was called then, and where it was. */
data class ServerRef(val name: String, val address: String) {
    /** The name, else the address. */
    val label: String get() = name.trim().ifEmpty { address }

    companion object {
        fun of(e: ServerEntry) = ServerRef(e.name, e.address)
    }
}

/** One automatic move away from a server that stopped answering. */
data class FailoverEvent(
    /** Wall-clock time, milliseconds since the epoch. */
    val atMs: Long,
    val kind: Kind,
    val from: ServerRef,
    /** Where the app went; null for [Kind.NONE_REACHABLE]. */
    val to: ServerRef?,
    /** Why [from] was declared unreachable, in plain words ([Reasons]). */
    val reason: String,
) {
    enum class Kind(val wire: String) {
        /** Switched to another server. */
        FAILOVER("failover"),

        /** No server in the list answered; the app stayed where it was. */
        NONE_REACHABLE("none-reachable"),
    }
}

/**
 * The last [CAP] failover events, newest first: what the "Failover history"
 * screen lists, kept as JSON in the app's settings. Manual switches are
 * never in it — only what the app did by itself.
 */
data class FailoverJournal(val events: List<FailoverEvent> = emptyList()) {

    /** [e] at the top; the oldest goes once there are more than [CAP]. */
    fun add(e: FailoverEvent): FailoverJournal = FailoverJournal((listOf(e) + events).take(CAP))

    fun toJson(): String = JSONArray().also { a ->
        for (e in events) {
            a.put(
                JSONObject()
                    .put("at", e.atMs)
                    .put("kind", e.kind.wire)
                    .put("from", ref(e.from))
                    .put("to", e.to?.let(::ref) ?: JSONObject.NULL)
                    .put("reason", e.reason),
            )
        }
    }.toString()

    companion object {
        const val CAP = 20
        val EMPTY = FailoverJournal()

        /**
         * What [toJson] wrote. Anything unreadable — a corrupt store, an
         * entry from who knows where — is dropped, never thrown: a lost
         * journal costs nothing, an app that cannot open costs everything.
         */
        fun parse(json: String?): FailoverJournal {
            if (json.isNullOrBlank()) return EMPTY
            val arr = try {
                JSONArray(json)
            } catch (_: Exception) {
                return EMPTY
            }
            val out = mutableListOf<FailoverEvent>()
            for (i in 0 until arr.length()) {
                event(arr.opt(i))?.let(out::add)
            }
            return FailoverJournal(out.sortedByDescending { it.atMs }.take(CAP))
        }

        private fun event(v: Any?): FailoverEvent? = try {
            val o = v as JSONObject
            val kind = FailoverEvent.Kind.entries.first { it.wire == o.getString("kind") }
            val to = o.optJSONObject("to")?.let(::refOf)
            if (kind == FailoverEvent.Kind.FAILOVER && to == null) null
            else FailoverEvent(o.getLong("at"), kind, refOf(o.getJSONObject("from")), if (kind == FailoverEvent.Kind.FAILOVER) to else null, o.optString("reason"))
        } catch (_: Exception) {
            null
        }

        private fun ref(r: ServerRef) = JSONObject().put("name", r.name).put("address", r.address)
        private fun refOf(o: JSONObject) = ServerRef(o.optString("name"), o.getString("address"))
    }
}
