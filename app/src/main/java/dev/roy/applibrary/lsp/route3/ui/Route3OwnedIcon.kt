package dev.roy.applibrary.lsp.route3.ui

/** Exactly one independent delivered value. Before transfer it can be released immediately.
 * Once accepted by a View, disposal must not prematurely free renderer-owned backing storage. */
internal class Route3OwnedIcon<T : Any>(private val icon: T, val diagnostic: (() -> Boolean)? = null,
                                         private val cleanup: (T, published: Boolean) -> Unit) {
    private val state = java.util.concurrent.atomic.AtomicInteger(0) // 0=new, 1=published, 2=closed
    val value: T get() = icon

    fun publish() {
        check(state.compareAndSet(0, 1))
    }

    fun close() {
        val previous = state.getAndSet(2)
        if (previous != 2) cleanup(icon, previous == 1)
    }
}

/** Main-thread holder for a single ownership transfer. Request generation and page liveness are
 * checked by the caller just before deliver. */
internal class Route3IconSlot<T : Any>(private val show: (T?) -> Unit) {
    private var owned: Route3OwnedIcon<T>? = null
    private var generation = 0L

    fun hasValue(): Boolean = owned != null
    fun hasDiagnostic(): Boolean = owned?.diagnostic != null

    fun revokeDiagnostic(force: Boolean): Boolean {
        val item = owned ?: return false
        val current = item.diagnostic ?: return false
        if ((force || !safeCurrent(current)) && owned === item) clear()
        return hasDiagnostic()
    }

    private fun safeCurrent(current: () -> Boolean): Boolean =
        try { current() } catch (_: Exception) { false } catch (_: LinkageError) { false }

    fun deliver(next: Route3OwnedIcon<T>?) {
        if (next == null) { clear(); return }
        val episode = generation
        if (next.diagnostic?.let(::safeCurrent) == false || generation != episode) { next.close(); return }
        try { clear() } catch (failure: Throwable) { next.close(); throw failure }
        if (generation != episode + 1) { next.close(); return }
        owned = next
        try {
            next.publish() // Conservative even if View assignment throws partway.
            show(next.value)
        } catch (failure: Throwable) {
            if (owned === next) clear() else next.close()
            throw failure
        }
    }

    fun clear() {
        generation++
        val old = owned
        owned = null
        try { show(null) } finally { old?.close() }
    }
}
