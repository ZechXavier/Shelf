package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.LauncherCategoryPageRules as Rules
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import kotlin.math.abs

/** Passive, single-stream observer for Drawer entry at the settled workspace edge. */
internal class Route2TerminalGesture(
    private val slopPx: Float,
    private val flingThresholdPxPerSecond: Float,
) {
    init {
        require(slopPx.isFinite() && slopPx > 0f)
        require(flingThresholdPxPerSecond.isFinite() && flingThresholdPxPerSecond > 0f)
    }

    companion object {
        fun isSettledEdge(page: Int, next: Int, count: Int, panels: Int, rtl: Boolean,
                          scroll: Int, anchor: Int): Boolean =
            page == next && panels in 1..count && scroll == anchor && Rules.isRightmostPage(page, count, panels, rtl)
    }

    enum class Action { Down, Move, Up, Cancel, PointerChange }

    /** Permitted region in the same coordinate space as every sample. Exclude reserved insets. */
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left

        internal fun valid(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() &&
            bottom.isFinite() && width.isFinite() && width > 0f && bottom > top

        internal fun contains(x: Float, y: Float): Boolean =
            x.isFinite() && y.isFinite() && x > 0f && y > 0f &&
                x >= left && x < right && y >= top && y < bottom
    }

    /** Fresh evidence of eligible Drawer mode, an interactive window and a settled edge page. */
    data class Eligibility(
        val window: Any,
        val host: Any,
        val settledEdgeId: Long,
        val bounds: Bounds,
        val rtl: Boolean,
        val sequence: Long,
        val modeIdentity: Any,
    ) {
        internal fun matches(current: Eligibility): Boolean =
            window === current.window && host === current.host && settledEdgeId == current.settledEdgeId &&
                bounds == current.bounds && rtl == current.rtl && sequence == current.sequence &&
                modeIdentity === current.modeIdentity
    }

    data class Sample(
        val action: Action,
        val downTime: Long,
        val eventTime: Long,
        val deviceId: Int,
        val source: Int,
        val pointerId: Int,
        val pointerCount: Int,
        val x: Float,
        val y: Float,
        /** Physical X velocity in pixels/sec at UP. Use zero when unavailable. */
        val velocityX: Float = 0f,
    )

    data class QualifiedGesture(val eligibility: Eligibility, val downTime: Long)

    private class Stream(val down: Sample, val eligibility: Eligibility) {
        var lastEventTime = down.eventTime
        var peakForward = 0f
        var horizontalMoveSeen = false
    }

    private var stream: Stream? = null
    private var latestDownTime = -1L

    /** Invoke after the real event's OEM dispatch returns normally, regardless of its handled value.
     * Pass a fresh [eligibility] at DOWN and UP. Pass null at either boundary if reserved or unknown.
     * MOVE uses the captured bounds. Reset on dispatch failure or any known loss of eligibility.
     * A qualifying UP returns one candidate. The caller retains the OEM dispatch result.
     */
    fun observeAfterDispatch(sample: Sample, eligibility: Eligibility? = null): QualifiedGesture? {
        if (sample.action == Action.Down) {
            begin(sample, eligibility)
            return null
        }
        val current = stream ?: return null
        val down = current.down
        if (sample.deviceId != down.deviceId || sample.source != down.source) return null
        if (sample.action == Action.Cancel || sample.action == Action.PointerChange ||
            sample.downTime != down.downTime || sample.eventTime < current.lastEventTime ||
            sample.pointerId != down.pointerId || sample.pointerCount != 1 ||
            !current.eligibility.bounds.contains(sample.x, sample.y)
        ) {
            reset()
            return null
        }

        val physicalDx = sample.x - down.x
        val dx = if (current.eligibility.rtl) -physicalDx else physicalDx
        val dy = sample.y - down.y
        val forward = Rules.forwardDistance(dx, Direction.Enter)
        if (!dx.isFinite() || !dy.isFinite() || forward < -slopPx ||
            current.peakForward - forward > slopPx ||
            (!current.horizontalMoveSeen && abs(dy) > slopPx && abs(dy) >= abs(dx))
        ) {
            reset()
            return null
        }
        val horizontal = Rules.canStart(dx, dy, Direction.Enter, slopPx)
        if (sample.action == Action.Move) {
            current.lastEventTime = sample.eventTime
            current.peakForward = maxOf(current.peakForward, forward)
            current.horizontalMoveSeen = current.horizontalMoveSeen || horizontal
            return null
        }

        reset()
        if (eligibility == null || !current.eligibility.matches(eligibility) ||
            !current.horizontalMoveSeen || !horizontal
        ) return null
        // Fling velocity only affects the completion threshold after actual horizontal displacement.
        val velocity = if (eligibility.rtl) -sample.velocityX else sample.velocityX
        return if (Rules.shouldComplete(dx, eligibility.bounds.width, velocity, Direction.Enter, flingThresholdPxPerSecond)) {
            QualifiedGesture(eligibility, down.downTime)
        } else null
    }

    fun reset() {
        stream = null
    }

    private fun begin(sample: Sample, eligibility: Eligibility?) {
        val previous = stream
        if (previous != null && (sample.deviceId != previous.down.deviceId ||
                sample.source != previous.down.source)) return
        reset()
        if (sample.downTime <= latestDownTime || sample.eventTime != sample.downTime ||
            sample.deviceId < 0 || sample.source <= 0
        ) return
        latestDownTime = sample.downTime
        if (eligibility == null || eligibility.settledEdgeId < 0 || sample.pointerCount != 1 || sample.pointerId < 0 ||
            !eligibility.bounds.valid() || !eligibility.bounds.contains(sample.x, sample.y)
        ) return
        stream = Stream(sample, eligibility)
    }
}
