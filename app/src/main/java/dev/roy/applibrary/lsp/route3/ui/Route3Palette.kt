package dev.roy.applibrary.lsp.route3.ui

import kotlin.math.pow
import kotlin.math.roundToInt

/** Solid backgrounds are deliberate: the OEM drawer's translucent colors depend on its own
 * wallpaper/blur surfaces, which a Shelf child does not own. */
internal data class Route3NativeColors(val surface: Int, val text: Int)

internal class Route3Palette private constructor(
    val surface: Int, val card: Int, val search: Int, val text: Int,
    val secondary: Int, val action: Int, val highlight: Int,
) {
    companion object {
        private const val BLACK = -0x1000000
        private const val WHITE = -1
        private const val AA_TEXT = 4.5

        fun resolve(dark: Boolean, surface: Int?, text: Int?, secondary: Int?, action: Int?, highlight: Int?,
                    native: Route3NativeColors? = null): Route3Palette {
            val pair = native?.takeIf { it.surface.opaque() && it.text.opaque() && contrast(it.text, it.surface) >= AA_TEXT }
            val base = pair?.surface ?: surface?.takeIf { it.opaque() } ?: if (dark) 0xff202124.toInt() else WHITE
            val fallback = if (contrast(BLACK, base) >= contrast(WHITE, base)) BLACK else WHITE
            val preferred = pair?.text ?: text
            // Blend toward the better-contrasting pole and retest actual text on all generated surfaces.
            val card = mix(base, fallback, 0.05)
            val search = mix(base, fallback, 0.09)
            // A pathological midtone can lose AA on the blend; keep the original surface then.
            val cardSurface = if (contrast(fallback, card) >= AA_TEXT) card else base
            val searchSurface = if (contrast(fallback, search) >= AA_TEXT) search else base
            fun legible(color: Int?): Boolean = color != null && color.opaque() &&
                contrast(color, base) >= AA_TEXT && contrast(color, cardSurface) >= AA_TEXT && contrast(color, searchSurface) >= AA_TEXT
            val main = preferred?.takeIf(::legible) ?: fallback
            val muted = secondary?.takeIf(::legible) ?: main
            val accent = action?.takeIf(::legible) ?: main
            val touch = highlight?.takeIf { it.ushr(24) in 8..64 }
                ?: (main and 0x00ffffff or (0x24 shl 24))
            return Route3Palette(base, cardSurface, searchSurface, main, muted, accent, touch)
        }

        internal fun readableGlyph(color: Int, background: Int): Boolean =
            color.opaque() && background.opaque() && contrast(color, background) >= 3.0

        internal fun contrast(a: Int, b: Int): Double {
            val one = luminance(a)
            val two = luminance(b)
            return (maxOf(one, two) + 0.05) / (minOf(one, two) + 0.05)
        }

        private fun luminance(color: Int): Double {
            fun channel(shift: Int): Double {
                val s = (color.ushr(shift) and 255) / 255.0
                return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }

        private fun mix(base: Int, tint: Int, amount: Double): Int {
            fun channel(shift: Int): Int = (((base.ushr(shift) and 255) * (1 - amount) +
                (tint.ushr(shift) and 255) * amount).roundToInt() shl shift)
            return BLACK or channel(16) or channel(8) or channel(0)
        }

        private fun Int.opaque() = ushr(24) == 0xff
    }
}
