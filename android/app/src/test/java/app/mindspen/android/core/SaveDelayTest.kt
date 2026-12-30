package app.mindspen.android.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SaveDelayTest {
    @Test
    fun afterPauseButNotLaterThanTwoSeconds() {
        assertEquals(400, SaveDelay.next(400, since = 1_000, now = 1_000))
        assertEquals(200, SaveDelay.next(400, since = 1_000, now = 2_800))
        assertEquals(0, SaveDelay.next(400, since = 1_000, now = 9_000))
    }
}
