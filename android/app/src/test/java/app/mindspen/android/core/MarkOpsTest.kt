package app.mindspen.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.mindspen.android.data.Mark

/** Formatowanie zaznaczenia — te same przypadki co core.test.ts w wersji webowej. */
class MarkOpsTest {
    private fun bold(start: Int, end: Int) = Mark("bold", start, end)

    @Test
    fun toggleOnAndOffSelection() {
        val on = MarkOps.toggle(emptyList(), "bold", 1, 4)
        assertEquals(listOf(bold(1, 4)), on)
        assertEquals(listOf(bold(1, 2), bold(3, 4)), MarkOps.toggle(on, "bold", 2, 3))
        assertEquals(listOf(bold(0, 5)), MarkOps.toggle(listOf(bold(0, 2)), "bold", 0, 5))
    }

    @Test
    fun normalizeMergesTouchingRangesAndDropsEmpty() {
        assertEquals(listOf(bold(0, 5)), MarkOps.normalize(listOf(bold(3, 5), bold(0, 3), Mark("italic", 1, 1))))
    }

    @Test
    fun hasChecksWholeRange() {
        assertTrue(MarkOps.has(listOf(bold(0, 3), bold(3, 6)), "bold", 1, 5))
        assertFalse(MarkOps.has(listOf(bold(0, 2)), "bold", 1, 5))
    }

    @Test
    fun colorReplacesValueOnRangeAndCanBeRemoved() {
        val red = MarkOps.setValue(emptyList(), "color", 0, 5, "red")
        val blue = MarkOps.setValue(red, "color", 2, 4, "blue")
        assertEquals(listOf(Mark("color", 0, 2, value = "red"), Mark("color", 2, 4, value = "blue"), Mark("color", 4, 5, value = "red")), blue)
        assertEquals("blue", MarkOps.valueOn(blue, "color", 2, 4))
        assertTrue(MarkOps.setValue(blue, "color", 0, 5, null).isEmpty())
        assertEquals(listOf(Mark("size", 0, 4, value = "large")),
            MarkOps.normalize(listOf(Mark("size", 0, 2, value = "large"), Mark("size", 2, 4, value = "large"))))
    }

    @Test
    fun linkSetChangeAndRemove() {
        val withLink = MarkOps.setLink(listOf(bold(0, 3)), 0, 5, "https://example.com")
        assertEquals("https://example.com", MarkOps.linkAt(withLink, 2)?.href)
        val changed = MarkOps.setLink(withLink, 0, 5, "https://mindspen.com")
        assertEquals(listOf(bold(0, 3), Mark("link", 0, 5, "https://mindspen.com")), changed)
        assertNull(MarkOps.linkAt(MarkOps.setLink(changed, 0, 5, null), 2))
    }
}
