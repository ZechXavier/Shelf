package dev.roy.applibrary.lsp.route3

/** Synchronous UI-thread ownership of one Shelf child. Attaching is private until the slot,
 * request and actual parent are rechecked. The port owns only the selected parent, not navigation. */
internal class Route3SurfaceLease<V : Any>(private val slot: Slot<V>, private val authorize: () -> Boolean) {
    class Ticket internal constructor()
    enum class Parent { Detached, Slot, Other }
    interface Slot<V> {
        fun usable(): Boolean
        fun parentOf(view: V): Parent
        fun attach(view: V)
        fun detach(view: V)
        /** Best effort only for a Shelf child which is still parented to the exact slot. */
        fun hide(view: V)
    }

    private class Mounted<V>(val ticket: Ticket, val view: V)
    private var mounted: Mounted<V>? = null
    private var retained: V? = null
    private var mounting = false
    private var detaching = false
    private var checking = false
    private var closed = false
    var lastFailure: Throwable? = null
        private set

    fun mount(create: () -> V): Ticket? {
        if (closed || mounted != null || mounting || detaching || checking) return null
        mounting = true
        var attempted: V? = null
        try {
            if (!permitted()) return null
            val view = create()
            if (!permitted() || slot.parentOf(view) != Parent.Detached || closed) return null
            // Set before entering OEM addView: add may attach and then fail, or revoke this
            // surface synchronously and attach only after returning from that callback.
            attempted = view
            slot.attach(view)
            if (!permitted() || slot.parentOf(view) != Parent.Slot || closed) return null
            val ticket = Ticket()
            mounted = Mounted(ticket, view)
            attempted = null
            return ticket
        } catch (failure: Exception) {
            lastFailure = failure
            return null
        } catch (failure: LinkageError) {
            lastFailure = failure
            return null
        } finally {
            try { attempted?.let(::remove) } finally { mounting = false }
        }
    }

    fun current(ticket: Ticket): V? {
        val lease = mounted?.takeIf { it.ticket === ticket } ?: return null
        return try {
            lease.view.takeIf { permitted() && slot.parentOf(it) == Parent.Slot && mounted === lease && !closed }
        } catch (failure: Exception) {
            lastFailure = failure
            null
        } catch (failure: LinkageError) {
            lastFailure = failure
            null
        }
    }

    fun unmount(ticket: Ticket): Boolean {
        val lease = mounted?.takeIf { it.ticket === ticket } ?: return false
        mounted = null // Reentrant callbacks may not get or remove this lease twice.
        return remove(lease.view)
    }

    /** Explicit disposal retries removal of our child once per call. If attach is on-stack,
     * that attempt performs its own rollback as soon as it unwinds. */
    fun dispose() {
        closed = true
        val view = mounted?.view ?: retained
        mounted = null
        if (!detaching) view?.let(::remove)
    }

    private fun permitted(): Boolean {
        if (closed || checking) return false
        checking = true
        return try {
            slot.usable() && !closed && authorize() && !closed && slot.usable() && !closed
        } finally { checking = false }
    }

    private fun remove(view: V): Boolean {
        if (detaching) return false
        detaching = true
        return try {
            if (slot.parentOf(view) == Parent.Slot) {
                slot.detach(view)
                check(slot.parentOf(view) != Parent.Slot) { "Shelf child remained in host slot" }
            }
            if (retained === view) retained = null
            true
        } catch (failure: Exception) {
            quarantine(view, failure)
            false
        } catch (failure: LinkageError) {
            quarantine(view, failure)
            false
        } finally { detaching = false }
    }

    private fun quarantine(view: V, failure: Throwable) {
        lastFailure = failure
        closed = true
        retained = view
        try {
            if (slot.parentOf(view) == Parent.Slot) slot.hide(view) else retained = null
        } catch (_: Exception) {
            // Ownership remains unresolved. Never attach another child to this slot.
        } catch (_: LinkageError) { }
    }
}
