package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.Bounds
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.Layers
import org.junit.Assert.*
import org.junit.Test

class Route3StaticIconGeometryTest {
    private val source = Layers(Bounds(10, 20, 70, 80), Bounds(48, 58, 70, 80))

    @Test fun onlyExactPlacementCountsEvenWhenBadgeSizeMatches() {
        assertTrue(source.agreesWith(Layers(Bounds(10, 20, 70, 80), Bounds(48, 58, 70, 80))))
        assertFalse(source.agreesWith(source.copy(badge = Bounds(47, 58, 69, 80))))
        assertFalse(source.agreesWith(source.copy(base = Bounds(11, 20, 71, 80))))
    }

    @Test fun emptyRectangularAndOutsideBadgeSamplesAreRejected() {
        for (badge in listOf(Bounds(10, 20, 10, 20), Bounds(48, 60, 70, 80), Bounds(53, 58, 75, 80), source.base)) {
            val geometry = source.copy(badge = badge)
            assertFalse(geometry.agreesWith(geometry))
        }
    }

    @Test fun boundsArithmeticCannotOverflowIntoAnAllowedSize() {
        val huge = Bounds(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        assertFalse(huge.square(512))
        assertFalse(source.copy(base = huge).valid())
    }
}
