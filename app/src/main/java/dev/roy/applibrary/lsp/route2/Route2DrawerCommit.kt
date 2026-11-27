package dev.roy.applibrary.lsp.route2

/** Drawer-mode-only experiment. The caller delivers [Terminal] only AFTER the original OEM
 * terminal dispatch returns. This class neither consumes input nor selects a category/tab.
 * All operations and callbacks use the same host UI thread. One instance permits one request.
 */
internal class Route2DrawerCommit(private val host: Host) {
    enum class Mode { Drawer, Standard, Changing, Unknown }
    enum class NativeState { Normal, AllApps, Other }
    enum class Phase { New, Preparing, Prepared, Registering, Dispatching, Awaiting, Started, Confirming, Succeeded, Failed }
    enum class Failure { Precondition, Reentry, Terminal, Replaced, HostCall, NativeCancelled, NativeSequence, Timeout, Closed }
    enum class Terminal { EnterAfterOriginalReturned, ExitAfterOriginalReturned, Cancelled }

    class Request internal constructor()

    data class Evidence(
        val window: Any,
        val surface: NativeSurface,
        val modeIdentity: Any,
        val mode: Mode,
        val state: NativeState,
        val stable: Boolean,
        val idle: Boolean,
        val activeWindow: Boolean,
        val actualViewVisible: Boolean,
        val sequence: Long = 0,
    )

    /** `attempt` is the non-null native AnimatorSet identity attributed to this exact request.
     * End(null), end without start and cancel-fallback end must be reported as Ambiguous/Cancelled.
     * An observer must not tag all ALL_APPS callbacks with whichever request happens to be latest. */
    data class Event(val request: Request, val attempt: Any, val evidence: Evidence)

    enum class Completion { VerifiedSuccess, Cancelled, Ambiguous }

    fun interface Registration { fun close() }
    interface Listener {
        fun started(event: Event)
        fun completed(event: Event, completion: Completion)
    }
    interface Host {
        fun evidence(): Evidence
        /** Atomically register or throw with no retained listener. Returned handles close once. */
        fun observe(request: Request, listener: Listener): Registration
        /** One host-owned goToState(ALL_APPS, animate) call. A normal return proves no completion.
         * Never reset, retry or switch desktop mode in this method. */
        fun requestEnter(request: Request)
    }

    var phase = Phase.New
        private set
    var failure: Failure? = null
        private set
    private var request: Request? = null
    private var original: Evidence? = null
    private var registration: Registration? = null
    private var attempt: Any? = null
    private var inRequest = false
    private var attempted = false
    private var pendingSuccess = false

    private val listener = object : Listener {
        override fun started(event: Event) {
            if (!matches(event.request)) return
            if (phase != Phase.Dispatching && phase != Phase.Awaiting) {
                fail(Failure.NativeSequence)
                return
            }
            if (!same(event.evidence)) { fail(Failure.Replaced); return }
            if (event.evidence.state != NativeState.AllApps || event.evidence.sequence != expectedSequence()) {
                fail(Failure.NativeSequence); return
            }
            attempt = event.attempt
            phase = Phase.Started
        }

        override fun completed(event: Event, completion: Completion) {
            if (!matches(event.request)) return
            if (completion == Completion.Cancelled) { fail(Failure.NativeCancelled); return }
            if (completion != Completion.VerifiedSuccess) { fail(Failure.NativeSequence); return }
            if (phase != Phase.Started || attempt !== event.attempt) { fail(Failure.NativeSequence); return }
            if (!expanded(event.evidence)) { fail(Failure.Replaced); return }
            // Mark before reading OEM state: a reentrant completion must never recursively confirm.
            phase = Phase.Confirming
            confirm(event.request)
        }
    }

    /** Capture fresh active NORMAL evidence without registering or requesting a transition. */
    fun prepare(expectedWindow: Any? = null, expectedSequence: Long? = null, expectedModeIdentity: Any? = null): Request? {
        if (phase != Phase.New) { fail(Failure.Reentry); return null }
        phase = Phase.Preparing
        val next = Request()
        request = next
        val evidence = try { host.evidence() } catch (_: Exception) {
            fail(Failure.HostCall); return null
        } catch (_: LinkageError) { fail(Failure.HostCall); return null }
        if (!matches(next) || phase != Phase.Preparing) return null
        if (!source(evidence) || (expectedWindow != null && evidence.window !== expectedWindow) ||
            (expectedSequence != null && evidence.sequence != expectedSequence) ||
            (expectedModeIdentity != null && evidence.modeIdentity !== expectedModeIdentity)) {
            fail(Failure.Precondition)
            return null
        }
        original = evidence
        phase = Phase.Prepared
        return next
    }

