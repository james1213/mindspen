package app.mindspen.android.core

import app.mindspen.android.data.Mark
import org.junit.Assert.assertEquals
import org.junit.Test

class RunEditTest {
    private val lens = listOf(5, 0, 3) // "Mleko", "", "Ser"

    @Test
    fun locateMapsJoinedPositionsToLines() {
        assertEquals(0 to 0, RunEdit.locate(lens, 0))
        assertEquals(0 to 5, RunEdit.locate(lens, 5))
        assertEquals(1 to 0, RunEdit.locate(lens, 6))
        assertEquals(2 to 0, RunEdit.locate(lens, 7))
        assertEquals(2 to 3, RunEdit.locate(lens, 10))
        assertEquals(7, RunEdit.lineStart(lens, 2))
    }

    @Test
    fun enterInsideBoldSplitsLineAndMark() {
        val lines = listOf(RunLine("Mleko", listOf(Mark("bold", 0, 5))))
        val out = RunEdit.replace(lines, 0, 2, 0, 2, "\n")
        assertEquals(listOf(RunLine("Ml", listOf(Mark("bold", 0, 2))), RunLine("eko", listOf(Mark("bold", 0, 3)))), out)
    }

    @Test
    fun deletingAcrossLinesJoinsHeadAndTailWithTheirMarks() {
        val lines = listOf(
            RunLine("Pierwsza", listOf(Mark("italic", 0, 3))),
            RunLine("Druga", emptyList()),
            RunLine("Trzecia", listOf(Mark("bold", 4, 7))),
        )
        val out = RunEdit.replace(lines, 0, 3, 2, 4, "")
        assertEquals(listOf(RunLine("Piecia", listOf(Mark("italic", 0, 3), Mark("bold", 3, 6)))), out)
    }

    @Test
    fun pastingSeveralLinesCreatesLines() {
        val out = RunEdit.replace(listOf(RunLine("ab", emptyList())), 0, 1, 0, 1, "1\n2\n3")
        assertEquals(listOf("a1", "2", "3b"), out.map { it.text })
    }
}
