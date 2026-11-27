package dev.roy.applibrary.lsp.route3

/** Geometry for a single static diagnostic icon at its original size, not a badge layout policy. */
internal object Route3StaticIconGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        private val width: Long get() = right.toLong() - left
        private val height: Long get() = bottom.toLong() - top
        fun square(max: Int) = width == height && width in 1L..max.toLong()
        fun contains(other: Bounds) = left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    }

    data class Layers(val base: Bounds, val badge: Bounds) {
        fun valid() = base.square(512) && badge.square(512) && badge != base && base.contains(badge)
        fun agreesWith(candidate: Layers) = valid() && this == candidate
    }
}
