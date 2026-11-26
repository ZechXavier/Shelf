package dev.roy.applibrary.lsp

import java.util.concurrent.Executor

/** Host lifecycle callbacks may signal status, but must never wait on manager/provider IPC.
 * Keep one outstanding worker and one dirty bit. The caller supplies a background executor. */
internal class DeferredStatus(private val worker: Executor, private val publishLatest: () -> Unit) {
    private var scheduled = false
    private var dirty = false

    fun signal() {
        synchronized(this) {
            dirty = true
            if (scheduled) return
            scheduled = true
        }
        try { worker.execute(::drain) } catch (_: java.util.concurrent.RejectedExecutionException) {
            synchronized(this) { scheduled = false }
        }
    }

    private fun drain() {
        while (true) {
            synchronized(this) {
                if (!dirty) { scheduled = false; return }
                dirty = false
            }
            // Optional telemetry: one failed call must neither block Home nor poison later reports.
            try { publishLatest() } catch (_: Exception) { }
        }
    }
}
