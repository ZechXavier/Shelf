package dev.roy.applibrary.lsp.route3.ui

import org.junit.Assert.*
import org.junit.Test

class Route3PaletteTest {
    private val white = -1
    private val black = 0xff000000.toInt()
    private val night = 0xff1e1e1e.toInt()
    private fun checkContrast(p: Route3Palette) {
        for (surface in listOf(p.surface, p.card, p.search)) {
            assertEquals(255, surface.ushr(24))
            for (text in listOf(p.text, p.secondary, p.action)) {
                assertEquals(255, text.ushr(24))
                assertTrue(Route3Palette.contrast(text, surface) >= 4.5)
            }
        }
    }

    @Test fun verifiedDayAndNightRolesKeepNativeSurfaceAndText() {
        for ((bg, text) in listOf(white to black, night to white)) {
            val p = Route3Palette.resolve(false, white, black, black, black, null, Route3NativeColors(bg, text))
            assertEquals(bg, p.surface)
            assertEquals(text, p.text)
            assertNotEquals(bg, p.card)
            assertNotEquals(p.card, p.search)
            checkContrast(p)
        }
    }

    @Test fun staleOrTranslucentNativePairFallsBackAtomically() {
        for (native in listOf(Route3NativeColors(0x1a000000, white), Route3NativeColors(night, 0x66ffffff), Route3NativeColors(night, black))) {
            val p = Route3Palette.resolve(false, white, black, null, null, null, native)
            assertEquals(white, p.surface)
            assertEquals(black, p.text)
        }
    }

    @Test fun invalidThemeDoesNotForceDarkTextOnDarkBackground() {
        val p = Route3Palette.resolve(true, 0, black, 0x99ffffff.toInt(), 0xff3e3e3e.toInt(), white)
        assertEquals(white, p.text)
        assertEquals(white, p.action)
        assertEquals(36, p.highlight.ushr(24))
        checkContrast(p)
    }

    @Test fun searchGlyphRequiresOpaqueContrastAgainstItsActualSurface() {
        assertTrue(Route3Palette.readableGlyph(black, white))
        assertTrue(Route3Palette.readableGlyph(white, night))
        assertFalse(Route3Palette.readableGlyph(0x66ffffff, night))
        assertFalse(Route3Palette.readableGlyph(0xff777777.toInt(), 0xff777777.toInt()))
        assertFalse(Route3Palette.readableGlyph(white, 0x66000000))
    }

    @Test fun graySurfacesRetainLegibleTextAcrossTheirFullRange() {
        for (gray in 0..255) {
            val surface = black or ((gray shl 16) or (gray shl 8) or gray)
            checkContrast(Route3Palette.resolve(false, surface, night, night, night, null))
        }
    }
}
