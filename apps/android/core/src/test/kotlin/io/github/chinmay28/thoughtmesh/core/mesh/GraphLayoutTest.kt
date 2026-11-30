package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** apps/web/src/lib/graph.test.ts, case for case. */
class GraphLayoutTest {
    private fun note(id: String, linksIn: Int = 0, linksOut: Int = 0, missing: Boolean = false) =
        GraphNode(id, id.removeSuffix(".md"), missing, linksIn, linksOut)

    private fun edge(from: String, to: String) = GraphEdge(from, to)

    private val nodes = listOf(note("a.md", 1, 1), note("lonely.md"), note("hub.md", 1, 2), note("b.md", 1, 0), note("x.md", 0, 1), note("y.md", 1, 0))
    private val edges = listOf(edge("hub.md", "a.md"), edge("a.md", "hub.md"), edge("hub.md", "b.md"), edge("x.md", "y.md"))

    @Test
    fun splitsTheGraphIntoClustersBiggestFirst() {
        val comps = GraphLayout.components(nodes, edges)
        assertEquals(listOf(listOf("a.md", "b.md", "hub.md"), listOf("x.md", "y.md"), listOf("lonely.md")), comps.map { c -> c.nodes.map { it.id }.sorted() })
        assertEquals(3, comps[0].edges.size)
        assertEquals(listOf(edge("x.md", "y.md")), comps[1].edges)
        assertEquals(emptyList<GraphEdge>(), comps[2].edges)
        assertEquals(listOf("hub", "x", "lonely"), comps.map { it.label })
    }

    @Test
    fun countsOnlyNotesThatExistButAGhostHubMayNameTheCluster() {
        val comps = GraphLayout.components(
            listOf(note("one.md", 0, 1), note("two.md", 0, 1), note("missing:ghost", 2, 0, true)),
            listOf(edge("one.md", "missing:ghost"), edge("two.md", "missing:ghost")),
        )
        assertEquals(1, comps.size)
        assertEquals(2, comps[0].noteCount)
        assertEquals("missing:ghost", comps[0].label)
        assertEquals(emptyList<GraphLayout.Component>(), GraphLayout.components(emptyList(), emptyList()))
    }

    @Test
    fun placesEveryNodeDeterministicallyAndPacksClustersApart() {
        val comps = GraphLayout.components(nodes, edges)
        val placed = GraphLayout.layout(comps)
        assertEquals(nodes.size, placed.size)
        for (p in placed) assertTrue(p.x.isFinite() && p.y.isFinite() && p.r > 0)
        assertEquals(placed, GraphLayout.layout(comps))
        val by = placed.associateBy { it.id }
        val boxes = comps.map { c ->
            val m = c.nodes.map { by.getValue(it.id) }
            doubleArrayOf(m.minOf { it.x - it.r }, m.maxOf { it.x + it.r }, m.minOf { it.y - it.r }, m.maxOf { it.y + it.r })
        }
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val a = boxes[i]
            val b = boxes[j]
            assertTrue(a[1] <= b[0] || b[1] <= a[0] || a[3] <= b[2] || b[3] <= a[2])
        }
    }

    @Test
    fun aLoneClusterIsNormalisedToTheOrigin() {
        val alone = GraphLayout.layout(listOf(GraphLayout.components(nodes, edges)[0]))
        assertEquals(3, alone.size)
        for (p in alone) assertTrue(p.x - p.r >= -1e-6 && p.y - p.r >= -1e-6)
        assertEquals(emptyList<GraphLayout.Placed>(), GraphLayout.layout(emptyList()))
    }
}
