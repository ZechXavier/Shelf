package dev.roy.applibrary.lsp.route3

/** Main-thread ownership for one launcher window generation. Host effects only touch Shelf's own
 * surface. They never invoke Home/overview, launch an app, change OEM state or write host views.
 * Every async completion must echo its original token. A token is an object identity, not a number. */
internal class Route3Session(private val window: Any, private val host: Host) {
    class Token internal constructor()
    class Authorization internal constructor() { internal var used = false }
    enum class Phase { Idle, Preparing, Preview, Committing, Visible, Launching, AwaitingForeground, Away, Returning, Releasing, Unavailable, Disposed }
    enum class Layer { Search, Folder }
    enum class SystemDestination { Home, Overview }
    enum class Navigation { Native, CloseSearch, CloseFolder }
    enum class ReleaseReason { Cancelled, PrepareFailed, CommitFailed, HostFailed, SystemNavigation, Pause, Configuration, Disabled, Disposed }

    interface Host {
        /** May complete synchronously with onPrepared. Partial acquisition belongs to this token. */
        fun prepare(token: Token)
        fun preview(token: Token, progress: Float)
        /** May complete synchronously with onCommitted. */
        fun commit(token: Token)
        /** Stops Shelf-owned pending work, including after partial prepare. */
        fun cancel(token: Token)
        /** Releases Shelf-owned surface and listeners, never restores a captured OEM state. */
        fun release(token: Token, reason: ReleaseReason)
        /** Requests closing only the selected Shelf layer. Completion is acknowledged separately. */
        fun closeLayer(token: Token, layer: Layer)
    }

    private data class Cleanup(val token: Token, val reason: ReleaseReason, val cancel: Boolean)
    private var current: Token? = null
    private var internalPhase = Phase.Idle
    private var enabled = false
    private var firstHomeReady = false
    private var authorization: Authorization? = null
    private var search = false
    private var folder = false
    private var closing: Layer? = null
    private var inHost = false
    private var cleanup: Cleanup? = null
    private var draining = false
    private var windowEnded = false
    var lastFailure: Throwable? = null
        private set

    val phase: Phase get() = internalPhase
    val token: Token? get() = current
    val topLayer: Layer? get() = when { search -> Layer.Search; folder -> Layer.Folder; else -> null }

    /** External independently verified presented Home evidence, for this exact window only.
     * A module-internal assumption, resume, focus or Binder heartbeat is not this evidence.
     * The caller must supply it from the actual verified host integration. This method never
     * opens Shelf and cannot rearm an invalidated window. */
    fun onFirstHomePresented(observedWindow: Any): Boolean {
        if (observedWindow !== window || internalPhase == Phase.Disposed || internalPhase == Phase.Unavailable) return false
        firstHomeReady = true
        return true
    }

    fun setEnabled(value: Boolean) {
        if (internalPhase == Phase.Disposed) return
        enabled = value
        if (!value) {
            authorization = null
            finish(ReleaseReason.Disabled)
        }
    }

    /** Fresh identity issued by the caller for an explicit user entry, not a lifecycle callback.
     * It is consumed once whether preparation succeeds or fails. */
    fun authorizeEntry(observedWindow: Any): Authorization? {
        if (!canAuthorizeEntry(observedWindow)) return null
        return Authorization().also { authorization = it }
    }

    fun canAuthorizeEntry(observedWindow: Any): Boolean = observedWindow === window && enabled && firstHomeReady &&
        internalPhase == Phase.Idle && !inHost && !draining

    /** Non-null means Shelf prepared the request; it does not imply input was claimed or visible.
     * Adapter must claim input only after onPrepared succeeds and native handoff is established. */
    fun begin(observedWindow: Any, ticket: Authorization, hostIdle: Boolean): Token? {
        if (observedWindow !== window || !enabled || !firstHomeReady || !hostIdle ||
            authorization !== ticket || ticket.used || internalPhase != Phase.Idle || inHost || draining) return null
        authorization = null
        ticket.used = true
        val next = Token()
        current = next
        internalPhase = Phase.Preparing
        if (!callHost { host.prepare(next) } || current !== next) return null
        return next
    }

    fun onPrepared(token: Token, success: Boolean): Boolean {
        if (!matches(token, Phase.Preparing)) return false
        if (success) internalPhase = Phase.Preview else finish(ReleaseReason.PrepareFailed)
        return true
    }

    fun preview(token: Token, fraction: Float): Boolean {
        if (!matches(token, Phase.Preview) || inHost || draining || !fraction.isFinite()) return false
        return callHost { host.preview(token, fraction.coerceIn(0f, 1f)) } && current === token && internalPhase == Phase.Preview
    }

    fun commit(token: Token): Boolean {
        if (!matches(token, Phase.Preview) || inHost || draining) return false
        internalPhase = Phase.Committing
        return callHost { host.commit(token) } && current === token
    }

    /** `success` is a verified Shelf surface completion, not an OEM navigation result. */
    fun onCommitted(token: Token, success: Boolean): Boolean {
        if (!matches(token, Phase.Committing)) return false
        if (success) internalPhase = Phase.Visible else finish(ReleaseReason.CommitFailed)
        return true
    }

    fun cancel(token: Token): Boolean {
        if (current !== token || internalPhase !in setOf(Phase.Preparing, Phase.Preview, Phase.Committing)) return false
        finish(ReleaseReason.Cancelled)
        return true
    }

    /** A coordinator may revoke its exact entry even if a synchronous host callback already
     * reported the surface committed. This releases Shelf effects only. */
    fun revokeEntry(token: Token): Boolean {
        if (current !== token) return false
        finish(ReleaseReason.Cancelled)
        return true
    }

