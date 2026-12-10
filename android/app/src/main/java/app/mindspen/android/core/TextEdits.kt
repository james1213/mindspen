package app.mindspen.android.core

import app.mindspen.android.data.Mark

/** Przesuwa zakresy formatowania po edycji tekstu (indeksy UTF-16, zakres [start, end)). */
object TextEdits {
    fun adjustMarks(old: String, new: String, marks: List<Mark>): List<Mark> {
        if (marks.isEmpty() || old == new) return marks
        var prefix = 0
        val maxPrefix = minOf(old.length, new.length)
        while (prefix < maxPrefix && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < old.length - prefix && suffix < new.length - prefix &&
            old[old.length - 1 - suffix] == new[new.length - 1 - suffix]
        ) suffix++
        val oldChangeEnd = old.length - suffix
        val delta = new.length - old.length
        val inserted = new.length - suffix - prefix
        // Tekst wpisany tuż przed zakresem go przesuwa, wpisany tuż za nim — nie rozszerza go.
        fun mapStart(pos: Int): Int = when {
            pos < prefix -> pos
            pos >= oldChangeEnd -> pos + delta
            else -> prefix + inserted
        }
        fun mapEnd(pos: Int): Int = when {
            pos <= prefix -> pos
            pos >= oldChangeEnd -> pos + delta
            else -> prefix
        }
        return marks.map { it.copy(start = mapStart(it.start), end = mapEnd(it.end)) }
            .filter { it.end > it.start && it.start >= 0 && it.end <= new.length }
    }

    /** Dzieli formatowanie przy podziale bloku w miejscu [at]: część przed i część po (od zera). */
    fun splitMarks(marks: List<Mark>, at: Int): Pair<List<Mark>, List<Mark>> {
        val before = marks.mapNotNull { m -> if (m.start >= at) null else m.copy(end = minOf(m.end, at)) }
        val after = marks.mapNotNull { m -> if (m.end <= at) null else m.copy(start = maxOf(m.start, at) - at, end = m.end - at) }
        return before.filter { it.end > it.start } to after.filter { it.end > it.start }
    }
}
