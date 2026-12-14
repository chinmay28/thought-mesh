package io.github.chinmay28.thoughtmesh.core

import java.io.File

/**
 * How Thought Mesh on the phone is started: the command line and environment
 * for the thoughtmesh binary, worked out from the settings and the app's
 * directories.
 *
 * Kept apart from starting it so that what the server is told can be read,
 * and tested, without a phone. Every flag and variable here is one the server
 * declares (a test reads them out of its Go source); none of them exists only
 * for Android.
 */
data class ServerLaunch(
    /** The thoughtmesh binary, packaged as libthoughtmesh.so so Android installs it executable. */
    val binary: File,

    /**
     * Private to the app. Holds the vault, the cloud settings beside it, and
     * the server's home directory — see [vault] and [cloudSettings].
     */
    val dataDir: File,

    /** Private scratch space, which Android may clear. */
    val cacheDir: File,

    val port: Int,
    val shareOnNetwork: Boolean,

    /** What a network search lists this phone's Thought Mesh as. */
    val machineName: String,

    /** The file [DnsList] writes and the server re-reads; see server/internal/hostenv. */
    val dnsFile: File,

    /** An IANA zone name, e.g. "Europe/Berlin". */
    val timeZone: String,
) {
    /**
     * The notes: an ordinary folder of markdown files, and nothing else in
     * it — the server's rule, which the app keeps by putting everything of
     * its own somewhere else.
     */
    val vault: File get() = File(dataDir, "vault")

    /**
     * Dropbox settings, tokens and sync state: a file BESIDE the vault, never
     * inside it, so a token never rides along with the notes it syncs. The
     * server writes its sync state and pre-sync backups next to it.
     *
     * What the server keeps for syncing with another Thought Mesh
     * (thoughtmesh-peer*.json and its caches) goes in this file's directory
     * too, by the server's own default — which is why there is no flag for it
     * here, and why this must stay outside [vault].
     */
    val cloudSettings: File get() = File(dataDir, "thoughtmesh-cloud.json")

    fun command(): List<String> = buildList {
        add(binary.absolutePath)
        add("serve")
        add("--port"); add(port.toString())
        // Loopback unless asked: then only this phone's apps can reach it.
        add("--host"); add(if (shareOnNetwork) "0.0.0.0" else "127.0.0.1")
        add("--vault"); add(vault.absolutePath)
        add("--cloud-settings"); add(cloudSettings.absolutePath)
        // Answering a network search only makes sense on a server others can
        // reach (and the server never answers on a loopback bind anyway).
        add("--discovery-port"); add(if (shareOnNetwork) DiscoveryProtocol.PORT.toString() else "0")
        if (machineName.isNotBlank()) {
            add("--name"); add(machineName.trim())
        }
    }

    fun environment(): Map<String, String> = buildMap {
        // Go reads these for the home directory and temporary files; on
        // Android it would otherwise pick /sdcard and /data/local/tmp, which
        // the app cannot write. The pre-sync zip is staged in TMPDIR.
        put("HOME", dataDir.absolutePath)
        put("TMPDIR", cacheDir.absolutePath)
        // Dropbox sync needs names resolved, and a phone has no
        // /etc/resolv.conf: the app keeps this file naming the current
        // network's DNS servers.
        put("THOUGHTMESH_DNS_FILE", dnsFile.absolutePath)
        // Used only while the phone reports no servers of its own: some VPNs
        // and carriers do not say.
        put("THOUGHTMESH_DNS", DnsList.FALLBACK.joinToString(","))
        // Go on Android starts in UTC; history subjects, sync times and the
        // log should read in the phone's zone.
        if (timeZone.isNotBlank()) put("THOUGHTMESH_TZ", timeZone)
    }
}

/** The DNS server file Thought Mesh on the phone reads (server/internal/hostenv). */
object DnsList {
    /** Asked only when the phone names no DNS servers at all. */
    val FALLBACK = listOf("1.1.1.1", "8.8.8.8")

    /**
     * The file's contents for these servers: one address per line, IPv6
     * scopes dropped (the server cannot use them), duplicates once.
     */
    fun render(servers: List<String>): String {
        val lines = servers
            .map { it.trim().removePrefix("/").substringBefore('%') }
            .filter { it.isNotEmpty() }
            .distinct()
        return buildString {
            append("# DNS servers of the phone's current network, written by the Thought Mesh app.\n")
            for (line in lines) append(line).append('\n')
        }
    }
}

/** What a phone gets called when the person has not named it. */
object MachineName {
    /**
     * A name from the phone's own: the name the person gave the device, else
     * its maker and model ("Pixel 9"), else "phone". Reduced to what reads
     * well in a list and travels on a command line.
     */
    fun of(deviceName: String?, manufacturer: String?, model: String?): String {
        val chosen = deviceName?.takeIf { it.isNotBlank() }
            ?: listOfNotNull(manufacturer?.takeIf { it.isNotBlank() }, model?.takeIf { it.isNotBlank() })
                .let { parts ->
                    // "Google Pixel 9" reads oddly when the model already says it.
                    if (parts.size == 2 && parts[1].startsWith(parts[0], ignoreCase = true)) parts[1] else parts.joinToString(" ")
                }
                .takeIf { it.isNotBlank() }
            ?: "phone"
        val cleaned = chosen.filter { !it.isISOControl() }.trim().replace(Regex("\\s+"), " ")
        return cleaned.take(48).ifBlank { "phone" }
    }
}
