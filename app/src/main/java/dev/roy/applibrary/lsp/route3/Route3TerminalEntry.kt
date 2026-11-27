package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture

/** First entry experiment: observe a complete native gesture, then prepare a Shelf surface.
 * This is a main-thread seam, not an OEM hook. The adapter supplies a fresh eligibility
 * snapshot only for the exact idle standard-mode workspace with reserved areas excluded.
 * It must retire this seam on native window/navigation invalidation; no event is consumed. */
internal class Route3TerminalEntry(
    private val gesture: TerminalGesture,
    private val session: Route3Session,
    private val clock: () -> Long,
    private val alarms: Alarms,
    private val handoffWindowMs: Long = 750L,
) {
    fun interface CancelAlarm { fun cancel() }
    fun interface Alarms {
        /** UI-thread callback at or after the absolute deadline in the clock's time domain. */
        fun at(deadline: Long, expire: () -> Unit): CancelAlarm?
    }

    private class Pending(val handoff: Route3TerminalHandoff, val started: Long, val deadline: Long) {
        val token get() = handoff.token
        val source get() = handoff.eligibility
        var alarm: CancelAlarm? = null
        fun acceptsTime(now: Long) = now >= started && now < deadline
    }

    init { require(handoffWindowMs > 0) }
    private var pending: Pending? = null
    private var processing = false
    private var serial = 0L
    private var closed = false
    private var attempted = false
    var lastFailure: Throwable? = null
        private set

    val pendingHandoff: Route3TerminalHandoff? get() = pending?.takeIf { session.token === it.token }?.handoff
    val pendingToken: Route3Session.Token? get() = pendingHandoff?.token

    /** Call with a primitive snapshot of the real input. Never call eligibility or Shelf code
     * before original returns normally. Preserve the original value even when Shelf fails. */
    fun <T> dispatch(sample: TerminalGesture.Sample?, eligibility: () -> TerminalGesture.Eligibility?, original: () -> T): T {
        if (closed) return original()
        val observed = ++serial
        if (processing) {
            gesture.reset()
            return original()
        }
        processing = true
        try {
            val result = try {
                original()
            } catch (failure: Throwable) {
                // Disable this observer without replacing the OEM's original exception.
                try { retire() } catch (cleanup: Throwable) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
            if (closed || serial != observed) return result
            optional {
                when (sample?.action) {
                    TerminalGesture.Action.Down, TerminalGesture.Action.Cancel, TerminalGesture.Action.PointerChange -> cancelPending()
                    else -> Unit
                }
                if (attempted || sample == null) return@optional
                val stamp = when (sample.action) {
                    TerminalGesture.Action.Down, TerminalGesture.Action.Up -> eligibility()
                    else -> null
                }
                if (closed || serial != observed) return@optional
                val qualified = gesture.observeAfterDispatch(sample, stamp?.takeIf { session.canAuthorizeEntry(it.window) }) ?: return@optional
                attempted = true // Laboratory arm is one-shot, including refused preparation.
                val source = qualified.eligibility
                val started = clock()
                if (started < 0 || started > Long.MAX_VALUE - handoffWindowMs) return@optional
                val ticket = session.authorizeEntry(source.window) ?: return@optional
                val token = session.begin(source.window, ticket, hostIdle = true) ?: return@optional
                if (closed || serial != observed) session.cancel(token) else {
                    val handoff = Route3TerminalHandoff(token, source, Route3TerminalHandoff.StreamEnd.fromUp(sample))
                    arm(Pending(handoff, started, started + handoffWindowMs))
                    if (closed || serial != observed) cancelPending()
                }
            }
            return result
        } finally { processing = false }
    }

    /** Layout and terminal handoff are separate. A synchronous commit must complete before the
     * deadline; the alarm is a cleanup trigger, not a substitute for checking the clock. */
    fun commitPrepared(observation: Route3TerminalHandoff.Observation,
                       ready: () -> Boolean = { true }, eligibility: () -> TerminalGesture.Eligibility?): Boolean {
        val request = pending?.takeIf { it.handoff === observation.request } ?: return false
        val token = request.token
        if (closed || processing || session.phase != Route3Session.Phase.Preview || session.token !== token) return false
        // An unrelated result cannot cancel or complete this gesture. A matching native owner
        // reporting takeover/cancellation does cancel immediately, without waiting for layout.
        if (!request.handoff.identifies(observation)) return false
        if (observation.outcome != Route3TerminalHandoff.Outcome.ReleasedToWorkspace) {
            if (observation.outcome != Route3TerminalHandoff.Outcome.Unknown) cancelPending()
            return false
        }
        val observed = serial
        processing = true
        try {
            fun current() = request.acceptsTime(clock()) && !closed && serial == observed && pending === request && session.token === token
            var committed = false
            var waitingForLayout = false
            optional {
                fun stillEligible() = current() && eligibility()?.let(request.source::matches) == true && current()
                if (!current()) return@optional
                waitingForLayout = !ready() && current()
                if (waitingForLayout) return@optional
                if (!stillEligible() || !session.preview(token, 1f) || !stillEligible()) return@optional
                committed = session.commit(token) && session.phase == Route3Session.Phase.Visible && current()
            }
            if (waitingForLayout) return false
            if (pending === request) clear(request)
            val kept = committed && !closed && serial == observed && session.token === token && session.phase == Route3Session.Phase.Visible
            if (!kept) session.revokeEntry(token)
            return kept
        } finally { processing = false }
    }

    /** Withdraws only pending Shelf effects. The owner separately reports system navigation and
     * window lifecycle to the session so an already committed page is also released. */
    fun retire() {
        closed = true
        serial++
        gesture.reset()
        cancelPending()
    }

    private fun arm(request: Pending) {
        pending = request
        if (!request.acceptsTime(clock())) {
            cancelPending()
            return
        }
        // Treat an early callback as invalid scheduling, not as an invitation to retry. A stale
        // runnable cannot touch a new token even if the scheduler missed its cancellation.
        val alarm = alarms.at(request.deadline) { if (pending === request) cancelPending() }
        if (pending !== request) {
            cancelAlarm(alarm)
        } else if (alarm == null) {
            cancelPending()
        } else {
            request.alarm = alarm
            if (!request.acceptsTime(clock()) || session.token !== request.token) cancelPending()
        }
    }

    private fun clear(request: Pending) {
        pending = null
        val alarm = request.alarm
        request.alarm = null
        cancelAlarm(alarm)
    }

    private fun cancelAlarm(alarm: CancelAlarm?) {
        try { alarm?.cancel() } catch (failure: Exception) {
            lastFailure = failure
        } catch (failure: LinkageError) {
            lastFailure = failure
        }
    }

    private fun cancelPending() {
        val request = pending ?: return
        clear(request)
        session.revokeEntry(request.token)
    }

    private inline fun optional(action: () -> Unit) {
        try { action() } catch (failure: Exception) {
            lastFailure = failure
            retire()
        } catch (failure: LinkageError) {
            lastFailure = failure
            retire()
        }
    }
}
