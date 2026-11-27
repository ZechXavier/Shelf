package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture

/** First entry experiment: observe a complete native gesture, then prepare a Shelf surface.
 * This is a main-thread seam, not an OEM hook. The adapter supplies a fresh eligibility
 * snapshot only for the exact idle standard-mode workspace with reserved areas excluded.
 * It must retire this seam on native window/navigation invalidation; no event is consumed. */
internal class Route3TerminalEntry(
    private val gesture: TerminalGesture,
    private val session: Route3Session,
) {
    private class Pending(val token: Route3Session.Token, val source: TerminalGesture.Eligibility)
    private var pending: Pending? = null
    private var processing = false
    private var serial = 0L
    private var closed = false
    private var attempted = false
    var lastFailure: Throwable? = null
        private set

    val pendingToken: Route3Session.Token? get() = pending?.token?.takeIf { session.token === it }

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
                if (sample?.action == TerminalGesture.Action.Down) cancelPending()
                if (attempted || sample == null) return@optional
                val stamp = when (sample.action) {
                    TerminalGesture.Action.Down, TerminalGesture.Action.Up -> eligibility()
                    else -> null
                }
                if (closed || serial != observed) return@optional
                val qualified = gesture.observeAfterDispatch(sample, stamp?.takeIf { session.canAuthorizeEntry(it.window) }) ?: return@optional
                attempted = true // Laboratory arm is one-shot, including refused preparation.
                val source = qualified.eligibility
                val ticket = session.authorizeEntry(source.window) ?: return@optional
                val token = session.begin(source.window, ticket, hostIdle = true) ?: return@optional
                if (closed || serial != observed) session.cancel(token) else pending = Pending(token, source)
            }
            return result
        } finally { processing = false }
    }

    /** Invoke only after the attached Shelf preview has layout and the adapter confirmed the
     * native terminal handoff. The later onCommitted callback must still verify the surface. */
    fun commitPrepared(token: Route3Session.Token, inputHandoffVerified: Boolean, eligibility: () -> TerminalGesture.Eligibility?): Boolean {
        val request = pending?.takeIf { it.token === token } ?: return false
        if (!inputHandoffVerified || closed || processing || session.phase != Route3Session.Phase.Preview || session.token !== token) return false
        val observed = serial
        processing = true
        try {
            var committed = false
            optional {
                fun stillEligible(): Boolean {
                    val fresh = eligibility() ?: return false
                    return !closed && serial == observed && pending === request && session.token === token && request.source.matches(fresh)
                }
                if (!stillEligible() || !session.preview(token, 1f) || !stillEligible()) return@optional
                committed = session.commit(token)
            }
            if (!committed || closed || serial != observed) {
                if (pending === request) pending = null
                session.revokeEntry(token)
                return false
            }
            if (session.phase == Route3Session.Phase.Visible) pending = null
            return true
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

    private fun cancelPending() {
        val request = pending ?: return
        pending = null
        session.cancel(request.token)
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
