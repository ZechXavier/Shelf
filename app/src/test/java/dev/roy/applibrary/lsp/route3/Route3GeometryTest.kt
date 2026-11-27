package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3GeometryTest {
    @Test fun insetsAreValidatedWithoutOverflow() {
        val g = Route3Geometry
        assertEquals(Route3Geometry.Rect(3, 24, 990, 776), g.content(1000, 800, Route3Geometry.Insets(3, 24, 10, 24)))
        assertNull(g.content(10, 10, Route3Geometry.Insets(Int.MAX_VALUE, 0, Int.MAX_VALUE, 0)))
        assertNull(g.content(10, 10, Route3Geometry.Insets(0, -1, 0, 0)))
        assertNull(g.content(10, 10, Route3Geometry.Insets(5, 0, 5, 0)))
    }
    @Test fun shelfTranslationIsRtlAwareAndDoesNotDependOnDirection() {
        val g = Route3Geometry
        assertEquals(500f, g.shelfOffset(1000, .5f, false)!!, .01f)
        assertEquals(-500f, g.shelfOffset(1000, .5f, true)!!, .01f)
        assertEquals(0f, g.shelfOffset(1000, 2f, false)!!, .01f)
        assertEquals(1000f, g.shelfOffset(1000, -1f, false)!!, .01f)
        assertNull(g.shelfOffset(0, 1f, false))
        assertNull(g.shelfOffset(100, Float.NaN, false))
    }
}
