package io.github.chinmay28.thoughtmesh.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * One server in "Connect to a server": its address, spelled out as
 * [Origin.parse] reads it (so "pi.local" is stored as "http://pi.local:8881"),
 * and an optional name the person gave it.
 */
data class ServerEntry(val address: String, val name: String = "") {
    /** The origin the address names; null only for something stored by hand. */
    val origin: Origin? get() = Origin.parse(address).getOrNull()

    /** What the app calls it: the name, else the address. */
    val label: String get() = name.trim().ifEmpty { address }

    /** What Settings and the switch shortcut call it: the name, else the host. */
    val shortLabel: String get() = name.trim().ifEmpty { origin?.host ?: address }
}

/**
 * The servers the thin client can show, in the order failover tries them,
 * and which one is in use ([active]).
 *
 * Immutable: every change returns a new list, or a failure whose message is
 * fit to show (a duplicate, an address that is not one, removing the last
 * server while one is needed). Order is the person's preference and nothing
 * here reorders it except [moveUp] and [moveDown] — a failover only moves
 * [active].
 */
data class ServerList(val entries: List<ServerEntry> = emptyList(), val active: Int = 0) {

    init {
        require(entries.isEmpty() || active in entries.indices) { "active out of range" }
    }

    val size: Int get() = entries.size
    fun isEmpty(): Boolean = entries.isEmpty()

    /** The server in use; null when there is none. */
    val current: ServerEntry? get() = entries.getOrNull(active)

    /** Its origin; a failure with the message to show when there is none. */
    fun activeOrigin(): Result<Origin> {
        val e = current ?: return Result.failure(IllegalArgumentException("Enter the server's address."))
        return Origin.parse(e.address)
    }

    /** [address] as typed, added at the end; refused when it is not an address or already listed. */
    fun add(address: String, name: String = ""): Result<ServerList> {
        val o = Origin.parse(address).getOrElse { return Result.failure(it) }
        indexOf(o)?.let { return Result.failure(duplicate(entries[it])) }
        val next = entries + ServerEntry(o.toString(), name.trim())
        return Result.success(ServerList(next, if (entries.isEmpty()) 0 else active))
    }

    /**
     * Makes [address] the server in use: the entry already listed for it, or
     * a new one at the end. What the first-run screen and the one-tap
     * switch's address prompt do with the one address they ask for.
     */
    fun useOrAdd(address: String): Result<ServerList> {
        val o = Origin.parse(address).getOrElse { return Result.failure(it) }
        indexOf(o)?.let { return Result.success(copy(active = it)) }
        return add(o.toString()).map { it.copy(active = it.size - 1) }
    }

    /** Entry [index] with a new address and name; refused when that address is another entry's. */
    fun edit(index: Int, address: String, name: String): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IndexOutOfBoundsException("No server $index."))
        val o = Origin.parse(address).getOrElse { return Result.failure(it) }
        indexOf(o)?.takeIf { it != index }?.let { return Result.failure(duplicate(entries[it])) }
        val next = entries.toMutableList().also { it[index] = ServerEntry(o.toString(), name.trim()) }
        return Result.success(copy(entries = next))
    }

    /**
     * Entry [index] gone. With [keepOne] (the app is connecting to a server)
     * the last one cannot go: there would be nothing to show.
     */
    fun remove(index: Int, keepOne: Boolean): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IndexOutOfBoundsException("No server $index."))
        if (keepOne && entries.size == 1) return Result.failure(LastServer())
        val next = entries.toMutableList().also { it.removeAt(index) }
        val nextActive = when {
            next.isEmpty() -> 0
            index < active -> active - 1
            index == active -> minOf(active, next.size - 1)
            else -> active
        }
        return Result.success(ServerList(next, nextActive))
    }

    fun moveUp(index: Int): ServerList = swap(index, index - 1)
    fun moveDown(index: Int): ServerList = swap(index, index + 1)

    /** Entry [index] in use; the list itself does not change. */
    fun use(index: Int): ServerList = if (index in entries.indices) copy(active = index) else this

    /** The entry whose address is [origin], if any. */
    fun indexOf(origin: Origin): Int? = entries.indexOfFirst { it.origin == origin }.takeIf { it >= 0 }

    private fun swap(a: Int, b: Int): ServerList {
        if (a !in entries.indices || b !in entries.indices) return this
        val next = entries.toMutableList().also { val t = it[a]; it[a] = it[b]; it[b] = t }
        // The server in use stays the one in use, wherever it moved to.
        val nextActive = when (active) {
            a -> b
            b -> a
            else -> active
        }
        return ServerList(next, nextActive)
    }

    private fun duplicate(e: ServerEntry) =
        IllegalArgumentException("That server is already in the list" + (if (e.name.isNotBlank()) " as “${e.name}”." else "."))

    fun toJson(): String = JSONObject()
        .put("active", active)
        .put("servers", JSONArray().also { a -> entries.forEach { a.put(JSONObject().put("address", it.address).put("name", it.name)) } })
        .toString()

    /** Refused: removing the last server while connecting to one. */
    class LastServer : IllegalStateException("At least one server is needed to connect to one.")

    companion object {
        val EMPTY = ServerList()

        /** A list of [addresses] as typed, the first in use; ones that are not addresses are left out. */
        fun of(vararg addresses: String): ServerList =
            addresses.fold(EMPTY) { l, a -> l.add(a).getOrDefault(l) }

        /**
         * The list as stored: [json] (what [toJson] wrote), or, when there is
         * none yet — the first launch after an update — the single
         * [legacyAddress] the app used to keep, as the first and only entry.
         * Stored garbage reads as the legacy address too rather than
         * throwing: an app that cannot read its settings would not open.
         */
        fun load(json: String?, legacyAddress: String): ServerList {
            if (!json.isNullOrBlank()) parse(json)?.let { return it }
            return of(legacyAddress)
        }

        private fun parse(json: String): ServerList? = try {
            val o = JSONObject(json)
            val arr = o.optJSONArray("servers") ?: JSONArray()
            var list = EMPTY
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                list = list.add(e.optString("address"), e.optString("name")).getOrDefault(list)
            }
            list.use(o.optInt("active", 0))
        } catch (_: Exception) {
            null
        }
    }
}
