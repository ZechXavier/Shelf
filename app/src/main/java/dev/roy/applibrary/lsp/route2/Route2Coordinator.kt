package dev.roy.applibrary.lsp.route2

/** Content selection is independent of the host's ALL_APPS navigation state. */
internal enum class EntryOrigin {
    NativeDrawer,
    Library,
}

/** These must be the host's original single instances throughout one window session. */
internal class NativeSurface(
    val container: Any,
    val controller: Any,
    val store: Any,
) {
    fun hasSameIdentity(other: NativeSurface): Boolean =
        container === other.container && controller === other.controller && store === other.store
}

/** Token identity, rather than its diagnostic number, authorizes a completion. */
internal class TransitionToken internal constructor(val number: Long)

internal enum class ReleaseReason {
    Cancelled,
    PreparationFailed,
    CommitFailed,
    HostOperationFailed,
    HostReplaced,
    NativeExit,
    Overview,
    Disabled,
    ConfigurationChanged,
    Destroyed,
}

/**
 * A main-thread adapter implements this port using one native container/controller/store.
 *
 * prepare initializes the requested content with zero preview progress. prepare and commit may
 * complete synchronously or asynchronously through the coordinator's token-bearing callbacks.
 * cancel stops this token's pending work. release rolls back all writes belonging to this token,
 * including a partially failed prepare, and must not change a later host owner. It releases
 * the original acquired objects even if currentSurface now reports replacement instances.
 * Reading currentSurface must be side-effect free. Asynchronous host work must check its token
 * or stop on cancel before applying further writes.
 *
 * This port does not add LauncherState values or rewrite system Home/overview decisions.
 */
internal interface Route2Host {
    val currentSurface: NativeSurface

    fun prepare(token: TransitionToken, origin: EntryOrigin)
    fun preview(token: TransitionToken, progress: Float)
    fun commit(token: TransitionToken)
    fun cancel(token: TransitionToken)
    fun release(token: TransitionToken, reason: ReleaseReason)
}

/**
 * One window session's content transaction. All calls and callbacks must use the host UI thread.
 * The adapter must forward the token received by prepare/commit, never a latest-token lookup.
 */
internal class Route2Coordinator(
    private val host: Route2Host,
    private val surface: NativeSurface,
) {
    enum class Phase {
        Idle,
        Preparing,
        Preview,
        Committing,
        Visible,
        Unavailable,
    }

    private class Transaction(
        val token: TransitionToken,
        val origin: EntryOrigin,
        var phase: Phase = Phase.Preparing,
        var progress: Float = 0f,
    )

    private class Cleanup(
        val token: TransitionToken,
        val reason: ReleaseReason,
        val cancel: Boolean,
    )

    private var transaction: Transaction? = null
    private var sequence = 0L
    private var enabled = true
    private var unavailable = false
    private var inHostCall = false
    private var releasing = false
    private var pendingCleanup: Cleanup? = null

    val phase: Phase
        get() = if (unavailable) Phase.Unavailable else transaction?.phase ?: Phase.Idle

    val origin: EntryOrigin?
        get() = transaction?.origin

    val currentToken: TransitionToken?
        get() = transaction?.token

    /** A failed release leaves the native state uncertain. Recreate the session after recovery. */
    var lastHostFailure: Throwable? = null
        private set

    fun begin(origin: EntryOrigin): TransitionToken? {
        if (!enabled || unavailable || transaction != null || inHostCall || releasing) return null
        if (!validateSurface()) return null
        val next = Transaction(TransitionToken(++sequence), origin)
        transaction = next
        val dispatched = callHost { host.prepare(next.token, origin) }
        return next.token.takeIf { dispatched && transaction === next }
    }

    fun onPrepared(token: TransitionToken, success: Boolean): Boolean {
        val current = matching(token, Phase.Preparing) ?: return false
        if (!validateSurface()) return false
        if (success) {
            current.phase = Phase.Preview
        } else {
            finish(ReleaseReason.PreparationFailed)
        }
        return true
    }

    fun preview(token: TransitionToken, progress: Float): Boolean {
        if (inHostCall || releasing || !progress.isFinite()) return false
        val current = matching(token, Phase.Preview) ?: return false
        if (!validateSurface()) return false
        val bounded = progress.coerceIn(0f, 1f)
        if (current.progress == bounded) return true
        current.progress = bounded
        return callHost { host.preview(token, bounded) }
    }

    /** True means the request was dispatched. onCommitted confirms the destination later. */
    fun commit(token: TransitionToken): Boolean {
        if (inHostCall || releasing) return false
        val current = matching(token, Phase.Preview) ?: return false
        if (!validateSurface()) return false
        current.phase = Phase.Committing
        return callHost { host.commit(token) }
    }

    fun onCommitted(token: TransitionToken, success: Boolean): Boolean {
        val current = matching(token, Phase.Committing) ?: return false
        if (!validateSurface()) return false
        if (success) {
            current.phase = Phase.Visible
        } else {
            finish(ReleaseReason.CommitFailed)
        }
        return true
    }

    fun cancel(token: TransitionToken): Boolean {
        if (transaction?.token !== token) return false
        finish(ReleaseReason.Cancelled)
        return true
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) finish(ReleaseReason.Disabled)
    }

    /** Host exits are explicit events supplied by its navigation adapter. */
    fun release(reason: ReleaseReason) {
        if (reason == ReleaseReason.Disabled) enabled = false
        if (reason == ReleaseReason.ConfigurationChanged || reason == ReleaseReason.Destroyed ||
            reason == ReleaseReason.HostReplaced
        ) {
            unavailable = true
        }
        finish(reason)
    }

    private fun matching(token: TransitionToken, phase: Phase): Transaction? =
        transaction?.takeIf { it.token === token && it.phase == phase && !unavailable }

    private fun validateSurface(): Boolean {
        if (unavailable) return false
        val same = try {
            surface.hasSameIdentity(host.currentSurface)
        } catch (failure: Throwable) {
            lastHostFailure = failure
            false
        }
        if (!same) release(ReleaseReason.HostReplaced)
        return same
    }

    private fun callHost(action: () -> Unit): Boolean {
        inHostCall = true
        try {
            action()
            return transaction == null || validateSurface()
        } catch (failure: Throwable) {
            lastHostFailure = failure
            finish(ReleaseReason.HostOperationFailed)
            return false
        } finally {
            inHostCall = false
            drainCleanup()
        }
    }

    private fun finish(reason: ReleaseReason) {
        val current = transaction ?: return
        // Invalidate before calling OEM code. Reentrant and late completions have no authority.
        transaction = null
        pendingCleanup = Cleanup(current.token, reason, cancel = current.phase != Phase.Visible)
        if (!inHostCall) drainCleanup()
    }

    private fun drainCleanup() {
        val cleanup = pendingCleanup ?: return
        pendingCleanup = null
        releasing = true
        try {
            if (cleanup.cancel) {
                try {
                    host.cancel(cleanup.token)
                } catch (failure: Throwable) {
                    lastHostFailure = failure
                    unavailable = true
                }
            }
            try {
                host.release(cleanup.token, cleanup.reason)
            } catch (failure: Throwable) {
                lastHostFailure = failure
                unavailable = true
            }
        } finally {
            releasing = false
        }
    }
}
