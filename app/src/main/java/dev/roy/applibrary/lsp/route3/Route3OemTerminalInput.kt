package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.common.WorkspaceEdgeRead
import dev.roy.applibrary.lsp.common.terminalSample

/** Uninstalled standard-mode input adapter. A future integration must call this around original
 * dispatch and separately deliver focus/pause/overview/configuration loss to close + session.
 * No motion is consumed, no OEM state is written, and no Home proof is fabricated here. */
internal class Route3OemTerminalInput private constructor(
    activity: Activity,
    private val host: Route3StandardHostRead,
    baseline: Route3StandardHostRead.Evidence,
    session: Route3Session,
) {
    private val decor = activity.window.decorView
    private val edge = WorkspaceEdgeRead(baseline.workspace)
    private val handler = Handler(Looper.getMainLooper())
    private val observer = ViewConfiguration.get(activity).let { config ->
        Route3TerminalEntry(TerminalGesture(config.scaledTouchSlop.toFloat().coerceAtLeast(1f),
            config.scaledMinimumFlingVelocity.toFloat().coerceAtLeast(1f)), session, SystemClock::uptimeMillis,
            Route3TerminalEntry.Alarms { deadline, expire ->
                val work = Runnable(expire)
                if (handler.postAtTime(work, deadline)) Route3TerminalEntry.CancelAlarm { handler.removeCallbacks(work) }
                else null
            })
    }

    val pendingToken: Route3Session.Token? get() = observer.pendingToken

    fun dispatch(event: MotionEvent, original: () -> Boolean): Boolean {
        if (Looper.myLooper() !== Looper.getMainLooper()) return original()
        val sample = try { terminalSample(event) } catch (_: Exception) {
            close()
            return original()
        } catch (_: LinkageError) {
            close()
            return original()
        }
        // Even unknown/non-touch events pass through the seam so synchronous reentry invalidates
        // the in-flight observation. Neither event nor original callback is retained.
        return observer.dispatch(sample, { evidence(sample?.takeIf { it.action == TerminalGesture.Action.Down }) }, original)
    }

    fun commitPrepared(token: Route3Session.Token, inputHandoffVerified: Boolean, ready: () -> Boolean): Boolean {
        checkMain()
        return observer.commitPrepared(token, inputHandoffVerified, ready) { evidence() }
    }

    private fun evidence(down: TerminalGesture.Sample? = null): TerminalGesture.Eligibility? {
        val before = host.read() ?: return null
        val page = edge.read(decor, down) ?: return null
        val after = host.read() ?: return null
        if (!before.sameOwnerAndSequence(after)) return null
        return TerminalGesture.Eligibility(after.window, after.slot, page.screen, page.bounds, page.rtl, after.sequence, after.modeIdentity)
    }

    fun close() {
        checkMain()
        observer.retire()
    }

    companion object {
        /** Only after explicit setup for a lab window. No APK entrypoint currently calls this. */
        fun bindForLab(activity: Activity, host: Route3StandardHostRead, session: Route3Session): Route3OemTerminalInput? {
            checkMain()
            return try {
                val baseline = host.read() ?: return null
                val decor = activity.window.decorView
                if (decor.windowToken !== baseline.window || baseline.slot.rootView !== decor ||
                    baseline.workspace.rootView !== decor) return null
                if (!session.canAuthorizeEntry(baseline.window)) return null
                Route3OemTerminalInput(activity, host, baseline, session)
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }

        private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    }
}
