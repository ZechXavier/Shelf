package dev.roy.applibrary.lsp.route3.catalog

/** Bounded, no-cache work for visible Shelf rows. Delivery and cancellation belong to the UI
 * owner. Worker callbacks may do platform queries, never mutate a View. */
internal class Route3VisibleIcons<K, V : Any>(
    private val worker: Work,
    private val post: (Runnable) -> Boolean,
    private val load: (K) -> V?,
    private val limit: Int = 32,
) : AutoCloseable {
    fun interface Cancel { fun cancel() }
    interface Work : AutoCloseable {
        fun submit(task: Runnable): Cancel?
    }

    private class Request<V>(val current: () -> Boolean, var result: ((V?) -> Unit)?) {
        @Volatile var cancelled = false
        var work: Cancel? = null
    }

    init { require(limit > 0) }
    @Volatile private var closed = false
    private val active = mutableSetOf<Request<V>>() // Also cleared by the worker if posting fails.

    /** All public operations, and posted results, must run on the same UI dispatcher. A refused
     * request leaves the placeholder in place; no sync load, log, or automatic retry. */
    fun request(key: K, current: () -> Boolean, result: (V?) -> Unit): Cancel? {
        if (closed || !current()) return null
        val next = Request<V>(current, result)
        synchronized(active) {
            if (closed || active.size >= limit) return null
            active += next
        }
        val handle = try {
            worker.submit(Runnable {
                if (next.cancelled) return@Runnable
                val value = try {
                    if (next.current()) load(key) else null
                } catch (_: Exception) { null } catch (_: LinkageError) { null }
                if (!next.cancelled) {
                    val posted = try { post(Runnable { deliver(next, value) }) } catch (_: Exception) { false }
                    if (!posted) forget(next) // Never run UI callbacks on the worker.
                }
            })
        } catch (_: Exception) { null }
        if (handle == null) {
            drop(next)
            return null
        }
        val retained = synchronized(active) { (next in active).also { if (it) next.work = handle } }
        if (!retained) handle.cancel()
        return Cancel { drop(next) }
    }

    private fun deliver(next: Request<V>, value: V?) {
        val target = synchronized(active) {
            if (closed || !active.remove(next)) return
            next.result.also { next.result = null; next.work = null }
        }
        if (!next.cancelled && next.current() && !closed) target?.invoke(value)
    }

    private fun forget(next: Request<V>): Cancel? = synchronized(active) {
        next.cancelled = true
        active.remove(next)
        next.result = null
        next.work.also { next.work = null }
    }

    private fun drop(next: Request<V>) {
        forget(next)?.cancel()
    }

    override fun close() {
        if (closed) return
        closed = true
        val outstanding = synchronized(active) { active.toList() }
        try { outstanding.mapNotNull(::forget).forEach { it.cancel() } } finally { worker.close() }
    }
}
