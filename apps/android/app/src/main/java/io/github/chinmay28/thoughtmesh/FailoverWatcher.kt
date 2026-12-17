package io.github.chinmay28.thoughtmesh

import android.os.Handler
import android.os.Looper
import io.github.chinmay28.thoughtmesh.core.Failover
import io.github.chinmay28.thoughtmesh.core.FailoverStep
import io.github.chinmay28.thoughtmesh.core.ProbeResult
import io.github.chinmay28.thoughtmesh.core.ServerList
import io.github.chinmay28.thoughtmesh.core.ServerProbe
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The timer and the probes behind failover; every decision is core/Failover's.
 *
 * Runs only between [start] and [stop] — MainActivity's onStart/onStop, in
 * "Connect to a server" mode — so nothing is probed in the background or on
 * the phone's own server. Probes run one round at a time on a worker thread;
 * what they find is handed back on the main thread, and only if nothing
 * ([reset], [stop]) happened meanwhile. Whatever is not a probe goes to [onStep].
 */
class FailoverWatcher(
    private val servers: () -> ServerList,
    private val onStep: (FailoverStep) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val policy = Failover()
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "thoughtmesh-failover").apply { isDaemon = true } }
    private var running = false
    private var busy = false
    private var generation = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            probe(policy.tick(servers()))
            handler.postDelayed(this, Failover.INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        handler.postDelayed(tick, Failover.INTERVAL_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        generation++
        busy = false
    }

    /** The list or the server in use changed outside failover: count from zero. */
    fun reset() {
        policy.reset()
        generation++
        busy = false
    }

    /** Retry: look now rather than at the next tick. */
    fun probeNow() {
        if (!running) return
        handler.removeCallbacks(tick)
        tick.run()
    }

    /** The page failed to load in a way that may mean the server is gone. */
    fun pageFailed(reason: String) {
        if (!running) return
        dispatch(policy.pageFailed(servers(), reason, System.currentTimeMillis()))
    }

    fun close() {
        stop()
        worker.shutdownNow()
    }

    private fun dispatch(step: FailoverStep) {
        if (step is FailoverStep.Probe) probe(step) else onStep(step)
    }

    private fun probe(step: FailoverStep.Probe) {
        if (busy) return
        val list = servers()
        if (list.isEmpty()) return
        busy = true
        val gen = generation
        worker.execute {
            val results = mutableListOf<Pair<Int, ProbeResult>>()
            for (i in step.order) {
                val origin = list.entries.getOrNull(i)?.origin ?: continue
                val r = ServerProbe.check(origin)
                results += i to r
                if (r is ProbeResult.Healthy) break
            }
            handler.post {
                if (gen != generation || !running) return@post
                busy = false
                dispatch(policy.onRound(list, results, System.currentTimeMillis()))
            }
        }
    }
}
