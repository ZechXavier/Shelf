package dev.roy.applibrary.lsp.route3.catalog

/** Bounded, no-cache work for visible Shelf rows. Delivery/cancel belong to the UI owner.
 * Loaded values stay owned here until delivery. Discard may run on the worker, never a View. */
internal class Route3VisibleIcons<K, V : Any>(
    private val worker: Work,
    private val post: (Runnable) -> Boolean,
    private val load: (K) -> V?,
    private val discard: (V) -> Unit,
    private val limit: Int = 32,
) : AutoCloseable {
    fun interface Cancel { fun cancel() }
    interface Work : AutoCloseable {
        fun submit(task: Runnable): Cancel?
    }

    private class Request<V>(val current: () -> Boolean, var result: ((V?) -> Unit)?) {
        @Volatile var cancelled = false
        var work: Cancel? = null
        var loaded: V? = null
    }

    init { require(limit > 0) }
    private var closed = false // All ownership transitions are guarded by active.
    private val active = mutableSetOf<Request<V>>()

    /** A refused request leaves the placeholder. No sync load or automatic retry. The callback
     * acquires ownership on invocation. Discard must tolerate callback failure after publication. */
    fun request(key: K, current: () -> Boolean, result: (V?) -> Unit): Cancel? {
        if (!current()) return null
        val next = Request<V>(current, result)
        synchronized(active) {
            if (closed || active.size >= limit) return null
            active += next
        }
        val handle = try {
            worker.submit(Runnable { load(next, key) })
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
        if (handle == null) {
            drop(next)
            return null
        }
        val retained = synchronized(active) { (next in active).also { if (it) next.work = handle } }
        if (!retained) cancel(handle)
        return Cancel { drop(next) }
    }

    private fun load(next: Request<V>, key: K) {
        if (next.cancelled) return
        val value = try {
            if (next.current()) load(key) else null
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
        val retained = synchronized(active) {
            (!closed && !next.cancelled && next in active).also { if (it) next.loaded = value }
        }
        if (!retained) {
            release(value)
            return
        }
        // The posted closure holds only the request. Cancellation can immediately clear both
        // callback and staged material even if the UI queue never gets to run this closure.
        val posted = try { post(Runnable { deliver(next) }) } catch (_: Exception) { false } catch (_: LinkageError) { false }
        if (!posted) drop(next)
    }

    private fun deliver(next: Request<V>) {
        val (target, value) = synchronized(active) {
            if (closed || !active.remove(next)) return
            val pair = next.result to next.loaded
            next.result = null
            next.loaded = null
            next.work = null
            pair
        }
        var transferred = false
        try {
            if (!next.cancelled && next.current() && !synchronized(active) { closed } && !next.cancelled && target != null) {
                target(value)
                transferred = true
            }
        } finally { if (!transferred) release(value) }
    }

    private fun drop(next: Request<V>) {
        val (work, value) = synchronized(active) {
            next.cancelled = true
            active.remove(next)
            next.result = null
            val pair = next.work to next.loaded
            next.work = null
            next.loaded = null
            pair
        }
        release(value)
        cancel(work)
    }

    private fun release(value: V?) {
        try { value?.let(discard) } catch (_: Exception) { } catch (_: LinkageError) { }
    }

    private fun cancel(work: Cancel?) {
        try { work?.cancel() } catch (_: Exception) { } catch (_: LinkageError) { }
    }

    override fun close() {
        val outstanding = synchronized(active) {
            if (closed) return
            closed = true
            active.toList()
        }
        try { outstanding.forEach(::drop) } finally { worker.close() }
    }
}
