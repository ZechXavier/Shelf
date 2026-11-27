package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3AppearanceFenceTest {
    private data class Visual(val theme: Int, val width: Int, val density: Int)
    private val initial = Visual(1, 390, 440)

    @Test fun acceptsRepeatedCurrentEvidenceButNeverRearmsAfterObservedChange() {
        for (changed in listOf(initial.copy(theme = 2), initial.copy(width = 590), initial.copy(density = 320))) {
            var live = initial.copy()
            val fence = Route3AppearanceFence(initial) { live }
            assertTrue(fence.current())
            live = changed
            assertFalse(fence.current())
            live = initial
            assertFalse(fence.current())
        }
    }

    @Test fun unavailableEvidenceAndOrdinaryOrLinkageFaultRetire() {
        val incomplete = Route3AppearanceFence(initial) { null }
        assertFalse(incomplete.current())
        for (fault in listOf(IllegalArgumentException(), NoSuchMethodError())) {
            var calls = 0
            val fence = Route3AppearanceFence(initial) { calls++; throw fault }
            assertFalse(fence.current())
            assertFalse(fence.current())
            assertEquals(1, calls)
        }
    }

    @Test fun callbackCannotRetireThenReturnOldAppearanceOrReenter() {
        lateinit var reentrant: Route3AppearanceFence<Visual>
        reentrant = Route3AppearanceFence(initial) {
            assertFalse(reentrant.current())
            initial
        }
        assertFalse(reentrant.current())
        lateinit var withdrawn: Route3AppearanceFence<Visual>
        withdrawn = Route3AppearanceFence(initial) { withdrawn.retire(); initial }
        assertFalse(withdrawn.current())
    }
}
