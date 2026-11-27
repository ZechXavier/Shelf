package dev.roy.applibrary.lsp.common

import android.appwidget.AppWidgetHostView
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import dev.roy.applibrary.lsp.screenVisibleRect

/** Plain values from a real MotionEvent; never copy, mutate or recycle the OEM event. */
internal fun terminalSample(event: MotionEvent): TerminalGesture.Sample? {
    if (event.source != InputDevice.SOURCE_TOUCHSCREEN) return null
    val action = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> TerminalGesture.Action.Down
        MotionEvent.ACTION_MOVE -> TerminalGesture.Action.Move
        MotionEvent.ACTION_UP -> TerminalGesture.Action.Up
        MotionEvent.ACTION_CANCEL -> TerminalGesture.Action.Cancel
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> TerminalGesture.Action.PointerChange
        else -> return null
    }
    val count = event.pointerCount
    val finger = count == 1 && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
    return TerminalGesture.Sample(action, event.downTime, event.eventTime, event.deviceId, event.source,
        if (finger) event.getPointerId(0) else -1, count,
        if (finger) event.rawX else Float.NaN, if (finger) event.rawY else Float.NaN)
}

/** Read-only paging/geometry. Host state and authority to open a surface are separate checks. */
internal class WorkspaceEdgeRead(private val workspace: ViewGroup) {
    private val kind = workspace.javaClass
    private val page = kind.getMethod("getCurrentPage")
    private val next = kind.getMethod("getNextPage")
    private val count = kind.getMethod("getPageCount")
    private val panels = kind.getMethod("getPanelCount")
    private val switching = kind.getMethod("isSwitchingState")
    private val paging = kind.getMethod("isPageInTransition")
    private val screenId = kind.getMethod("getScreenIdForPageIndex", Int::class.javaPrimitiveType)
    private val scrollForPage = kind.getMethod("getScrollForPage", Int::class.javaPrimitiveType)

    data class Edge(val screen: Long, val bounds: TerminalGesture.Bounds, val rtl: Boolean)

    fun read(decor: View, down: TerminalGesture.Sample? = null): Edge? {
        if (!workspace.isShown || !workspace.isAttachedToWindow || workspace.rootView !== decor ||
            workspace.windowToken == null || workspace.windowToken !== decor.windowToken) return null
        val before = settledPage() ?: return null
        val bounds = allowedBounds(decor) ?: return null
        if (down != null && (!bounds.contains(down.x, down.y) || !nativeTouchIsSimple(down.x, down.y))) return null
        if (settledPage() != before) return null
        return Edge(before.screen.toLong(), bounds, before.rtl)
    }

    private data class Page(val index: Int, val screen: Int, val scroll: Int, val rtl: Boolean)

    private fun settledPage(): Page? {
        if (switching.invoke(workspace) != false || paging.invoke(workspace) != false) return null
        val current = page.invoke(workspace) as? Int ?: return null
        val pageCount = count.invoke(workspace) as? Int ?: return null
        val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = workspace.scrollX
        if (current !in 0 until pageCount || !TerminalGesture.isSettledEdge(current,
                next.invoke(workspace) as? Int ?: return null, pageCount, panels.invoke(workspace) as? Int ?: return null,
                rtl, x, scrollForPage.invoke(workspace, current) as? Int ?: return null)) return null
        val screen = screenId.invoke(workspace, current) as? Int ?: return null
        return Page(current, screen, x, rtl).takeIf { screen >= 0 }
    }

    private fun allowedBounds(decor: View): TerminalGesture.Bounds? {
        val d = decor.screenVisibleRect() ?: return null
        val w = workspace.screenVisibleRect() ?: return null
        val insets = decor.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.systemGestures() or WindowInsets.Type.mandatorySystemGestures() or WindowInsets.Type.displayCutout()) ?: return null
        val density = decor.resources.displayMetrics.density
        if (!density.isFinite() || density <= 0f) return null
        return EdgeSafeArea.intersect(
            TerminalGesture.Bounds(d.left.toFloat(), d.top.toFloat(), d.right.toFloat(), d.bottom.toFloat()),
            TerminalGesture.Bounds(w.left.toFloat(), w.top.toFloat(), w.right.toFloat(), w.bottom.toFloat()),
            insets.left, insets.top, insets.right, insets.bottom, density,
        )
    }

    /** Examine a bounded tree only on DOWN. Preserve widgets and nested horizontal scrolling. */
    private fun nativeTouchIsSimple(x: Float, y: Float): Boolean {
        var budget = 96
        fun safeTree(view: View, depth: Int): Boolean {
            if (depth > 16 || --budget < 0) return false
            if (!view.isShown || view.screenVisibleRect()?.contains(x.toInt(), y.toInt()) != true) return true
            if (view !== workspace && (view is AppWidgetHostView || view.canScrollHorizontally(-1) || view.canScrollHorizontally(1))) return false
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                val child = view.getChildAt(i) ?: return false
                if (!safeTree(child, depth + 1)) return false
            }
            return true
        }
        return safeTree(workspace, 0)
    }
}
