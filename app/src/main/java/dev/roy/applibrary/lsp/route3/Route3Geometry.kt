package dev.roy.applibrary.lsp.route3

/** Logical shelf placement. Insets and host bounds are supplied by the active window, not cached
 * process-wide. Geometry never mutates Launcher or assumes that the host owns the Shelf root. */
internal object Route3Geometry {
    data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    fun content(width: Int, height: Int, insets: Insets): Rect? {
        if (width <= 0 || height <= 0 || insets.left < 0 || insets.top < 0 ||
            insets.right < 0 || insets.bottom < 0 || insets.left.toLong() + insets.right >= width ||
            insets.top.toLong() + insets.bottom >= height) return null
        return Rect(insets.left, insets.top, width - insets.right, height - insets.bottom)
    }

    /** Input is one open fraction for both entry and reversal. Host translation remains OEM-owned. */
    fun shelfOffset(width: Int, fraction: Float, rtl: Boolean): Float? {
        if (width <= 0 || !fraction.isFinite()) return null
        val remaining = width * (1f - fraction.coerceIn(0f, 1f))
        return if (rtl) -remaining else remaining
    }
}
