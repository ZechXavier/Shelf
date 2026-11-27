package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.common.WorkspaceEdgeRead
import dev.roy.applibrary.lsp.common.terminalSample

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup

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
    private val edgeRead = WorkspaceEdgeRead(workspace)
    private val config = ViewConfiguration.get(a)
    private val observer = Route2PassiveDrawer(
        TerminalGesture(config.scaledTouchSlop.toFloat().coerceAtLeast(1f),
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
        val sample = try { terminalSample(event) } catch (_: Exception) {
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

    private fun eligibility(sample: TerminalGesture.Sample): TerminalGesture.Eligibility? {
        val e = host.evidence()
        if (!stableNormal(e) || initial.window !== e.window || initial.modeIdentity !== e.modeIdentity ||
            !initial.surface.hasSameIdentity(e.surface) || api.workspace.invoke(a) !== workspace) return null
        val edge = edgeRead.read(a.window.decorView, sample.takeIf { it.action == TerminalGesture.Action.Down }) ?: return null
        return TerminalGesture.Eligibility(e.window, host, edge.screen, edge.bounds, edge.rtl, e.sequence, e.modeIdentity)
    }

    private class WorkspaceApi(val workspace: java.lang.reflect.Method)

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
