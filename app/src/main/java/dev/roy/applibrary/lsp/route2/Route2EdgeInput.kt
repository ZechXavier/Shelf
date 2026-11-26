package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.LauncherCategoryPageRules as Rules
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import kotlin.math.abs

/**
 * Single-pointer horizontal Shelf entry/exit arbitration. One instance per Activity input route,
 * used on the UI thread *before* dispatchTouchEvent's original. False = call the original once
 * and return its result; true = consume, never forward the real event. No Android/UI dependencies.
 *
 * The adapter supplies a candidate only for a settled eligible edge on 17.3.12 standard mode,
 * or an actual route-two category session exiting in reverse. A normal native drawer, nested
 * horizontal content, drag/selection, folder, search, color page, etc. must get null. Exclude
 * system navigation strips using the actual window insets/hit region; unknown is not eligible.
 * This class has no bottom-band, vertical, Home, overview, or search gesture recognizer.
 *
 * Keep this input router (or its [consuming] drain bit) alive after session invalidation until
 * UP/CANCEL or next DOWN. Never synthesize a fresh DOWN to replay a stream that lost its owner.
 */
internal class Route2EdgeInput(private val driver: Driver) {
    data class Candidate(
        val direction: Direction,
        val rtl: Boolean,
        val widthPx: Float,
        val slopPx: Float,
        val flingThresholdPxPerSecond: Float,
    ) {
        internal fun valid() = widthPx.isFinite() && widthPx > 0f && slopPx.isFinite() && slopPx >= 0f &&
            flingThresholdPxPerSecond.isFinite() && flingThresholdPxPerSecond >= 0f
    }

    companion object {
        /** For the DOWN and begin preflight in NORMAL. A pager whose next page has not settled
         * stays native for this stream; don't steal a swipe already used to reach the last page.
         * Host must separately verify the page's screen ID, mode, hit target and readiness. */
        fun isSettledEntryPage(current: Int, next: Int, count: Int, panels: Int, rtl: Boolean): Boolean =
            (next < 0 || next == current) && Rules.isRightmostPage(current, count, panels, rtl)
    }

    fun interface Driver {
        /** Synchronously recheck eligibility, hit/edge and host generation, and preflight a single
         * playback. Return null if not ready *now*. A null/throwing preflight must leave no pending
         * writes or asynchronous start. Don't send CANCEL or change native input ownership here. */
        fun begin(candidate: Candidate): Gesture?
    }

    interface Gesture {
        /** Directed travel from origin 0 to destination 1, NOT always the open fraction.
         * Update only owned progress; no rebuild, rebind, or second goToState. False = lost owner. */
        fun preview(progress: Float): Boolean
        /** Takes responsibility for settling the same playback. Logical X is mirrored in RTL. */
        fun finish(complete: Boolean, logicalVelocityXPxPerSecond: Float)
        /** Roll back this gesture's unfinished work only; safe after partial callback failure. */
        fun abort()
    }

    private enum class Phase { Watching, Starting, Claimed, Drain }
    private class Stream(val candidate: Candidate, val pointerId: Int, val x: Float, val y: Float) {
        var phase = Phase.Watching
        var gesture: Gesture? = null
        var inCallback = false
        var lastProgress = Float.NaN
        fun logicalPx(value: Float) = if (candidate.rtl) -value else value
    }

    private var stream: Stream? = null
    val consuming: Boolean get() = stream?.phase == Phase.Claimed || stream?.phase == Phase.Drain
    var lastFailure: Throwable? = null
        private set

    /** DOWN always goes to the original, including when it closes a previous stream lacking UP. */
    fun onDown(pointerId: Int, x: Float, y: Float, candidate: Candidate?, systemGestureStart: Boolean): Boolean {
        val old = stream
        stream = null
        if (old != null) abortIfReady(old)
        if (!systemGestureStart && candidate != null && candidate.valid() && pointerId >= 0 && x.isFinite() && y.isFinite()) {
            stream = Stream(candidate, pointerId, x, y)
        }
        return false
    }

