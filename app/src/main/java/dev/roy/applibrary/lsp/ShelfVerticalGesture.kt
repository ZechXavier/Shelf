package dev.roy.applibrary.lsp

import kotlin.math.abs

/** One pointer; after we cancel native input, only its terminal event gives up ownership. */
internal class ShelfVerticalGesture {
    enum class Decision { Ignore, Track, Claim }

    private var pointer: Int? = null
    val tracking: Boolean get() = pointer != null && !claimed
    private var startX = 0f
    private var startY = 0f
    var claimed = false
        private set

    fun down(id: Int, x: Float, y: Float, eligible: Boolean) {
        claimed = false
        pointer = id.takeIf { eligible }
        startX = x
        startY = y
    }

    fun move(id: Int, x: Float, y: Float, eligible: Boolean, up: Boolean, slop: Float, threshold: Float): Decision {
        if (claimed || pointer == null) return Decision.Ignore
        val dx = abs(x - startX)
        val travel = if (up) startY - y else y - startY
        if (!eligible || id != pointer || !dx.isFinite() || !travel.isFinite() ||
            travel < -slop || dx > slop * 1.5f && dx > travel
        ) {
            pointer = null
            return Decision.Ignore
        }
        return if (travel >= threshold && travel > dx * 1.25f) Decision.Claim else Decision.Track
    }

    fun claim() { claimed = true }

    fun anotherPointer() { pointer = null }

    fun end(): Boolean {
        pointer = null
        return claimed.also { claimed = false }
    }
}
