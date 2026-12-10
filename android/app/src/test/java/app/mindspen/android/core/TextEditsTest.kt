package app.mindspen.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import app.mindspen.android.data.Mark
import app.mindspen.android.ui.login.inviteToken

class TextEditsTest {
    private val bold = Mark("bold", 0, 5) // „Kupić”

    @Test
    fun typingAfterMarkDoesNotExtendIt() {
        assertEquals(listOf(bold), TextEdits.adjustMarks("Kupić mleko", "Kupić zimne mleko", listOf(bold)))
    }

    @Test
    fun typingBeforeMarkShiftsIt() {
        assertEquals(listOf(Mark("bold", 4, 9)), TextEdits.adjustMarks("Kupić", "Hej Kupić", listOf(bold)))
    }

    @Test
    fun deletingMarkedTextRemovesMark() {
        assertEquals(emptyList<Mark>(), TextEdits.adjustMarks("Kupić mleko", " mleko", listOf(bold)))
    }

    @Test
    fun splitMarksAtCursor() {
        val (before, after) = TextEdits.splitMarks(listOf(Mark("bold", 2, 8)), 5)
        assertEquals(listOf(Mark("bold", 2, 5)), before)
        assertEquals(listOf(Mark("bold", 0, 3)), after)
    }

    @Test
    fun markdownShortcuts() {
        assertEquals(BlockShortcuts.Match("checkbox", null, "mleko"), BlockShortcuts.detect("[] mleko"))
        assertEquals(BlockShortcuts.Match("heading", 2, "Plan"), BlockShortcuts.detect("## Plan"))
        assertEquals(BlockShortcuts.Match("bullet", null, ""), BlockShortcuts.detect("- "))
        assertNull(BlockShortcuts.detect("-zwykły tekst"))
    }

    @Test
    fun inviteTokenFromLinkOrCode() {
        assertEquals("abc_DEF-123", inviteToken("https://mindspen.example.com/register?invite=abc_DEF-123"))
        assertEquals("abc_DEF-123", inviteToken("  abc_DEF-123 "))
    }
}
