package io.github.chinmay28.thoughtmesh.core.sync

import io.github.chinmay28.thoughtmesh.core.sync.Plan.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** TestPlanDecisions and TestContentHashMatchesDropboxDefinition, row for row. */
class PlanTest {
    private fun base(h: String) = FileState(h, "", 0, 0)

    @Test
    fun decisions() {
        val cases = listOf(
            Triple("in step", Triple("a", "a", base("a")), Kind.NOTHING),
            Triple("converged independently", Triple("a", "a", null), Kind.NOTHING),
            Triple("edited here", Triple("b", "a", base("a")), Kind.PUSH),
            Triple("edited there", Triple("a", "b", base("a")), Kind.PULL),
            Triple("new here", Triple("a", "", null), Kind.PUSH),
            Triple("new there", Triple("", "a", null), Kind.PULL),
            Triple("deleted here", Triple("", "a", base("a")), Kind.DELETE_REMOTE),
            Triple("deleted there", Triple("a", "", base("a")), Kind.DELETE_LOCAL),
            Triple("gone from both", Triple("", "", base("a")), Kind.NOTHING),
            Triple("both edited", Triple("b", "c", base("a")), Kind.CONFLICT),
            Triple("deleted here, edited there", Triple("", "b", base("a")), Kind.CONFLICT),
            Triple("edited here, deleted there", Triple("b", "", base("a")), Kind.CONFLICT),
            Triple("added on both sides, differently", Triple("a", "b", null), Kind.CONFLICT),
        )
        for ((name, input, want) in cases) assertEquals(name, want, Plan.decide(input.first, input.second, input.third))
    }

    @Test
    fun theComparisonCoversContestedPathsGoneFromBothSides() {
        val st = SyncState(conflicts = mapOf("x.md" to Conflict("x.md")))
        val plan = Plan.build(emptyMap(), emptyMap(), st)
        assertEquals(listOf("x.md" to Kind.NOTHING), plan.map { it.rel to it.kind })
    }

    @Test
    fun contentHashIsDropboxs() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ContentHash.of(ByteArray(0)))
        assertEquals(ContentHash.of("a note\n".toByteArray()), ContentHash.of("a note\n".toByteArray()))
        assertNotEquals(ContentHash.of("a".toByteArray()), ContentHash.of("b".toByteArray()))
        // One block: SHA-256 of the block's SHA-256.
        val inner = java.security.MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        val outer = java.security.MessageDigest.getInstance("SHA-256").digest(inner).joinToString("") { "%02x".format(it) }
        assertEquals(outer, ContentHash.of("abc".toByteArray()))
    }
}
