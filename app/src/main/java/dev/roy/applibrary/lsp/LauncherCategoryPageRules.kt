package dev.roy.applibrary.lsp

import kotlin.math.abs
import kotlin.math.roundToInt

// Horizontal gestures for the last-page category entry.
internal object LauncherCategoryPageRules {
    enum class Direction { Enter, Exit }

    fun showCategories(direction: Direction, complete: Boolean): Boolean = (direction == Direction.Enter) == complete

    fun handOffDesktopTouch(direction: Direction, complete: Boolean): Boolean = !showCategories(direction, complete)

    /**
     * Root-Cause Fix for "Idle Swipe Bounces Back Multiple Times Before Entering":
     * Previously, `canClaimSwipe` rejected the swipe if `event.eventTime - event.downTime >= longPressMillis`
     * (400ms). When the user hadn't swiped for a while, or rested their thumb slightly before dragging,
     * or started dragging across the last page boundary (`waitingForEdge`), `eventTime - downTime`
     * easily exceeded 400ms right as `canStart` became true! That caused `canClaimSwipe` to abort
     * the gesture mid-swipe, snapping the workspace back repeatedly!
     * Now we only block if `categoryDragging` is active; native long-press on icons is already
     * guarded by `isDragging` and `topView != null` in `canBegin()`.
     */
    fun canClaimSwipe(categoryDragging: Boolean, heldMillis: Long, longPressMillis: Int): Boolean =
        !categoryDragging

    fun retainAppReturn(panelActive: Boolean, enteredFromEdge: Boolean, launchedFromPanel: Boolean, transitioning: Boolean): Boolean =
        panelActive && enteredFromEdge && launchedFromPanel && !transitioning

    const val FOLDER_RETURN_THRESHOLD_MS = 5_000L

    fun shouldReturnToFolder(
        elapsedMs: Long,
        thresholdMs: Long = FeatureConfig.currentFolderThresholdMs(),
    ): Boolean = elapsedMs <= thresholdMs.coerceAtLeast(0L)

    fun retainFolderForReturn(
        panelActive: Boolean,
        enteredFromEdge: Boolean,
        launchedFromPanel: Boolean,
        sameFolder: Boolean,
        elapsedMs: Long,
        thresholdMs: Long = FeatureConfig.currentFolderThresholdMs(),
    ): Boolean =
        panelActive && enteredFromEdge && launchedFromPanel && sameFolder &&
            shouldReturnToFolder(elapsedMs, thresholdMs)

    fun isPanelTouch(focused: Boolean, resumed: Boolean?, appClosing: Boolean?, returnGestureActive: Boolean?): Boolean =
        focused && resumed == true && appClosing == false && returnGestureActive == false

    fun categoryOrder(current: List<String>, saved: List<String>): List<String> {
        val remaining = current.toMutableSet()
        val ordered = saved.filter { remaining.remove(it) }
        return ordered + current.filter { it in remaining }
    }

    fun shouldBindApps(enabled: Boolean, standardLoader: Boolean, nativeBinding: Boolean): Boolean =
        nativeBinding || enabled && standardLoader

    data class Layout(val searchTop: Int, val contentTop: Int, val bottomInset: Int)

    fun layout(statusInset: Int, rootTop: Int, searchHeight: Int, navigationInset: Int, imeInset: Int, density: Float): Layout {
        val scale = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val edge = (8 * scale).roundToInt()
        val searchTop = (statusInset.coerceAtLeast(0) - rootTop).coerceAtLeast(0) + edge
        return Layout(
            searchTop,
            searchTop + searchHeight.coerceAtLeast(0) + (4 * scale).roundToInt(),
            maxOf(0, navigationInset, imeInset) + edge,
        )
    }

