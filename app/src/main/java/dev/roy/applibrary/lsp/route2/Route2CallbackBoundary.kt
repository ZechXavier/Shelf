package dev.roy.applibrary.lsp.route2

/** The exception and dispatch boundary around an optional Shelf callback, not a Launcher state machine. */
internal object Route2CallbackBoundary {
    internal data class Stream(val downTime: Long, val deviceId: Int, val source: Int)

    /** A fresh DOWN can retire the previous stream only on the same device/input source. */
    fun supersedes(old: Stream?, incoming: Stream, freshDown: Boolean): Boolean =
        freshDown && old != null && old.deviceId == incoming.deviceId && old.source == incoming.source

    /** A detached recognizer may drain exactly the stream for which native received CANCEL. */
    fun drains(old: Stream?, incoming: Stream, freshDown: Boolean): Boolean =
        !freshDown && old != null && old == incoming

    fun sideEffect(report: (Throwable) -> Unit, action: () -> Unit) {
        try { action() } catch (failure: Throwable) {
            if (!recoverable(failure)) throw failure
            record(report, failure)
        }
    }

    /** Original event is never dispatched after a synthetic CANCEL, even when CANCEL throws or
     * the adapter loses its session reentrantly. A failure from the OEM is not a Shelf failure. */
    fun dispatch(
        wasClaimed: Boolean,
        native: (cancel: Boolean) -> Boolean,
        route: (cancelNative: () -> Unit) -> Boolean,
        onAdapterFailure: (Throwable, claimed: Boolean) -> Unit,
    ): Boolean {
        var cancelAttempted = false
        var nativeFailure: Throwable? = null
        val used = try {
            route {
                check(!wasClaimed && !cancelAttempted) { "Native input already cancelled" }
                cancelAttempted = true
                try { native(true) } catch (failure: Throwable) {
                    nativeFailure = failure
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            if (!recoverable(failure)) throw failure
            if (failure !== nativeFailure) record({ onAdapterFailure(it, wasClaimed || cancelAttempted) }, failure)
            false
        }
        nativeFailure?.let { throw it }
        return if (wasClaimed || cancelAttempted || used) true else native(false)
    }

    private fun record(report: (Throwable) -> Unit, failure: Throwable) {
        try { report(failure) } catch (reportFailure: Throwable) {
            if (!recoverable(reportFailure)) throw reportFailure
        }
    }

    private fun recoverable(failure: Throwable) = failure is Exception || failure is LinkageError
}
