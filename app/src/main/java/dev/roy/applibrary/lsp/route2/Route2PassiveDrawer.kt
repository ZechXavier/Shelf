package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.common.TerminalGesture

/** Connects the passive recognizer to a single lab request. Not installed as a touch hook.
 * Callers snapshot real input before dispatch, and read eligibility only after original returns.
 * One arm permits no more than one request, even after refusal/timeout/failure. */
internal class Route2PassiveDrawer(
    private val gesture: TerminalGesture,
    private val host: Route2DrawerCommit.Host,
    private val hostIdentity: Any,
    private val onFailure: (Throwable) -> Unit,
) {
    private var processing = false
    private var delivery = 0L
    private var armed = true
    private var observation: Route2DrawerCommit? = null
    private var request: Route2DrawerCommit.Request? = null

    val phase: Route2DrawerCommit.Phase? get() = observation?.phase
    val failure: Route2DrawerCommit.Failure? get() = observation?.failure

    fun <T> dispatch(
        sample: TerminalGesture.Sample,
        eligibility: () -> TerminalGesture.Eligibility?,
        original: () -> T,
    ): T {
        val seen = ++delivery
        if (processing) {
            // A reentrant dispatch makes order unprovable. Cancel only the observer, not the OEM stream.
            gesture.reset()
            observation?.close()
            request = null
            return deliver(original)
        }
        processing = true
        try {
            val result = deliver(original)
            if (armed && delivery == seen) Route2CallbackBoundary.sideEffect({ fault ->
                disarm()
                onFailure(fault)
            }) {
                val stamp = when (sample.action) {
                    TerminalGesture.Action.Down, TerminalGesture.Action.Up -> eligibility()?.takeIf { it.host === hostIdentity }
                    else -> null
                }
                if (!armed || delivery != seen) return@sideEffect
                val qualified = gesture.observeAfterDispatch(sample, stamp) ?: return@sideEffect
                armed = false // Reentrant or subsequent input can never authorize a second call.
                val attempt = Route2DrawerCommit(host)
                observation = attempt
                val next = attempt.prepare(expectedWindow = qualified.eligibility.window,
                    expectedSequence = qualified.eligibility.sequence,
                    expectedModeIdentity = qualified.eligibility.modeIdentity) ?: return@sideEffect
                request = next
                if (delivery != seen) {
                    attempt.close()
                } else {
                    attempt.commit(next, Route2DrawerCommit.Terminal.EnterAfterOriginalReturned) {
                        val fresh = eligibility()
                        delivery == seen && fresh != null && qualified.eligibility.matches(fresh)
                    }
                }
            }
            return result
        } finally {
            processing = false
        }
    }

    private fun <T> deliver(original: () -> T): T = try {
        original()
    } catch (failure: Throwable) {
        disarm()
        throw failure
    }

    /** External focus/config/enable loss invalidates this arm. No owner is transferred to Shelf. */
    fun disarm() {
        armed = false
        gesture.reset()
        observation?.close()
        request = null
    }

    /** Lab owner calls at the bounded request deadline; no reset, replay or recovery animation. */
    fun expire() {
        val token = request ?: return
        request = null
        observation?.timeout(token)
    }
}
