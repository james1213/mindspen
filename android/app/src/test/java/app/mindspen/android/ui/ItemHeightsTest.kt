package app.mindspen.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ItemHeightsTest {
    @Test
    fun unseenItemsUseAverageAndSeenOnesAreExact() {
        val h = ItemHeights()
        h.record(0, 100)
        h.record(1, 300)
        assertEquals(400f, h.before(2), 0f)
        assertEquals(800f, h.before(4), 0f) // dwie nieznane po 200
        h.record(2, 800) // zmierzona dopiero teraz
        h.record(1, 600) // urosła (dopisany tekst)
        assertEquals(1500f, h.before(3), 0f)
    }

    @Test
    fun unseenItemsAreEstimatedByWeight() {
        val lines = listOf(2f, 50f, 1f, 50f)
        val h = ItemHeights { lines[it] }
        h.record(0, 120) // 60 px na linię
        assertEquals(120f + 3_000f + 60f + 3_000f, h.before(4), 0.5f)
        h.record(1, 3_000)
        assertEquals(3 to 100, h.locate(120f + 3_000f + 60f + 100f, 4))
    }

    @Test
    fun locatesPointInsideOneItemTallerThanScreen() {
        val h = ItemHeights()
        h.record(0, 100) // tytuł
        h.record(1, 12_000) // cały tekst notatki
        assertEquals(0 to 40, h.locate(40f, 2))
        assertEquals(1 to 5_900, h.locate(6_000f, 2))
        assertEquals(1 to 12_900, h.locate(13_000f, 2)) // za końcem — ostatnia pozycja (lista sama dosunie do końca)
        assertEquals(0 to 0, ItemHeights().locate(500f, 0))
    }
}