    /** cancelOriginal must dispatch a copy of this MOVE with action=CANCEL through the original
     * chain, bypassing this recognizer, recycling the copy in finally. Its return value is unused. */
    fun onMove(pointerId: Int, x: Float, y: Float, cancelOriginal: () -> Unit): Boolean {
        val s = stream ?: return false
        if (s.phase == Phase.Drain) return true
        if (s.pointerId != pointerId || !x.isFinite() || !y.isFinite()) return onPointerChange()
        val dx = s.logicalPx(x - s.x)
        val dy = y - s.y
        if (!dx.isFinite() || !dy.isFinite()) return onPointerChange()
        if (s.phase == Phase.Claimed) {
            if (!s.inCallback) preview(s, dx)
            return true
        }
        if (s.phase != Phase.Watching) return false
        val c = s.candidate
        val slop = c.slopPx.coerceAtLeast(1f)
        // A clear vertical or reverse swipe belongs to the host for this entire stream.
        if ((abs(dy) > slop * 1.5f && abs(dy) >= abs(dx)) || Rules.forwardDistance(dx, c.direction) < -slop * 1.5f) {
            stream = null
            return false
        }
        if (!Rules.canStart(dx, dy, c.direction, slop)) return false
        s.phase = Phase.Starting
        val gesture = guarded { driver.begin(c) }
        if (stream !== s || gesture == null) {
            if (stream === s) stream = null // One preflight attempt per stream.
            if (gesture != null) guarded { gesture.abort() } // Invalidated synchronously by begin.
            return false // Native has not received CANCEL.
        }
        s.gesture = gesture
        s.phase = Phase.Claimed // Before CANCEL: reentrant disable/teardown must see a drain.
        s.inCallback = true
        val cancelled = try { guarded { cancelOriginal(); true } == true } finally { s.inCallback = false }
        if (!cancelled || stream !== s || s.phase != Phase.Claimed) abandon(s)
        else preview(s, dx)
        return true // Even if CANCEL threw, never risk replaying a MOVE into a cancelled stream.
    }

    /** Match the actual pointer and use raw physical X velocity (e.g. VelocityTracker in px/s).
     * Do not claim at UP, even if a single UP displacement would have crossed the threshold. */
    fun onUp(pointerId: Int, x: Float, y: Float, velocityXPxPerSecond: Float): Boolean {
        val s = stream ?: return false
        val consumed = consuming
        if (s.phase == Phase.Claimed && !s.inCallback) {
            val dx = s.logicalPx(x - s.x)
            if (pointerId == s.pointerId && dx.isFinite() && y.isFinite() && velocityXPxPerSecond.isFinite()) {
                preview(s, dx)
                if (stream === s && s.phase == Phase.Claimed) {
                    stream = null // Terminal: a reentrant revoke cannot finish/abort this twice.
                    val gesture = s.gesture!!
                    s.gesture = null
                    val vx = s.logicalPx(velocityXPxPerSecond)
                    val c = s.candidate
                    val complete = Rules.shouldComplete(dx, c.widthPx, vx, c.direction, c.flingThresholdPxPerSecond)
                    if (guarded { gesture.finish(complete, vx); true } != true) guarded { gesture.abort() }
                }
            }
        }
        if (stream === s) stream = null
        abortIfReady(s)
        return consumed
    }

    /** POINTER_DOWN/POINTER_UP, mismatched pointer or otherwise invalid stream. Never hand off
     * to another finger. Before claim everything stays native; after claim consume until terminal. */
    fun onPointerChange(): Boolean {
        val consumed = consuming
        invalidate()
        return consumed
    }

    fun onCancel(): Boolean {
        val consumed = consuming
        val s = stream
        stream = null
        if (s != null) abortIfReady(s)
        return consumed
    }

    /** Call on external navigation, disabled feature, invalid driver, pause/destroy/config change. */
    fun invalidate() { stream?.let(::abandon) }

    private fun preview(s: Stream, dx: Float) {
        val progress = Rules.progress(dx, s.candidate.widthPx, s.candidate.direction)
        if (s.lastProgress == progress) return
        s.lastProgress = progress
        s.inCallback = true
        val accepted = try { guarded { s.gesture!!.preview(progress) } == true } finally { s.inCallback = false }
        if (!accepted || stream !== s || s.phase != Phase.Claimed) abandon(s)
    }

    private fun abandon(s: Stream) {
        if (stream === s) {
            if (s.phase == Phase.Claimed || s.phase == Phase.Drain) s.phase = Phase.Drain else stream = null
        }
        abortIfReady(s)
    }

    /** Delay abort until CANCEL/preview returns: OEM callbacks can synchronously invalidate us. */
    private fun abortIfReady(s: Stream) {
        if (s.inCallback) return
        val g = s.gesture ?: return
        s.gesture = null
        guarded { g.abort() }
    }

    private inline fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (failure: Throwable) {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        lastFailure = failure
        null
    }
}