    /**
     * Computes the maximum right boundary of the search bar background pill (`drawer_search_container_bg`)
     * inside `search_container_all_apps` so it always leaves a clean separation gap (`gapPx`, default 12dp)
     * before the circular color-wheel button (`color_filter_container_view`).
     */
    fun searchBoxSeparatedRight(rowWidth: Int, colorCircleLeft: Int, colorCircleWidth: Int, gapPx: Int): Int {
        if (rowWidth <= 0) return 0
        val effectiveCircleLeft = when {
            colorCircleLeft > 0 -> colorCircleLeft
            colorCircleWidth > 0 -> (rowWidth - colorCircleWidth).coerceAtLeast(0)
            else -> rowWidth
        }
        return (effectiveCircleLeft - gapPx.coerceAtLeast(0)).coerceIn(0, rowWidth)
    }

    fun searchRowWidth(parentWidth: Int, folderGap: Int): Int =
        (parentWidth.coerceAtLeast(0) - folderGap.coerceIn(0, parentWidth.coerceAtLeast(0))).coerceAtLeast(0)

    fun contentPadding(contentTop: Int, viewportTop: Int): Int =
        (contentTop.coerceAtLeast(0) - viewportTop.coerceAtLeast(0)).coerceAtLeast(0)

    data class ColorLayout(val titleTop: Int, val listTop: Int)

    data class Fade(val start: Int, val end: Int)

    fun topFade(statusInset: Int, contentTop: Int, viewportTop: Int, viewportHeight: Int): Fade {
        val end = contentPadding(contentTop, viewportTop).coerceAtMost(viewportHeight.coerceAtLeast(0))
        return Fade(contentPadding(statusInset, viewportTop).coerceAtMost(end), end)
    }

    fun listImeInset(searchResults: Boolean, imeInset: Int): Int = if (searchResults) imeInset.coerceAtLeast(0) else 0

    /**
     * Root-Cause Fix for "Idle Swipe Bounces Back":
     * On ColorOS 17, after the workspace sits idle on the rightmost page, overscroll / page-damping
     * or sub-pixel scroll offset can leave `workspace.scrollX` differing from `getScrollForPage(entryPage)`
     * by more than 1x `touchSlop` (or overscrolled past `edgeScroll` in the swipe direction).
     * We allow a generous tolerance (`max(tolerance * 4, 64)`) and also treat any scroll position
     * already past `edgeScroll` in the enter direction as being at the entry edge.
     */
    fun isAtEntryEdge(scroll: Int, edgeScroll: Int, tolerance: Int, rtl: Boolean = false): Boolean {
        val tol = maxOf(tolerance.coerceAtLeast(0) * 4, 64).toLong()
        val diff = scroll.toLong() - edgeScroll.toLong()
        if (abs(diff) <= tol) return true
        // If already overscrolled beyond the last page toward the App Library edge, it's definitely at the edge
        return if (rtl) diff <= 0L else diff >= 0L
    }

    fun colorLayout(contentTop: Int, titleHeight: Int, density: Float): ColorLayout {
        val scale = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val titleTop = contentTop.coerceAtLeast(0) + (8 * scale).roundToInt()
        return ColorLayout(titleTop, titleTop + titleHeight.coerceAtLeast(0) + (12 * scale).roundToInt())
    }

    fun supportsMode(standard: Boolean, drawer: Boolean): Boolean = standard || drawer

    fun isRightmostPage(page: Int, count: Int, panels: Int, rtl: Boolean): Boolean {
        if (count <= 0 || page !in 0 until count || panels <= 0) return false
        return if (rtl) page == 0 else page >= (count - panels).coerceAtLeast(0)
    }

    fun entryPage(current: Int, next: Int, count: Int, panels: Int, rtl: Boolean): Int {
        val destination = if (next in 0 until count) next else current
        if (isRightmostPage(destination, count, panels, rtl)) return destination
        if (isRightmostPage(current, count, panels, rtl)) return current
        return -1
    }

    fun continuedDelta(dx: Float, startingFraction: Float, width: Float, direction: Direction): Float {
        if (!dx.isFinite() || !startingFraction.isFinite() || !width.isFinite() || width <= 0f) return 0f
        val distance = startingFraction.coerceIn(0f, 1f) * width
        return dx + if (direction == Direction.Enter) -distance else distance
    }

