package dev.roy.shelf.route3lab

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.common.WorkspaceEdgeRead
import dev.roy.applibrary.lsp.common.terminalSample
import dev.roy.applibrary.lsp.route3.Route3StandardHostRead

/** Opt-in demo observer only. Native owns the entire stream; its return from UP is not proof
 * that asynchronous or system input ownership has been released. All state is main-thread only. */
internal class HostEdgeEntry {
    private data class Stream(
        val activity: Activity,
        val decor: View,
        val host: Route3StandardHostRead,
        val baseline: Route3StandardHostRead.Evidence,
        val edge: WorkspaceEdgeRead,
        val gesture: TerminalGesture,
    ) {
        fun eligibility(down: TerminalGesture.Sample? = null): TerminalGesture.Eligibility? {
            val before = host.read() ?: return null
            if (!baseline.sameOwnerAndSequence(before) || activity.window.peekDecorView() !== decor) return null
            val page = edge.read(decor, down) ?: return null
            val after = host.read() ?: return null
            if (!before.sameOwnerAndSequence(after)) return null
            return TerminalGesture.Eligibility(after.window, after.slot, page.screen, page.bounds, page.rtl,
                after.sequence, after.modeIdentity)
        }
    }

    private var stream: Stream? = null
    private var pending: Runnable? = null
    private var main: Handler? = null
    private var serial = 0L
    private var dispatching = false

    fun dispatch(activity: Activity, event: MotionEvent, original: () -> Any?, open: (Activity) -> Unit): Any? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return original()
        if (dispatching) {
            reset()
            return original()
        }
        dispatching = true
        try {
            val stamp = serial
            val sample = try { terminalSample(event) } catch (_: Exception) { null } catch (_: LinkageError) { null }
            val result = try { original() } catch (failure: Throwable) {
                reset()
                throw failure
            }
            if (stamp == serial) {
                try { observe(activity, sample, open) } catch (_: Exception) { reset() } catch (_: LinkageError) { reset() }
            }
            return result
        } finally { dispatching = false }
    }

    private fun observe(activity: Activity, sample: TerminalGesture.Sample?, open: (Activity) -> Unit) {
        if (pending != null || sample == null || sample.action == TerminalGesture.Action.Cancel ||
            sample.action == TerminalGesture.Action.PointerChange) reset()
        if (sample == null) return
        if (sample.action == TerminalGesture.Action.Down) {
            reset()
            if (sample.pointerCount != 1 || sample.pointerId < 0) return
            val stamp = serial
            val host = Route3StandardHostRead.bindForLab(activity) ?: return
            val baseline = host.read() ?: return
            val decor = activity.window.peekDecorView() ?: return
            val config = ViewConfiguration.get(activity)
            val candidate = Stream(activity, decor, host, baseline, WorkspaceEdgeRead(baseline.workspace),
                TerminalGesture(config.scaledTouchSlop.toFloat().coerceAtLeast(1f),
                    config.scaledMinimumFlingVelocity.toFloat().coerceAtLeast(1f)))
            val eligibility = candidate.eligibility(sample) ?: return
            if (stamp == serial) {
                candidate.gesture.observeAfterDispatch(sample, eligibility)
                stream = candidate
            }
            return
        }
        val candidate = stream ?: return
        if (candidate.activity !== activity) { reset(); return }
        if (sample.action != TerminalGesture.Action.Up) {
            candidate.gesture.observeAfterDispatch(sample)
            return
        }
        val stamp = serial
        val eligibility = candidate.eligibility()
        if (stamp != serial || stream !== candidate) return
        val qualified = candidate.gesture.observeAfterDispatch(sample, eligibility)
        reset()
        if (qualified == null || !fresh(sample.eventTime)) return
        val nextStamp = serial
        val task = Runnable {
            pending = null
            if (nextStamp != serial || !fresh(sample.eventTime)) return@Runnable
            try {
                val current = candidate.eligibility()
                if (nextStamp == serial && current != null && qualified.eligibility.matches(current) &&
                    fresh(sample.eventTime)) open(activity)
            } catch (_: Exception) { reset() } catch (_: LinkageError) { reset() }
        }
        val handler = main ?: Handler(Looper.getMainLooper()).also { main = it }
        pending = task
        if (!handler.post(task)) reset()
    }

    fun reset() {
        serial++
        stream?.gesture?.reset()
        stream = null
        pending?.let { main?.removeCallbacks(it) }
        pending = null
    }

    private fun fresh(eventTime: Long): Boolean {
        val now = SystemClock.uptimeMillis()
        return eventTime > 0 && now >= eventTime && now - eventTime <= 500L
    }
}
