package app.mindspen.android.ui.editor

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Dotknięcie za ostatnią literą linii stawia kursor na jej końcu, a nie na początku następnej (prawdziwy układ tekstu). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 34, 36])
class LineEndTest {
    private val width = 1000

    /** Linie tak, jak pokazuje je pole ciągłego tekstu: każda to akapit zakończony spacją [LINE_END]. */
    private fun layout(vararg lines: String): TextLayoutResult {
        val text = AnnotatedString.Builder(lines.joinToString(LINE_END_CHAR)).apply {
            var start = 0
            lines.forEachIndexed { i, line ->
                val end = start + line.length
                val last = i == lines.lastIndex
                addStyle(ParagraphStyle(lineHeight = 24.sp), start, if (last) end else end + 1)
                if (!last) addStyle(LINE_END, end, end + 1)
                start = end + 1
            }
        }.toAnnotatedString()
        val resolver = createFontFamilyResolver(ApplicationProvider.getApplicationContext<Context>())
        return TextMeasurer(resolver, Density(2f), LayoutDirection.Ltr)
            .measure(text, TextStyle(fontSize = 16.sp), constraints = Constraints(minWidth = width, maxWidth = width))
    }

    private fun TextLayoutResult.tap(x: Float, line: Int) =
        getOffsetForPosition(Offset(x, (getLineTop(line) + getLineBottom(line)) / 2))

    @Test
    fun tapBehindLastLetterStaysInLine() {
        val l = layout("abc", "def", "ghi")
        assertEquals(3, l.lineCount)
        for (x in listOf(l.getHorizontalPosition(3, true), 100f, 500f, width - 1f)) {
            assertEquals(3, l.tap(x, 0))
            assertEquals(7, l.tap(x, 1))
            assertEquals(11, l.tap(x, 2))
        }
        assertEquals(4, l.tap(0f, 1)) // początek linii działa jak dotąd
    }

    @Test
    fun tapOnEmptyLineStaysInIt() {
        val l = layout("abc", "", "def")
        assertEquals(3, l.lineCount)
        assertEquals(4, l.tap(0f, 1))
        assertEquals(4, l.tap(600f, 1))
    }

    @Test
    fun wideSpaceDoesNotWrapFullLine() {
        val long = "słowo ".repeat(40).trim()
        val alone = layout(long).lineCount
        val l = layout(long, "x")
        assertEquals(alone + 1, l.lineCount)
        assertEquals(long.length, l.tap(width - 1f, alone - 1))
    }
}
