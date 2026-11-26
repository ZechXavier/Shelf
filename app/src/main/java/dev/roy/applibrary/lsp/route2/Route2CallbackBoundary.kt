package dev.roy.applibrary.lsp.route2

/** The exception boundary around an optional Shelf callback, not a Launcher state machine. */
internal object Route2CallbackBoundary {
    fun sideEffect(report: (Throwable) -> Unit, action: () -> Unit) {
        try { action() } catch (failure: Throwable) {
            if (!recoverable(failure)) throw failure
            record(report, failure)
        }
    }

    private fun record(report: (Throwable) -> Unit, failure: Throwable) {
        try { report(failure) } catch (reportFailure: Throwable) {
            if (!recoverable(reportFailure)) throw reportFailure
        }
    }

    private fun recoverable(failure: Throwable) = failure is Exception || failure is LinkageError
}