    /** True means dispatch to the Host port was attempted. Host preflight may still refuse before
     * calling OEM; only request-owned callbacks and postconditions can establish completion. */
    fun commit(token: Request, terminal: Terminal, stillEligible: () -> Boolean = { true }): Boolean {
        if (request !== token || phase == Phase.Failed || phase == Phase.Succeeded) return false
        if (phase != Phase.Prepared) { fail(Failure.Reentry); return false }
        if (terminal != Terminal.EnterAfterOriginalReturned) { fail(Failure.Terminal); return false }
        phase = Phase.Registering
        try {
            if (!freshSource(token)) return false
            val acquired = host.observe(token, listener)
            // observe may reenter before returning the handle. Always close partial acquisition.
            if (!matches(token) || phase != Phase.Registering) {
                try { acquired.close() } catch (_: Exception) { } catch (_: LinkageError) { }
                return false
            }
            registration = acquired
            if (!freshSource(token) || !stillEligible() || !freshSource(token)) {
                fail(Failure.Precondition)
                return false
            }
            phase = Phase.Dispatching
            inRequest = true
            attempted = true
            try { host.requestEnter(token) } finally { inRequest = false }
            if (!matches(token)) return true
            if (pendingSuccess) {
                // A throwing native call must override any inline success callback. We reach this
                // point only if the one native request returned normally.
                pendingSuccess = false
                confirm(token)
            } else if (phase == Phase.Dispatching) {
                phase = Phase.Awaiting
            }
            return true
        } catch (_: Exception) { fail(Failure.HostCall); return attempted }
        catch (_: LinkageError) { fail(Failure.HostCall); return attempted }
    }

    fun timeout(token: Request) { if (matches(token)) fail(Failure.Timeout) }
    fun replaced() { fail(Failure.Replaced) }
    fun close() { fail(Failure.Closed) }

    private fun freshSource(token: Request): Boolean {
        val evidence = host.evidence()
        if (!matches(token)) return false
        if (!same(evidence) || !source(evidence) || evidence.sequence != original?.sequence) { fail(Failure.Replaced); return false }
        return true
    }

    private fun confirm(token: Request) {
        if (!matches(token)) return
        val evidence = try { host.evidence() } catch (_: Exception) {
            fail(Failure.HostCall); return
        } catch (_: LinkageError) { fail(Failure.HostCall); return }
        if (!matches(token) || phase != Phase.Confirming) return
        if (!expanded(evidence)) { fail(Failure.Replaced); return }
        if (inRequest) { pendingSuccess = true; return }
        finish(null)
    }

    private fun source(e: Evidence) = e.mode == Mode.Drawer && e.activeWindow &&
        e.state == NativeState.Normal && e.stable && e.idle
    private fun same(e: Evidence): Boolean = original?.let {
        e.window === it.window && e.surface.hasSameIdentity(it.surface) &&
            e.modeIdentity === it.modeIdentity && e.mode == Mode.Drawer && e.activeWindow
    } == true
    private fun expectedSequence(): Long? = original?.sequence?.let { if (it == Long.MAX_VALUE) null else it + 1 }
    private fun expanded(e: Evidence) = same(e) && e.sequence == expectedSequence() &&
        e.state == NativeState.AllApps && e.stable && e.idle && e.actualViewVisible
    private fun matches(token: Request) = request === token && phase != Phase.Failed && phase != Phase.Succeeded
    private fun fail(reason: Failure) {
        if (phase == Phase.Succeeded || phase == Phase.Failed) return
        finish(reason)
    }
    private fun finish(reason: Failure?) {
        phase = if (reason == null) Phase.Succeeded else Phase.Failed
        failure = reason
        pendingSuccess = false
        attempt = null
        original = null
        request = null
        val old = registration
        registration = null
        try { old?.close() } catch (_: Exception) {
            phase = Phase.Failed; failure = Failure.HostCall
        } catch (_: LinkageError) { phase = Phase.Failed; failure = Failure.HostCall }
    }
}
