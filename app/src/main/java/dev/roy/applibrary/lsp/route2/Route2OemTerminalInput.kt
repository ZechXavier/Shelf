package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import dev.roy.applibrary.lsp.screenVisibleRect

/** Android binding for an explicitly armed test window. No hook or startup registration lives
 * here. Every original touch reaches the OEM unchanged; only the observed UP may request opening. */
internal class Route2OemTerminalInput private constructor(
    private val a: Activity,
    private val host: Route2OemDrawerPort,
    private val initial: Route2DrawerCommit.Evidence,
    private val api: WorkspaceApi,
    onFailure: (Throwable) -> Unit,
) {
    private val workspace = api.workspace.invoke(a) as ViewGroup
    private val config = ViewConfiguration.get(a)
    private val observer = Route2PassiveDrawer(
        Route2TerminalGesture(config.scaledTouchSlop.toFloat().coerceAtLeast(1f),
            config.scaledMinimumFlingVelocity.toFloat().coerceAtLeast(1f)), host, host, onFailure,
    )
    private val ui = Handler(Looper.getMainLooper())
    private val expire = Runnable { observer.expire() }
    private var deadlinePosted = false
    private var closed = false

    val phase get() = observer.phase
    val failure get() = observer.failure

    fun dispatch(event: MotionEvent, original: () -> Boolean): Boolean {
        if (closed || Looper.myLooper() !== Looper.getMainLooper()) return original()
        val sample = try { sample(event) } catch (_: Exception) {
            close()
            return original()
        } catch (_: LinkageError) {
            close()
            return original()
        } ?: return original()
        val consumed = observer.dispatch(sample, { eligibility(sample) }, original)
        when (observer.phase) {
            Route2DrawerCommit.Phase.Awaiting, Route2DrawerCommit.Phase.Started -> if (!deadlinePosted) {
                deadlinePosted = true
                // A diagnostic deadline only; it never changes OEM animation or navigation.
                if (!ui.postDelayed(expire, 3_000L)) observer.expire()
            }
            Route2DrawerCommit.Phase.Failed, Route2DrawerCommit.Phase.Succeeded -> ui.removeCallbacks(expire)
            else -> Unit
        }
        return consumed
    }

    fun close() {
        check(Looper.myLooper() === Looper.getMainLooper())
        if (closed) return
        closed = true
        ui.removeCallbacks(expire)
        observer.disarm()
    }

    private fun sample(event: MotionEvent): Route2TerminalGesture.Sample? {
        if (event.source != InputDevice.SOURCE_TOUCHSCREEN) return null
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> Route2TerminalGesture.Action.Down
            MotionEvent.ACTION_MOVE -> Route2TerminalGesture.Action.Move
            MotionEvent.ACTION_UP -> Route2TerminalGesture.Action.Up
            MotionEvent.ACTION_CANCEL -> Route2TerminalGesture.Action.Cancel
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> Route2TerminalGesture.Action.PointerChange
            else -> return null
        }
        val count = event.pointerCount
        val finger = count == 1 && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
        // Primitive snapshot before dispatch. Do not allocate, copy or mutate MotionEvent buffers.
        return Route2TerminalGesture.Sample(action, event.downTime, event.eventTime, event.deviceId,
            event.source, if (finger) event.getPointerId(0) else -1, count,
            if (finger) event.rawX else Float.NaN, if (finger) event.rawY else Float.NaN)
    }

    private fun eligibility(sample: Route2TerminalGesture.Sample): Route2TerminalGesture.Eligibility? {
        val e = host.evidence()
        if (!stableNormal(e) || initial.window !== e.window || initial.modeIdentity !== e.modeIdentity ||
            !initial.surface.hasSameIdentity(e.surface) || api.workspace.invoke(a) !== workspace || !workspace.isShown ||
            api.switching.invoke(workspace) != false || api.paging.invoke(workspace) != false) return null
        val current = api.page.invoke(workspace) as Int
        val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val pageCount = api.count.invoke(workspace) as Int
        if (current !in 0 until pageCount || !Route2TerminalGesture.isSettledEdge(current,
                api.next.invoke(workspace) as Int, pageCount, api.panels.invoke(workspace) as Int, rtl,
                workspace.scrollX, api.scrollForPage.invoke(workspace, current) as Int)) return null
        val screen = api.screenId.invoke(workspace, current) as Int
        if (screen < 0) return null
        val bounds = allowedBounds() ?: return null
        if (sample.action == Route2TerminalGesture.Action.Down && !nativeTouchIsSimple(sample.x, sample.y)) return null
        return Route2TerminalGesture.Eligibility(e.window, host, screen.toLong(), bounds, rtl, e.sequence, e.modeIdentity)
    }

    private fun allowedBounds(): Route2TerminalGesture.Bounds? {
        val decor = a.window.decorView
        val d = decor.screenVisibleRect() ?: return null
        val w = workspace.screenVisibleRect() ?: return null
        val insets = decor.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or
            WindowInsets.Type.systemGestures() or WindowInsets.Type.mandatorySystemGestures() or WindowInsets.Type.displayCutout()) ?: return null
        val density = decor.resources.displayMetrics.density
        if (!density.isFinite() || density <= 0f) return null
        return Route2TerminalGesture.Bounds(
            maxOf(w.left, d.left + insets.left).toFloat(), maxOf(w.top, d.top + insets.top).toFloat(),
            minOf(w.right, d.right - insets.right).toFloat(), minOf(w.bottom, d.bottom - maxOf(insets.bottom, (48f * density).toInt())).toFloat(),
        )
    }

    /** Conservatively veto any intersecting Widget/scrollable child; unknown or excessive trees
     * are treated as native-only. This runs once at DOWN, not on MOVE. */
    private fun nativeTouchIsSimple(x: Float, y: Float): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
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

    private class WorkspaceApi(workspaceMethod: java.lang.reflect.Method) {
        val workspace = workspaceMethod
        private val kind = workspaceMethod.returnType
        val page = kind.getMethod("getCurrentPage")
        val next = kind.getMethod("getNextPage")
        val count = kind.getMethod("getPageCount")
        val panels = kind.getMethod("getPanelCount")
        val switching = kind.getMethod("isSwitchingState")
        val paging = kind.getMethod("isPageInTransition")
        val screenId = kind.getMethod("getScreenIdForPageIndex", Int::class.javaPrimitiveType)
        val scrollForPage = kind.getMethod("getScrollForPage", Int::class.javaPrimitiveType)
    }

    companion object {
        /** authorization is explicitly provided per lab window, not inferred from process/PID. */
        fun bindForLab(activity: Activity, authorization: () -> Boolean, onFailure: (Throwable) -> Unit): Route2OemTerminalInput? = runCatching {
            val host = Route2OemDrawerPort.bindForLab(activity, authorization) ?: return null
            val baseline = host.evidence()
            if (!stableNormal(baseline)) return null
            Route2OemTerminalInput(activity, host, baseline, WorkspaceApi(activity.javaClass.getMethod("getWorkspace")), onFailure)
        }.getOrNull()

        private fun stableNormal(e: Route2DrawerCommit.Evidence) = e.activeWindow && e.mode == Route2DrawerCommit.Mode.Drawer &&
            e.state == Route2DrawerCommit.NativeState.Normal && e.stable && e.idle
    }
}
