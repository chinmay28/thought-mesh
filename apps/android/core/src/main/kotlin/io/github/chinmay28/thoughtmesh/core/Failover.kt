package io.github.chinmay28.thoughtmesh.core

/** What [Failover] wants done next. */
sealed interface FailoverStep {
    /** Nothing until the next tick. */
    data object Wait : FailoverStep

    /**
     * Probe these entries of the list, in this order, stopping at the first
     * that answers healthy, and hand what was found to [Failover.onRound].
     */
    data class Probe(val order: List<Int>) : FailoverStep

    /**
     * Show entry [index] — its start page, not the path that was open, since
     * a note's address on one server means nothing on another — make it the
     * server in use, and announce and journal [event].
     */
    data class SwitchTo(val index: Int, val event: FailoverEvent) : FailoverStep

    /**
     * No server answered: show "cannot reach" with Retry, and keep probing.
     * [event] is set the first time only, and only when there was somewhere
     * to fail over to; announce and journal it then.
     */
    data class NoneReachable(val event: FailoverEvent?) : FailoverStep

    /** The server in use answers again after none did: reload it, quietly. */
    data object Recovered : FailoverStep
}

/**
 * When to give up on the server in use and which one to show instead.
 *
 * No threads, no clock and no I/O of its own: the app runs a timer every
 * [INTERVAL_MS] and the probes ([ServerProbe]), tells this what happened,
 * and does what it answers. The rules:
 *
 * - the server in use is declared unreachable after [FAILURES_TO_DECLARE]
 *   failed probes in a row, so one lost packet does not move anyone mid-edit;
 *   a page that fails to load counts as one, and asks for another at once;
 * - then the other entries are tried in list order, the one in use skipped,
 *   and the first healthy one is switched to; the list is never reordered;
 * - when none answers, that is announced once, and every entry — the one in
 *   use first — is tried on each tick until one does;
 * - a server earlier in the list coming back does not move the person back
 *   to it ([FAIL_BACK]); they pick it themselves.
 *
 * Anything that changes the list or the server in use outside this (the
 * person picks another, or edits the list) should [reset] it.
 */
