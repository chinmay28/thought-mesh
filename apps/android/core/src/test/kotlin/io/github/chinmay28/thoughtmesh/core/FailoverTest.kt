package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailoverTest {
    private val three = ServerList.of("a.local", "b.local", "c.local").edit(1, "b.local", "Bee").getOrThrow()
    private val ok = ProbeResult.Healthy("v1")
    private fun down(reason: String = Reasons.TIMED_OUT) = ProbeResult.Down(reason)
    private val now = 1_000L

    /** Runs one tick and answers its probes from [answers] (entry → result), as the app would. */
    private fun round(f: Failover, list: ServerList, answers: Map<Int, ProbeResult>): FailoverStep {
        var step: FailoverStep = f.tick(list)
        // Follow-up probes the policy asks for are run straight away, as the app does.
        while (step is FailoverStep.Probe) {
            val results = mutableListOf<Pair<Int, ProbeResult>>()
            for (i in step.order) {
                val r = answers.getValue(i)
                results += i to r
                if (r is ProbeResult.Healthy) break
            }
            step = f.onRound(list, results, now)
        }
        return step
    }

    @Test
    fun aHealthyServerIsKept() {
        val f = Failover()
        assertEquals(FailoverStep.Probe(listOf(0)), f.tick(three))
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to ok), now))
    }

    @Test
    fun oneFailedProbeIsNotEnough() {
        val f = Failover()
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to down()), now))
        // ...and a healthy one in between starts the count again.
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to ok), now))
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to down()), now))
    }

    @Test
    fun twoInARowTryTheOthersInListOrderSkippingTheOneInUse() {
        val f = Failover()
        f.onRound(three.use(1), listOf(1 to down()), now)
        assertEquals(FailoverStep.Probe(listOf(0, 2)), f.onRound(three.use(1), listOf(1 to down()), now))
    }

    @Test
    fun theFirstHealthyOtherIsSwitchedToAndJournalled() {
        val f = Failover()
        val step = round(f, three, mapOf(0 to down(Reasons.REFUSED), 1 to down(), 2 to ok))
        assertEquals(FailoverStep.Wait, step) // first failure
        val switched = round(f, three, mapOf(0 to down(Reasons.REFUSED), 1 to down(), 2 to ok)) as FailoverStep.SwitchTo
        assertEquals(2, switched.index)
        assertEquals(
            FailoverEvent(now, FailoverEvent.Kind.FAILOVER, ServerRef("", "http://a.local:8881"), ServerRef("", "http://c.local:8881"), Reasons.REFUSED),
            switched.event,
        )
    }

    @Test
    fun theEarliestHealthyWins() {
        val f = Failover()
        round(f, three, mapOf(0 to down(), 1 to ok, 2 to ok))
        val s = round(f, three, mapOf(0 to down(), 1 to ok, 2 to ok)) as FailoverStep.SwitchTo
        assertEquals(1, s.index)
        assertEquals("Bee", s.event.to!!.label)
    }

    @Test
    fun aPageThatWillNotLoadCountsAndAsksForAnotherProbeAtOnce() {
        val f = Failover()
        assertEquals(FailoverStep.Probe(listOf(0)), f.pageFailed(three, Reasons.NAME_NOT_FOUND, now))
        assertEquals(FailoverStep.Probe(listOf(1, 2)), f.onRound(three, listOf(0 to down(Reasons.NAME_NOT_FOUND)), now))
    }

    @Test
    fun aPageFailureFollowedByAHealthyProbeIsForgotten() {
        val f = Failover()
        f.pageFailed(three, Reasons.TIMED_OUT, now)
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to ok), now))
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to down()), now))
    }

    @Test
    fun noneReachableIsAnnouncedOnceThenEveryEntryIsTriedEachTick() {
        val f = Failover()
        val dead = mapOf(0 to down(Reasons.TIMED_OUT), 1 to down(), 2 to down())
        round(f, three, dead)
        val first = round(f, three, dead) as FailoverStep.NoneReachable
        assertEquals(FailoverEvent(now, FailoverEvent.Kind.NONE_REACHABLE, ServerRef("", "http://a.local:8881"), null, Reasons.TIMED_OUT), first.event)
        assertTrue(f.down)
        // The one in use first, then the rest in order.
        assertEquals(FailoverStep.Probe(listOf(0, 1, 2)), f.tick(three))
        assertEquals(FailoverStep.Wait, round(f, three, dead))
        assertEquals(FailoverStep.Wait, round(f, three, dead))
    }

    @Test
    fun recoveringToAnotherServerIsAFailover() {
        val f = Failover()
        val dead = mapOf(0 to down(Reasons.TIMED_OUT), 1 to down(), 2 to down())
        round(f, three, dead)
        round(f, three, dead)
        val s = round(f, three, mapOf(0 to down(), 1 to down(), 2 to ok)) as FailoverStep.SwitchTo
        assertEquals(2, s.index)
        assertEquals(FailoverEvent.Kind.FAILOVER, s.event.kind)
        assertEquals(Reasons.TIMED_OUT, s.event.reason) // why the first one was given up on
        assertFalse(f.down)
    }

    @Test
    fun theServerInUseComingBackIsNotAFailover() {
        val f = Failover()
        val dead = mapOf(0 to down(), 1 to down(), 2 to down())
        round(f, three, dead)
        round(f, three, dead)
        assertEquals(FailoverStep.Recovered, round(f, three, mapOf(0 to ok, 1 to ok, 2 to ok)))
        assertEquals(FailoverStep.Probe(listOf(0)), f.tick(three))
    }

    @Test
    fun noFailBackWhenAnEarlierServerReturns() {
        val f = Failover()
        val inUse = three.use(2)
        // Only the server in use is looked at, so the earlier ones are never even asked.
        assertEquals(FailoverStep.Probe(listOf(2)), f.tick(inUse))
        assertEquals(FailoverStep.Wait, f.onRound(inUse, listOf(0 to ok, 2 to ok), now))
        assertFalse(Failover.FAIL_BACK)
    }

    @Test
    fun failBackIsOneSwitchAway() {
        val f = Failover(failBack = true)
        val inUse = three.use(2)
        assertEquals(FailoverStep.Probe(listOf(0, 1, 2)), f.tick(inUse))
        val s = f.onRound(inUse, listOf(0 to ok), now) as FailoverStep.SwitchTo
        assertEquals(0, s.index)
    }

    @Test
    fun oneServerDownIsNotAnnouncedAsAFailover() {
        val f = Failover()
        val one = ServerList.of("a.local")
        f.onRound(one, listOf(0 to down()), now)
        assertEquals(FailoverStep.NoneReachable(null), f.onRound(one, listOf(0 to down()), now))
        assertEquals(FailoverStep.Recovered, f.onRound(one, listOf(0 to ok), now))
    }

    @Test
    fun pageFailuresWhileDownOrSweepingChangeNothing() {
        val f = Failover()
        f.onRound(three, listOf(0 to down()), now)
        f.onRound(three, listOf(0 to down()), now) // sweeping now
        assertEquals(FailoverStep.Wait, f.pageFailed(three, Reasons.TIMED_OUT, now))
        f.onRound(three, listOf(1 to down(), 2 to down()), now)
        assertTrue(f.down)
        assertEquals(FailoverStep.Wait, f.pageFailed(three, Reasons.TIMED_OUT, now))
    }

    @Test
    fun resetStartsOver() {
        val f = Failover()
        f.onRound(three, listOf(0 to down()), now)
        f.reset()
        assertEquals(FailoverStep.Wait, f.onRound(three, listOf(0 to down()), now))
    }

    @Test
    fun anEmptyListDoesNothing() {
        assertEquals(FailoverStep.Wait, Failover().onRound(ServerList.EMPTY, emptyList(), now))
    }

    @Test
    fun theCadenceIsAsSpecified() {
        assertEquals(15_000L, Failover.INTERVAL_MS)
        assertEquals(2, Failover.FAILURES_TO_DECLARE)
        assertEquals(5_000, ServerProbe.CONNECT_TIMEOUT_MS)
        assertEquals(5_000, ServerProbe.READ_TIMEOUT_MS)
    }

    // --- writes (the share target) ---

    private fun origin(i: Int) = three.entries[i].origin!!

    @Test
    fun aWriteGoesToTheServerInUseWhenItAnswers() {
        val probed = mutableListOf<Origin>()
        val r = WriteTarget.run(three.use(1), { probed += it; ok }) { "wrote to $it" }.getOrThrow()
        assertEquals(1, r.index)
        assertEquals("wrote to ${origin(1)}", r.value)
        assertTrue(r.skipped.isEmpty())
        assertEquals(listOf(origin(1)), probed)
    }

    @Test
    fun aWriteFailsOverInListOrder() {
        val health = mapOf(origin(0) to down(Reasons.REFUSED), origin(1) to down(Reasons.TIMED_OUT), origin(2) to ok)
        val r = WriteTarget.run(three, { health.getValue(it) }) { it }.getOrThrow()
        assertEquals(2, r.index)
        assertEquals(listOf(0 to Reasons.REFUSED, 1 to Reasons.TIMED_OUT), r.skipped)
        assertEquals(listOf(1, 0, 2), WriteTarget.order(three.use(1)))
    }

    @Test
    fun aWriteWithNoAnswerMovesOnButARefusalIsFinal() {
        val noAnswer = WriteTarget.run(three, { ok }) { o ->
            if (o == origin(0)) throw java.net.SocketTimeoutException("read timed out") else "ok"
        }.getOrThrow()
        assertEquals(1, noAnswer.index)
        assertEquals(listOf(0 to Reasons.TIMED_OUT), noAnswer.skipped)

        var writes = 0
        val refused = WriteTarget.run(three, { ok }) { writes++; throw CaptureError("The server answered 500.") }
        assertTrue(refused.exceptionOrNull() is CaptureError)
        assertEquals(1, writes)
    }

    @Test
    fun aWriteNoServerTakesIsReportedNotDropped() {
        val r = WriteTarget.run(three, { down(Reasons.NAME_NOT_FOUND) }) { error("must not write") }
        val e = r.exceptionOrNull() as WriteTarget.NoneReachable
        assertEquals(listOf(0, 1, 2), e.skipped.map { it.first })
        assertTrue(WriteTarget.run(ServerList.EMPTY, { ok }) { 1 }.exceptionOrNull() is WriteTarget.NoneReachable)
        assertNull(WriteTarget.order(ServerList.EMPTY).firstOrNull())
    }
}
