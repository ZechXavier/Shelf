package dev.roy.applibrary.lsp.route3

/** Geometry for a single static diagnostic icon at its original size, not a badge layout policy. */
internal object Route3StaticIconGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        private val width: Long get() = right.toLong() - left
        private val height: Long get() = bottom.toLong() - top
        fun square(max: Int) = width == height && width in 1L..max.toLong()
        fun contains(other: Bounds) = left < right && top < bottom && other.left < other.right && other.top < other.bottom &&
            left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

        fun overlaps(other: Bounds) = left < other.right && other.left < right && top < other.bottom && other.top < bottom

        fun sameSize(other: Bounds) = width == other.width && height == other.height

        fun localTo(frame: Bounds): Bounds? {
            if (!frame.contains(this)) return null
            fun axis(value: Int, start: Int) = (value.toLong() - start).takeIf { it in 0L..Int.MAX_VALUE }?.toInt()
            return Bounds(axis(left, frame.left) ?: return null, axis(top, frame.top) ?: return null,
                axis(right, frame.left) ?: return null, axis(bottom, frame.top) ?: return null)
        }
    }

    /** Slot/window coordinates must be read independently; vacancy is an external observation,
     * not inferred from agreement with the source footprint. */
    data class ComparisonPlacement(val target: Bounds, val witnessedVacant: Bounds) {
        fun valid(sourceFootprint: Bounds, sourceSize: Bounds, safe: Bounds): Boolean =
            target.square(512) && target.sameSize(sourceSize) && safe.contains(sourceFootprint) &&
                safe.contains(target) && witnessedVacant.contains(target) && !sourceFootprint.overlaps(target)
    }

    data class Layers(val base: Bounds, val badge: Bounds?) {
        fun valid(): Boolean = base.square(512) && (badge == null || (badge.square(512) && badge != base && base.contains(badge)))
        fun agreesWith(candidate: Layers) = valid() && this == candidate
    }
}
