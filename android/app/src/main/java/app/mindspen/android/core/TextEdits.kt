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

/** Formatowanie zaznaczenia (te same zasady co marks.ts w wersji webowej i api/README.md, rozdział 4). */
object MarkOps {
    /** Formatowanie z wartością i dozwolone wartości. */
    val VALUES = mapOf(
        "color" to listOf("red", "orange", "yellow", "green", "blue", "purple", "gray"),
        "font" to listOf("serif", "mono", "hand"),
        "size" to listOf("small", "large", "huge"),
    )

    private fun sameKind(a: Mark, b: Mark) = a.type == b.type && a.href == b.href && a.value == b.value

    /** Bez pustych zakresów, stykające się zakresy tego samego rodzaju scalone, posortowane po (start, end, type). */
    fun normalize(marks: List<Mark>): List<Mark> {
        val sorted = marks.filter { it.end > it.start }
            .map {
                when {
                    it.type == "link" -> it.copy(value = null)
                    it.type in VALUES -> it.copy(href = null)
                    else -> it.copy(href = null, value = null)
                }
            }
            .sortedWith(compareBy<Mark>({ it.start }, { it.end }, { it.type }))
        val out = mutableListOf<Mark>()
        for (m in sorted) {
            val i = out.indexOfLast { sameKind(it, m) && it.end >= m.start }
            if (i >= 0) out[i] = out[i].copy(end = maxOf(out[i].end, m.end)) else out += m
        }
        return out.sortedWith(compareBy<Mark>({ it.start }, { it.end }, { it.type }))
    }

    /** Czy cały zakres [start, end) ma dane formatowanie. */
    fun has(marks: List<Mark>, type: String, start: Int, end: Int): Boolean {
        if (end <= start) return false
        var pos = start
        for (m in normalize(marks.filter { it.type == type })) {
            if (m.start <= pos && m.end > pos) pos = m.end
            if (pos >= end) return true
        }
        return false
    }

    /** Włącza formatowanie na zakresie albo je zdejmuje, gdy cały zakres już je ma. */
    fun toggle(marks: List<Mark>, type: String, start: Int, end: Int): List<Mark> {
        if (end <= start) return marks
        if (!has(marks, type, start, end)) return normalize(marks + Mark(type, start, end))
        return normalize(cut(marks, type, start, end))
    }

    /** Link na zakresie albo jego usunięcie ([href] = null). */
    fun setLink(marks: List<Mark>, start: Int, end: Int, href: String?): List<Mark> {
        if (end <= start) return marks
        val rest = cut(marks, "link", start, end)
        return normalize(if (href != null) rest + Mark("link", start, end, href) else rest)
    }

    /** Kolor / czcionka / rozmiar na zakresie; [value] = null — domyślny. */
    fun setValue(marks: List<Mark>, type: String, start: Int, end: Int, value: String?): List<Mark> {
        if (end <= start) return marks
        val rest = cut(marks, type, start, end)
        return normalize(if (value != null) rest + Mark(type, start, end, value = value) else rest)
    }

    /** Wartość danego rodzaju na całym zakresie albo null. */
    fun valueOn(marks: List<Mark>, type: String, start: Int, end: Int): String? =
        marks.firstOrNull { it.type == type && it.start <= start && it.end >= maxOf(end, start + 1) }?.value

    fun linkAt(marks: List<Mark>, pos: Int): Mark? = marks.firstOrNull { it.type == "link" && it.start <= pos && it.end >= pos }

    private fun cut(marks: List<Mark>, type: String, start: Int, end: Int): List<Mark> = buildList {
        for (m in marks) {
            if (m.type != type || m.end <= start || m.start >= end) {
                add(m)
                continue
            }
            if (m.start < start) add(m.copy(end = start))
            if (m.end > end) add(m.copy(start = end))
        }
    }
}
