package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.Bounds
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.ComparisonPlacement
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.Layers
import org.junit.Assert.*
import org.junit.Test

class Route3StaticIconGeometryTest {
    private val source = Layers(Bounds(10, 20, 70, 80), Bounds(48, 58, 70, 80))

    @Test fun plainIconMustRemainUnbadgedAndKeepItsExactBase() {
        val plain = source.copy(badge = null)
        assertTrue(plain.valid())
        assertTrue(plain.agreesWith(plain.copy()))
        assertFalse(plain.agreesWith(source))
        assertFalse(source.agreesWith(plain))
        assertFalse(plain.agreesWith(plain.copy(base = Bounds(11, 20, 71, 80))))
    }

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

    @Test fun comparisonMustBeBesideTheOriginalAndInsideWitnessedVacancy() {
        val footprint = Bounds(8, 18, 80, 95)
        val safe = Bounds(5, 15, 200, 200)
        val placement = ComparisonPlacement(Bounds(85, 20, 145, 80), Bounds(81, 18, 160, 95))
        assertTrue(placement.valid(footprint, source.base, safe))
        assertFalse(placement.copy(target = Bounds(78, 20, 138, 80), witnessedVacant = safe).valid(footprint, source.base, safe))
        assertFalse(placement.copy(target = Bounds(85, 20, 135, 70)).valid(footprint, source.base, safe))
        assertFalse(placement.copy(witnessedVacant = Bounds(86, 20, 150, 95)).valid(footprint, source.base, safe))
        assertFalse(placement.valid(footprint, source.base, Bounds(5, 15, 120, 200)))
    }

    @Test fun screenTargetMapsToChildCoordinatesWithoutScalingOrClipping() {
        val placement = Bounds(85, 130, 145, 190)
        assertEquals(Bounds(65, 25, 125, 85), placement.localTo(Bounds(20, 105, 300, 600)))
        assertNull(placement.localTo(Bounds(100, 105, 300, 600)))
        assertNull(placement.localTo(Bounds(Int.MIN_VALUE, 0, Int.MAX_VALUE, 600)))
    }

    @Test fun boundsArithmeticCannotOverflowIntoAnAllowedSize() {
        val huge = Bounds(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        assertFalse(huge.square(512))
        assertFalse(source.copy(base = huge).valid())
    }
}
