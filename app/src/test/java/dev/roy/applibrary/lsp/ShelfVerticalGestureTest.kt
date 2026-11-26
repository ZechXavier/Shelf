package dev.roy.applibrary.lsp

import dev.roy.applibrary.lsp.ShelfVerticalGesture.Decision
import org.junit.Assert.*
import org.junit.Test

class ShelfVerticalGestureTest {
    @Test fun topDownPullClaimsAtThresholdAndConsumesTerminalEvent() {
        val drag = ShelfVerticalGesture()
        drag.down(2, 100f, 100f, true)
        assertEquals(Decision.Track, drag.move(2, 102f, 151f, true, false, 8f, 52f))
        assertEquals(Decision.Claim, drag.move(2, 102f, 152f, true, false, 8f, 52f))
        drag.claim()
        drag.anotherPointer()
        assertTrue(drag.claimed)
        assertTrue(drag.end())
        assertFalse(drag.end())
    }

    @Test fun folderBottomSwipeUsesUpDirection() {
        val drag = ShelfVerticalGesture()
        drag.down(3, 50f, 200f, true)
        assertEquals(Decision.Claim, drag.move(3, 51f, 174f, true, true, 8f, 10f))
        // A failed native close leaves the gesture unclaimed.
        assertFalse(drag.end())
    }

    @Test fun crossAxisSecondPointerOrLostEligibilityDoesNotStealGesture() {
        val drag = ShelfVerticalGesture()
        drag.down(2, 100f, 100f, true)
        assertEquals(Decision.Ignore, drag.move(2, 130f, 104f, true, false, 8f, 52f))
        assertEquals(Decision.Ignore, drag.move(2, 102f, 160f, true, false, 8f, 52f))
        drag.down(2, 100f, 100f, true)
        drag.anotherPointer()
        assertEquals(Decision.Ignore, drag.move(2, 102f, 160f, true, false, 8f, 52f))
        drag.down(2, 100f, 100f, true)
        assertEquals(Decision.Ignore, drag.move(2, 102f, 160f, false, false, 8f, 52f))
        assertFalse(drag.end())
    }
}
