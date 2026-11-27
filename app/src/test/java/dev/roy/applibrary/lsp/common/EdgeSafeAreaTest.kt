package dev.roy.applibrary.lsp.common

import dev.roy.applibrary.lsp.common.TerminalGesture.Bounds
import org.junit.Assert.*
import org.junit.Test

class EdgeSafeAreaTest {
    private val decor = Bounds(50f, 40f, 450f, 800f)
    private val workspace = Bounds(45f, 75f, 440f, 801f)

    @Test fun excludesActualSystemInsetsAndClipsToWorkspace() {
        val bounds = EdgeSafeArea.intersect(decor, workspace, 15, 20, 24, 85, 1f)
        assertEquals(Bounds(65f, 75f, 426f, 715f), bounds)
        assertTrue(bounds!!.contains(65f, 75f))
        assertFalse(bounds.contains(426f, 715f))
    }

    @Test fun preservesLowerGestureBeltEvenIfNavigationReportsZero() {
        assertEquals(656f, EdgeSafeArea.intersect(decor, workspace, 0, 0, 0, 0, 3f)!!.bottom, 0f)
    }

    @Test fun invalidGeometryNeverExpandsAllowedInput() {
        assertNull(EdgeSafeArea.intersect(decor, workspace, -1, 0, 0, 0, 1f))
        assertNull(EdgeSafeArea.intersect(decor, workspace, 0, 0, 0, 0, Float.NaN))
        assertNull(EdgeSafeArea.intersect(decor, workspace, 210, 0, 210, 0, 1f))
        assertNull(EdgeSafeArea.intersect(decor, Bounds(460f, 50f, 480f, 100f), 0, 0, 0, 0, 1f))
    }
}