class Failover(
    private val failBack: Boolean = FAIL_BACK,
    private val threshold: Int = FAILURES_TO_DECLARE,
) {
    private sealed interface State {
        data class Watching(val failures: Int) : State
        data class Sweeping(val reason: String) : State
        data class Down(val reason: String) : State
    }

    private var state: State = State.Watching(0)

    /** Whether no server answered on the last try. */
    val down: Boolean get() = state is State.Down

    fun reset() {
        state = State.Watching(0)
    }

    /** What the timer probes. */
    fun tick(list: ServerList): FailoverStep.Probe = when (state) {
        is State.Down -> FailoverStep.Probe(listOf(list.active) + others(list))
        else -> FailoverStep.Probe(if (failBack) (0..list.active).toList() else listOf(list.active))
    }

    /** The page failed to load (see [PageError.counts]): a failed probe of the server in use. */
    fun pageFailed(list: ServerList, reason: String, nowMs: Long): FailoverStep {
        val s = state as? State.Watching ?: return FailoverStep.Wait
        return activeFailed(list, s, reason, nowMs, again = FailoverStep.Probe(listOf(list.active)))
    }

    /**
     * What a [FailoverStep.Probe] found: entry index to result, in the order
     * probed, ending at the first healthy one if any.
     */
    fun onRound(list: ServerList, results: List<Pair<Int, ProbeResult>>, nowMs: Long): FailoverStep {
        if (list.isEmpty()) return FailoverStep.Wait
        val healthy = results.firstOrNull { it.second is ProbeResult.Healthy }?.first
        return when (val s = state) {
            is State.Watching -> {
                val mine = results.firstOrNull { it.first == list.active }?.second
                when {
                    healthy != null && healthy != list.active && failBack -> {
                        state = State.Watching(0)
                        FailoverStep.SwitchTo(healthy, event(list, healthy, "a server earlier in the list is back", nowMs))
                    }
                    mine is ProbeResult.Healthy -> {
                        state = State.Watching(0)
                        FailoverStep.Wait
                    }
                    mine is ProbeResult.Down -> activeFailed(list, s, mine.reason, nowMs, again = FailoverStep.Wait)
                    else -> FailoverStep.Wait
                }
            }
            is State.Sweeping -> if (healthy != null && healthy != list.active) {
                state = State.Watching(0)
                FailoverStep.SwitchTo(healthy, event(list, healthy, s.reason, nowMs))
            } else {
                noneReachable(list, s.reason, nowMs)
            }
            is State.Down -> when (healthy) {
                null -> FailoverStep.Wait
                list.active -> {
                    state = State.Watching(0)
                    FailoverStep.Recovered
                }
                else -> {
                    state = State.Watching(0)
                    FailoverStep.SwitchTo(healthy, event(list, healthy, s.reason, nowMs))
                }
            }
        }
    }

    private fun activeFailed(list: ServerList, s: State.Watching, reason: String, nowMs: Long, again: FailoverStep): FailoverStep {
        val failures = s.failures + 1
        if (failures < threshold) {
            state = State.Watching(failures)
            return again
        }
        val others = others(list)
        if (others.isEmpty()) return noneReachable(list, reason, nowMs)
        state = State.Sweeping(reason)
        return FailoverStep.Probe(others)
    }

    private fun noneReachable(list: ServerList, reason: String, nowMs: Long): FailoverStep {
        state = State.Down(reason)
        // With one server there is nothing to fail over to, and no failover
        // to tell anyone about: the page's own "cannot reach" says it all.
        val from = list.current
        val event = if (list.size > 1 && from != null) {
            FailoverEvent(nowMs, FailoverEvent.Kind.NONE_REACHABLE, ServerRef.of(from), null, reason)
        } else {
            null
        }
        return FailoverStep.NoneReachable(event)
    }

    private fun event(list: ServerList, to: Int, reason: String, nowMs: Long) = FailoverEvent(
        nowMs,
        FailoverEvent.Kind.FAILOVER,
        ServerRef.of(list.entries[list.active]),
        ServerRef.of(list.entries[to]),
        reason,
    )

    private fun others(list: ServerList): List<Int> = list.entries.indices.filter { it != list.active }

    companion object {
        /** How often the server in use is looked at while the app is on screen. */
        const val INTERVAL_MS = 15_000L

        /** Failed probes in a row before the server in use is given up on. */
        const val FAILURES_TO_DECLARE = 2

        /**
         * Whether a server earlier in the list coming back moves the app back
         * to it. Off: that would reload the page under the person.
         */
        const val FAIL_BACK = false
    }
}

/**
 * Where something written through the API (the share target) lands when the
 * server in use may be down: the server in use first, then the rest in list
 * order, each checked with a probe before anything is sent to it.
 */
object WriteTarget {
    /** The order servers are tried in. */
    fun order(list: ServerList): List<Int> =
        if (list.isEmpty()) emptyList() else listOf(list.active) + list.entries.indices.filter { it != list.active }

    /** Where a write went: entry [index], after the [skipped] servers did not answer. */
    data class Landed<T>(val index: Int, val value: T, val skipped: List<Pair<Int, String>>)

    /** No server took the write; [skipped] says why for each. */
    class NoneReachable(val skipped: List<Pair<Int, String>>) : Exception("No server answered.")

    /**
     * Tries [write] on each server in [order] that [probe] finds healthy. A
     * write that got no answer at all (an [java.io.IOException]) moves on to
     * the next server; any other failure — the server answered and refused —
     * is final, since that server is up and would only refuse again.
     */
    fun <T> run(list: ServerList, probe: (Origin) -> ProbeResult, write: (Origin) -> T): Result<Landed<T>> {
        val skipped = mutableListOf<Pair<Int, String>>()
        for (i in order(list)) {
            val origin = list.entries[i].origin ?: continue
            when (val p = probe(origin)) {
                is ProbeResult.Down -> skipped += i to p.reason
                is ProbeResult.Healthy -> try {
                    return Result.success(Landed(i, write(origin), skipped.toList()))
                } catch (e: java.io.IOException) {
                    skipped += i to Reasons.of(e)
                } catch (e: Exception) {
                    return Result.failure(e)
                }
            }
        }
        return Result.failure(NoneReachable(skipped))
    }
}
