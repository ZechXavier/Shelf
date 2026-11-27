package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3SurfaceExposureTest {
    @Test fun previewMayBeVisibleWithoutBecomingInteractive() {
        val surface = Route3SurfaceExposure()
        assertFalse(surface.visible)
        assertFalse(surface.interactive)
        assertTrue(surface.preview(.4f))
        assertTrue(surface.visible)
        assertFalse(surface.interactive)
        assertFalse(surface.commit(ready = true))
        assertTrue(surface.preview(1f))
        assertFalse(surface.interactive)
        assertFalse(surface.commit(ready = false))
        assertTrue(surface.commit(ready = true))
        assertTrue(surface.interactive)
        assertFalse(surface.preview(.6f))
        assertFalse(surface.commit(ready = true))
    }

    @Test fun reversalAndInvalidProgressDoNotPublishCommit() {
        val surface = Route3SurfaceExposure()
        assertTrue(surface.preview(.9f))
        assertFalse(surface.preview(Float.NaN))
        assertTrue(surface.preview(-1f))
        assertFalse(surface.visible)
        assertFalse(surface.commit(ready = true))
    }

    @Test fun retiredPreviewCannotBecomeInteractiveThroughALateCommit() {
        val surface = Route3SurfaceExposure()
        assertTrue(surface.preview(1f))
        surface.retire()
        assertFalse(surface.commit(ready = true))
        assertFalse(surface.preview(1f))
        assertFalse(surface.visible)
        assertFalse(surface.interactive)
    }

    @Test fun committedRootStopsInputAndVisibilityWhenRetired() {
        val surface = Route3SurfaceExposure()
        assertTrue(surface.preview(1f))
        assertTrue(surface.commit(ready = true))
        surface.retire()
        surface.retire()
        assertFalse(surface.interactive)
        assertFalse(surface.visible)
        assertFalse(surface.commit(ready = true))
    }
}
