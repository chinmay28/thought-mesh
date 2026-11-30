package io.github.chinmay28.thoughtmesh.core.mesh

/**
 * The third answer to a conflict — keep mine, take theirs, or merge — ported
 * line for line from server/internal/merge, so a note merged on the phone
 * comes out exactly as the server would merge it.
 *
 * A line-level diff3 against the version both sides started from: edits to
 * different regions combine silently; a region both sides rewrote comes back
 * between the usual markers, for the person who wrote both halves to settle:
 *
 *     <<<<<<< mine
 *     =======
 *     >>>>>>> theirs
 *
 * With no base (`hasBase = false`) it keeps the shared first and last lines
 * and marks the middle — nothing can tell an addition from a deletion there.
 */
object Merge {
    const val LABEL_MINE = "mine"
    const val LABEL_THEIRS = "theirs"

    data class Result(val text: String, val conflicts: Int) {
        val clean: Boolean get() = conflicts == 0
    }

    fun merge(base: String, mine: String, theirs: String, hasBase: Boolean): Result {
        if (mine == theirs) return Result(mine, 0)
        if (hasBase) {
            if (base == mine) return Result(theirs, 0)
            if (base == theirs) return Result(mine, 0)
        }
        val (merged, conflicts) = if (hasBase) {
            mergeLines(lines(base), lines(mine), lines(theirs))
        } else {
            mergeWithoutBase(lines(mine), lines(theirs))
        }
        var text = merged.joinToString("\n")
        if (mine.endsWith("\n") || theirs.endsWith("\n")) text += "\n"
        return Result(text, conflicts)
    }

    /** Whether text still carries an unresolved hunk. */
    fun hasConflictMarkers(text: String): Boolean =
        text.split('\n').any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") }

    private fun lines(s: String): List<String> {
        if (s.isEmpty()) return emptyList()
        val t = s.removeSuffix("\n")
        if (t.isEmpty()) return listOf("")
        return t.split('\n')
    }

    private class Change(val start: Int, val end: Int, val lines: List<String>)

    private fun mergeLines(base: List<String>, mine: List<String>, theirs: List<String>): Pair<List<String>, Int> {
        val ours = changes(base, mine)
        val their = changes(base, theirs)
        val out = ArrayList<String>()
        var conflicts = 0
        var pos = 0
        var i = 0
        var j = 0
        while (i < ours.size || j < their.size) {
            val startI = i
            val startJ = j
            var from: Int
            var to: Int
            if (j >= their.size || (i < ours.size && ours[i].start <= their[j].start)) {
                from = ours[i].start; to = ours[i].end; i++
            } else {
                from = their[j].start; to = their[j].end; j++
            }
            while (true) {
                var grew = false
                if (i < ours.size && overlaps(from, to, ours[i].start, ours[i].end)) {
                    if (ours[i].end > to) to = ours[i].end
                    i++; grew = true
                }
                if (j < their.size && overlaps(from, to, their[j].start, their[j].end)) {
                    if (their[j].end > to) to = their[j].end
                    j++; grew = true
                }
                if (!grew) break
            }
            out += base.subList(pos, from)
            val untouched = base.subList(from, to)
            val mineRegion = apply(base, ours.subList(startI, i), from, to)
            val theirRegion = apply(base, their.subList(startJ, j), from, to)
            when {
                mineRegion == theirRegion -> out += mineRegion
                mineRegion == untouched -> out += theirRegion
                theirRegion == untouched -> out += mineRegion
                else -> {
                    out += hunk(mineRegion, theirRegion)
                    conflicts++
                }
            }
            pos = to
        }
        out += base.subList(pos, base.size)
        return out to conflicts
    }

    private fun changes(base: List<String>, other: List<String>): List<Change> {
        val out = ArrayList<Change>()
        var b = 0
        var o = 0
        for ((mi, mj) in lcs(base, other)) {
            if (mi > b || mj > o) out += Change(b, mi, other.subList(o, mj))
            b = mi + 1
            o = mj + 1
        }
        if (b < base.size || o < other.size) out += Change(b, base.size, other.subList(o, other.size))
        return out
    }

    private fun apply(base: List<String>, group: List<Change>, from: Int, to: Int): List<String> {
        val out = ArrayList<String>()
        var pos = from
        for (c in group) {
            out += base.subList(pos, c.start)
            out += c.lines
            pos = c.end
        }
        out += base.subList(pos, to)
        return out
    }

    private fun overlaps(s1: Int, e1: Int, s2: Int, e2: Int): Boolean = when {
        s1 == e1 && s2 == e2 -> s1 == s2
        s1 == e1 -> s1 > s2 && s1 < e2
        s2 == e2 -> s2 > s1 && s2 < e1
        else -> s1 < e2 && s2 < e1
    }

    private fun mergeWithoutBase(mine: List<String>, theirs: List<String>): Pair<List<String>, Int> {
        var prefix = 0
        while (prefix < mine.size && prefix < theirs.size && mine[prefix] == theirs[prefix]) prefix++
        var suffix = 0
        while (suffix < mine.size - prefix && suffix < theirs.size - prefix &&
            mine[mine.size - 1 - suffix] == theirs[theirs.size - 1 - suffix]
        ) suffix++
        val midMine = mine.subList(prefix, mine.size - suffix)
        val midTheirs = theirs.subList(prefix, theirs.size - suffix)
        val out = ArrayList(mine.subList(0, prefix))
        var conflicts = 0
        when {
            midMine.isEmpty() && midTheirs.isEmpty() -> Unit
            midMine.isEmpty() -> out += midTheirs
            midTheirs.isEmpty() -> out += midMine
            else -> {
                out += hunk(midMine, midTheirs)
                conflicts++
            }
        }
        out += mine.subList(mine.size - suffix, mine.size)
        return out to conflicts
    }

    private fun hunk(mine: List<String>, theirs: List<String>): List<String> =
        listOf("<<<<<<< $LABEL_MINE") + mine + "=======" + theirs + ">>>>>>> $LABEL_THEIRS"

    private const val MAX_LCS_CELLS = 4 shl 20

    private fun lcs(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        if (a.isEmpty() || b.isEmpty()) return emptyList()
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val out = ArrayList<Pair<Int, Int>>()
        for (i in 0 until head) out += i to i
        val midA = a.subList(head, a.size - tail)
        val midB = b.subList(head, b.size - tail)
        if (midA.isNotEmpty() && midB.isNotEmpty() && midA.size.toLong() * midB.size <= MAX_LCS_CELLS) {
            for ((i, j) in lcsTable(midA, midB)) out += (i + head) to (j + head)
        }
        for (i in 0 until tail) out += (a.size - tail + i) to (b.size - tail + i)
        return out
    }

    private fun lcsTable(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val cols = b.size + 1
        val t = IntArray((a.size + 1) * cols)
        for (i in a.size - 1 downTo 0) {
            for (j in b.size - 1 downTo 0) {
                t[i * cols + j] = if (a[i] == b[j]) {
                    t[(i + 1) * cols + j + 1] + 1
                } else {
                    maxOf(t[(i + 1) * cols + j], t[i * cols + j + 1])
                }
            }
        }
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> { out += i to j; i++; j++ }
                t[(i + 1) * cols + j] >= t[i * cols + j + 1] -> i++
                else -> j++
            }
        }
        return out
    }
}
