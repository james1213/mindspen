package app.mindspen.android.core

import app.mindspen.android.data.Mark

/** Linia ciągłego tekstu: tekst i jego formatowanie (indeksy od początku linii). */
data class RunLine(val text: String, val marks: List<Mark>)

/**
 * Ciągły tekst: kilka linii (bloków) pokazanych w jednym polu, połączonych znakiem nowej linii.
 * Tu zamieniamy zmianę w tym polu na nowe linie — bez Compose, żeby dało się to łatwo testować.
 */
object RunEdit {
    /** Pozycja w połączonym tekście → (numer linii, pozycja w tej linii). */
    fun locate(lengths: List<Int>, pos: Int): Pair<Int, Int> {
        var start = 0
        for ((i, len) in lengths.withIndex()) {
            if (pos <= start + len) return i to (pos - start).coerceAtLeast(0)
            start += len + 1
        }
        val last = lengths.lastIndex.coerceAtLeast(0)
        return last to (lengths.getOrNull(last) ?: 0)
    }

    /** Początek linii [index] w połączonym tekście. */
    fun lineStart(lengths: List<Int>, index: Int): Int {
        var start = 0
        for (i in 0 until index.coerceAtMost(lengths.size)) start += lengths[i] + 1
        return start
    }

    /**
     * Zamienia tekst od (linia [i], pozycja [a]) do (linia [j], pozycja [b]) na [inserted]. Zwraca linie, które
     * zastępują linie i..j (może ich być więcej — wpisany Enter — albo mniej — usunięty koniec linii).
     */
    fun replace(lines: List<RunLine>, i: Int, a: Int, j: Int, b: Int, inserted: String): List<RunLine> {
        val old = lines.subList(i, j + 1)
        val oldText = old.joinToString("\n") { it.text }
        val oldMarks = buildList {
            var offset = 0
            for (line in old) {
                line.marks.forEach { add(it.copy(start = it.start + offset, end = it.end + offset)) }
                offset += line.text.length + 1
            }
        }
        val newText = old.first().text.substring(0, a) + inserted + old.last().text.substring(b)
        var rest = TextEdits.adjustMarks(oldText, newText, oldMarks)
        return newText.split('\n').map { text ->
            val (mine, after) = TextEdits.splitMarks(rest, text.length)
            rest = TextEdits.splitMarks(after, 1).second
            RunLine(text, MarkOps.normalize(mine))
        }
    }
}
