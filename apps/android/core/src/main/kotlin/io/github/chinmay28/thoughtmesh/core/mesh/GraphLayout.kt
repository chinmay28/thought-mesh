package io.github.chinmay28.thoughtmesh.core.mesh

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The graph page's layout, ported from apps/web/src/lib/graph.ts: the vault
 * split into its linked clusters, each laid out by Fruchterman–Reingold run to
 * completion (deterministic: the same vault draws the same map), then
 * shelf-packed side by side so no cluster shrinks to dust.
 */
object GraphLayout {
    data class Component(val nodes: List<GraphNode>, val edges: List<GraphEdge>, val label: String, val noteCount: Int)

    data class Placed(val node: GraphNode, val x: Double, val y: Double, val r: Double) {
        val id: String get() = node.id
    }

    private fun degree(n: GraphNode) = n.linksIn + n.linksOut

    /** Clusters, biggest first; inside each, input order is kept. */
    fun components(nodes: List<GraphNode>, edges: List<GraphEdge>): List<Component> {
        val adj = HashMap<String, MutableList<String>>()
        for (n in nodes) adj[n.id] = ArrayList()
        for (e in edges) {
            adj[e.from]?.add(e.to)
            adj[e.to]?.add(e.from)
        }
        val of = HashMap<String, Int>()
        var count = 0
        for (start in nodes) {
            if (start.id in of) continue
            val c = count++
            val queue = ArrayDeque(listOf(start.id))
            of[start.id] = c
            while (queue.isNotEmpty()) {
                val id = queue.removeLast()
                for (next in adj[id].orEmpty()) {
                    if (next !in of) {
                        of[next] = c
                        queue.addLast(next)
                    }
                }
            }
        }
        val gNodes = List(count) { ArrayList<GraphNode>() }
        val gEdges = List(count) { ArrayList<GraphEdge>() }
        for (n in nodes) gNodes[of.getValue(n.id)] += n
        for (e in edges) (of[e.from] ?: of[e.to])?.let { gEdges[it] += e }
        return (0 until count).map { c ->
            val hub = gNodes[c].sortedWith(
                compareByDescending<GraphNode> { degree(it) }.thenBy { if (it.missing) 1 else 0 }.thenBy { it.name },
            ).first()
            Component(gNodes[c], gEdges[c], hub.name, gNodes[c].count { !it.missing })
        }.sortedWith(
            compareByDescending<Component> { it.noteCount }.thenByDescending { it.nodes.size }.thenBy { it.label },
        )
    }

    private fun layoutOne(nodes: List<GraphNode>, edges: List<GraphEdge>): MutableList<DoubleArray> {
        val n = nodes.size
        if (n == 0) return ArrayList()
        val size = max(140.0, sqrt(n.toDouble()) * 120)
        // [x, y, r]
        val p = MutableList(n) { i ->
            val angle = 2 * PI * i / n
            val radius = size / 3 * if (i % 2 == 0) 1.0 else 0.55
            doubleArrayOf(size / 2 + radius * cos(angle), size / 2 + radius * sin(angle), 7 + min(14.0, sqrt(degree(nodes[i]).toDouble()) * 3))
        }
        val index = nodes.withIndex().associate { (i, node) -> node.id to i }
        val k = size / sqrt(n.toDouble()) / 1.4
        val iterations = 250
        for (it in 0 until iterations) {
            val temp = size / 10 * (1 - it.toDouble() / iterations)
            val dx = DoubleArray(n)
            val dy = DoubleArray(n)
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    var vx = p[i][0] - p[j][0]
                    var vy = p[i][1] - p[j][1]
                    var d2 = vx * vx + vy * vy
                    if (d2 < 0.01) {
                        vx = (i - j) * 0.1
                        vy = 0.1
                        d2 = vx * vx + vy * vy
                    }
                    val d = sqrt(d2)
                    val f = k * k / d
                    dx[i] += vx / d * f; dy[i] += vy / d * f
                    dx[j] -= vx / d * f; dy[j] -= vy / d * f
                }
            }
            for (e in edges) {
                val i = index[e.from] ?: continue
                val j = index[e.to] ?: continue
                val vx = p[i][0] - p[j][0]
                val vy = p[i][1] - p[j][1]
                val d = max(0.1, sqrt(vx * vx + vy * vy))
                val f = d * d / k
                dx[i] -= vx / d * f; dy[i] -= vy / d * f
                dx[j] += vx / d * f; dy[j] += vy / d * f
            }
            for (i in 0 until n) {
                val d = max(0.1, sqrt(dx[i] * dx[i] + dy[i] * dy[i]))
                p[i][0] += dx[i] / d * min(d, temp)
                p[i][1] += dy[i] / d * min(d, temp)
            }
        }
        return p
    }

    private const val LABEL_ROOM = 22.0
    private const val GAP = 48.0

    /** Every component laid out and packed into rows; coordinates start at 0. */
    fun layout(components: List<Component>): List<Placed> {
        class Box(val nodes: List<GraphNode>, val p: List<DoubleArray>, val minX: Double, val minY: Double, val w: Double, val h: Double)
        val boxes = components.map { it.nodes to layoutOne(it.nodes, it.edges) }.filter { it.second.isNotEmpty() }.map { (nodes, p) ->
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (q in p) {
                minX = min(minX, q[0] - q[2]); minY = min(minY, q[1] - q[2])
                maxX = max(maxX, q[0] + q[2]); maxY = max(maxY, q[1] + q[2] + LABEL_ROOM)
            }
            Box(nodes, p, minX, minY, maxX - minX, maxY - minY)
        }
        if (boxes.isEmpty()) return emptyList()
        val area = boxes.sumOf { (it.w + GAP) * (it.h + GAP) }
        val target = max(boxes.maxOf { it.w }, sqrt(area * 1.6))
        val out = ArrayList<Placed>()
        var x = 0.0
        var y = 0.0
        var rowH = 0.0
        for (b in boxes) {
            if (x > 0 && x + b.w > target) {
                x = 0.0
                y += rowH + GAP
                rowH = 0.0
            }
            b.p.forEachIndexed { i, q -> out += Placed(b.nodes[i], q[0] - b.minX + x, q[1] - b.minY + y, q[2]) }
            x += b.w + GAP
            rowH = max(rowH, b.h)
        }
        return out
    }
}
