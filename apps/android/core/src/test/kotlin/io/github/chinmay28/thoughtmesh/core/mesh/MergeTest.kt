package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** server/internal/merge/merge_test.go, case for case. */
class MergeTest {
    private fun m(base: String, mine: String, theirs: String, hasBase: Boolean = true) = Merge.merge(base, mine, theirs, hasBase)

    @Test
    fun identicalSides() {
        val r = m("a\n", "b\n", "b\n")
        assertEquals("b\n", r.text)
        assertTrue(r.clean)
    }

    @Test
    fun oneSideUnchanged() {
        val base = "one\ntwo\n"
        assertEquals(Merge.Result("one\ntwo\nthree\n", 0), m(base, base, "one\ntwo\nthree\n"))
        assertEquals(Merge.Result("zero\none\ntwo\n", 0), m(base, "zero\none\ntwo\n", base))
    }

    @Test
    fun disjointEditsCombine() {
        val r = m("title\n\nbody\n\nfooter\n", "title (mine)\n\nbody\n\nfooter\n", "title\n\nbody\n\nfooter (theirs)\n")
        assertEquals(Merge.Result("title (mine)\n\nbody\n\nfooter (theirs)\n", 0), r)
    }

    @Test
    fun adjacentLinesEditedByDifferentSides() {
        val r = m("line one\nline two\n", "line one edited here\nline two\n", "line one\nline two edited there\n")
        assertEquals(Merge.Result("line one edited here\nline two edited there\n", 0), r)
    }

    @Test
    fun sameLineEditedByBothSidesConflicts() {
        val r = m("one\ntwo\n", "one mine\ntwo\n", "one theirs\ntwo\n")
        assertEquals(1, r.conflicts)
        assertTrue(r.text.endsWith("two\n"))
    }

    @Test
    fun deletionOnOneSide() {
        assertEquals(Merge.Result("a\nc\nd\n", 0), m("a\nb\nc\n", "a\nc\n", "a\nb\nc\nd\n"))
    }

    @Test
    fun bothAddDifferentLinesAtTheEnd() {
        assertEquals(Merge.Result("a\n<<<<<<< mine\nmine\n=======\ntheirs\n>>>>>>> theirs\n", 1), m("a\n", "a\nmine\n", "a\ntheirs\n"))
    }

    @Test
    fun overlappingButSeparableEdits() {
        assertEquals(Merge.Result("1\n2 mine\n3\n4 theirs\n5\n", 0), m("1\n2\n3\n4\n5\n", "1\n2 mine\n3\n4\n5\n", "1\n2\n3\n4 theirs\n5\n"))
    }

    @Test
    fun withoutBaseKeepsSharedEnds() {
        val r = m("", "head\nmine\ntail\n", "head\ntheirs\ntail\n", hasBase = false)
        assertEquals(1, r.conflicts)
        assertTrue(r.text, r.text.startsWith("head\n<<<<<<< mine\n") && r.text.endsWith(">>>>>>> theirs\ntail\n"))
    }

    @Test
    fun withoutBaseOneSideEmpty() {
        assertEquals(Merge.Result("theirs\n", 0), m("", "", "theirs\n", hasBase = false))
    }

    @Test
    fun hasConflictMarkers() {
        assertFalse(Merge.hasConflictMarkers("no markers here\n"))
        assertTrue(Merge.hasConflictMarkers(m("a\n", "a\nmine\n", "a\ntheirs\n").text))
    }

    @Test
    fun preservesTrailingNewline() {
        assertTrue(m("a\n", "a\nmine\n", "a\ntheirs\n").text.endsWith("\n"))
        assertFalse(m("a", "a\nmine", "a\ntheirs").text.endsWith("\n"))
    }
}