    /** Layer visibility is observed after Shelf finishes its own open/close animation. */
    fun layerShown(token: Token, layer: Layer): Boolean {
        if (!matches(token, Phase.Visible) || closing != null) return false
        when (layer) { Layer.Search -> search = true; Layer.Folder -> folder = true }
        return true
    }

    /** Back is consumed only if Shelf accepted responsibility for an actually visible layer.
     * System Home/overview use onSystemDestination and always remain owned by the system. */
    fun back(token: Token): Navigation {
        if (!matches(token, Phase.Visible) || inHost || draining || closing != null) return Navigation.Native
        val layer = topLayer ?: return Navigation.Native
        closing = layer
        if (!callHost { host.closeLayer(token, layer) } || current !== token) return Navigation.Native
        return if (layer == Layer.Search) Navigation.CloseSearch else Navigation.CloseFolder
    }

    fun onLayerClosed(token: Token, layer: Layer, success: Boolean): Boolean {
        if (!matches(token, Phase.Visible) || closing != layer) return false
        closing = null
        if (!success) { finish(ReleaseReason.HostFailed); return true }
        when (layer) { Layer.Search -> search = false; Layer.Folder -> folder = false }
        return true
    }

    /** Observe OEM request/task transitions while this window generation remains uninterrupted.
     * A request accepted by OEM does not mean app foreground. Normal app launch commonly pauses
     * Launcher; onPause disposes this generation, so these callbacks do not implement cross-pause
     * return. That requires an independent non-View business snapshot, a new session and fresh
     * externally verified Home evidence. No such restoration is performed by this class. */
    fun onOemLaunchRequested(token: Token): Boolean {
        if (!matches(token, Phase.Visible) || closing != null || inHost || draining) return false
        internalPhase = Phase.Launching
        return true
    }
    fun onOemLaunchResult(token: Token, accepted: Boolean): Boolean {
        if (!matches(token, Phase.Launching)) return false
        internalPhase = if (accepted) Phase.AwaitingForeground else Phase.Visible
        return true
    }
    fun isDispatchingLaunch(token: Token): Boolean = matches(token, Phase.Launching)

    /** A call may have crossed Binder before throwing. Release the Shelf page and require a new
     * explicit entry; never infer a launch result or retry the system operation. */
    fun onLaunchUncertain(token: Token): Boolean {
        if (!isDispatchingLaunch(token)) return false
        finish(ReleaseReason.HostFailed)
        return true
    }

    /** The adapter correlates this observation to the real task and user; no foreground is inferred
     * from an accepted launch or from an Activity pause. */
    fun onOemForegroundObserved(token: Token): Boolean {
        if (!matches(token, Phase.AwaitingForeground)) return false
        internalPhase = Phase.Away
        return true
    }
    fun onOemReturnStarted(token: Token): Boolean {
        if (!matches(token, Phase.Away)) return false
        internalPhase = Phase.Returning
        return true
    }
    /** Caller supplies actual same-window OEM completion; this does not choose the return target. */
    fun onOemReturnCompleted(token: Token, observedWindow: Any, success: Boolean): Boolean {
        if (!matches(token, Phase.Returning) || observedWindow !== window) return false
        if (success) internalPhase = Phase.Visible else finish(ReleaseReason.HostFailed)
        return true
    }

    fun onSystemDestination(destination: SystemDestination): Navigation {
        // Home and overview always continue through the native path.
        authorization = null
        finish(ReleaseReason.SystemNavigation)
        return Navigation.Native
    }

    /** A pause ends the window generation. Fresh evidence requires a new Route3Session. */
    fun onPause() = endWindow(ReleaseReason.Pause)
    fun onConfigurationChanged() = endWindow(ReleaseReason.Configuration)
    fun dispose() = endWindow(ReleaseReason.Disposed)

    private fun endWindow(reason: ReleaseReason) {
        if (internalPhase == Phase.Disposed) return
        windowEnded = true
        enabled = false
        firstHomeReady = false
        authorization = null
        finish(reason, disposed = true)
        if (current == null && cleanup == null && !draining) internalPhase = Phase.Disposed
    }

    private fun matches(token: Token, expected: Phase) = current === token && internalPhase == expected

    private inline fun callHost(action: () -> Unit): Boolean {
        inHost = true
        try {
            action()
            return true
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            lastFailure = failure
            finish(ReleaseReason.HostFailed)
            return false
        } finally {
            inHost = false
            drainCleanup()
        }
    }

    private fun finish(reason: ReleaseReason, disposed: Boolean = false) {
        val old = current
        current = null // Invalidates token before calling host, even during synchronous reentry.
        authorization = null
        search = false; folder = false; closing = null
        if (old == null) {
            if (disposed && !draining && cleanup == null) internalPhase = Phase.Disposed
            return
        }
        val shouldCancel = internalPhase in setOf(Phase.Preparing, Phase.Preview, Phase.Committing, Phase.Launching, Phase.Returning)
        cleanup = Cleanup(old, reason, shouldCancel)
        internalPhase = if (disposed) Phase.Disposed else Phase.Releasing
        if (!inHost && !draining) drainCleanup()
    }

    private fun drainCleanup() {
        val work = cleanup ?: return
        cleanup = null
        draining = true
        var failed = false
        try {
            if (work.cancel) try { host.cancel(work.token) } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                lastFailure = failure; failed = true
            }
            try { host.release(work.token, work.reason) } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                lastFailure = failure; failed = true
            }
        } finally {
            draining = false
            internalPhase = if (windowEnded) Phase.Disposed else if (failed) Phase.Unavailable else Phase.Idle
        }
    }
}