    fun sameAppSnapshot(source: Array<*>, target: Array<*>, sourceFlags: Int, targetFlags: Int): Boolean =
        sourceFlags == targetFlags && source.size == target.size && source.indices.all { source[it] === target[it] }

    fun forwardDistance(dx: Float, direction: Direction): Float =
        if (direction == Direction.Enter) -dx else dx

    fun canStart(dx: Float, dy: Float, direction: Direction, slop: Float): Boolean =
        dx.isFinite() && dy.isFinite() && slop.isFinite() &&
            forwardDistance(dx, direction) > slop.coerceAtLeast(1f) * 1.15f && abs(dx) > abs(dy) * 1.2f

    fun progress(dx: Float, width: Float, direction: Direction): Float {
        if (!dx.isFinite() || !width.isFinite() || width <= 0f) return 0f
        return (forwardDistance(dx, direction) / width).coerceIn(0f, 1f)
    }

    /**
     * Root-Cause Fix for "Swipe Bounces Back Multiple Times Before Entering":
     * Previously, if `abs(speed) <= flingThreshold` (e.g. a medium swipe or when `mFlingThresholdVelocity`
     * on ColorOS 17 is very high, ~1500+ px/s), it fell back to `distance > width * 0.4f` (40% of screen width!).
     * A natural single-thumb swipe across the screen is typically 22%–35% of screen width, so if the user's
     * release velocity was slightly below `mFlingThresholdVelocity`, it bounced back (`complete = false`)
     * over and over until they swiped extra hard or extra far!
     * Now:
     * 1. We cap the effective fling threshold to a responsive range and require `speed > 0f`.
     * 2. As long as the user doesn't fling backward (`speed >= -effectiveFling * 0.35f`), a swipe distance of
     *    `width * 0.22f` (22% of screen width) completes the transition smoothly on the first try.
     */
    /**
     * Root-Cause Fix for Log `14:33:16.972 ~ 14:33:19.107` (consecutive Enter swipes settling to `visible=false`):
     * On a 1440p screen (`width ~ 1264-1440px`), `effectiveFling` was clamped to `750 px/s` while the distance
     * fallback was `width * 0.22f` (~300px). A natural single-thumb flick of 80-250px with release velocity
     * 220-700 px/s fell below BOTH thresholds and bounced back!
     * Now:
     * 1. Any forward flick (`distance > 16f`) with forward speed >= `220f` px/s completes immediately.
     * 2. Any drag past `width * 0.14f` (~180px) completes as long as the user didn't actively flick backward (`speed >= -200f`).
     */
    fun shouldComplete(dx: Float, width: Float, velocity: Float, direction: Direction, flingThreshold: Float): Boolean {
        if (!dx.isFinite() || !width.isFinite() || width <= 0f || !velocity.isFinite()) return false
        val distance = forwardDistance(dx, direction)
        val speed = forwardDistance(velocity, direction)
        val effectiveFling = flingThreshold.coerceIn(140f, 260f)
        if (distance > 16f && speed >= effectiveFling) return true
        if (speed < -effectiveFling * 0.8f) return false
        return distance > width * 0.14f
    }

    data class Offsets(val workspace: Float, val apps: Float)

    fun offsets(fraction: Float, width: Float, direction: Direction): Offsets {
        val progress = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val distance = width.takeIf { it.isFinite() && it > 0f } ?: 0f
        if (distance == 0f) return Offsets(0f, 0f)
        val open = if (direction == Direction.Enter) progress else 1f - progress
        return Offsets(if (open == 0f) 0f else -distance * open, distance * (1f - open))
    }

    fun settleDuration(nativeDuration: Int): Long = nativeDuration.coerceIn(120, 420).toLong()

    const val PULL_TO_SEARCH_DP = 52

    fun pullToSearchThresholdPx(density: Float): Int {
        val scale = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        return (PULL_TO_SEARCH_DP * scale).roundToInt().coerceAtLeast(1)
    }

    fun shouldOpenPullSearch(pullPx: Int, thresholdPx: Int): Boolean =
        pullPx >= thresholdPx.coerceAtLeast(1)
}
