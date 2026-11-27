package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import java.lang.ref.WeakReference

/** UI-thread relay for an already occurring OEM bind. No listener, delayed work or view traversal. */
internal class Route3WorkspaceBindTrace<V : Any>(private val scope: Scope, private val clock: () -> Long) {
    private class Pending<V : Any>(view: V, item: Any, cell: Any, drawable: Any, val call: Long, val at: Long) {
        val view = WeakReference(view)
        val item = WeakReference(item)
        val cell = WeakReference(cell)
        val drawable = WeakReference(drawable)
    }

    private var pending: Pending<V>? = null
    private var serial = 0L
    private var nested = false
    private var observing = false
    private var retired = false

    /** Run original once. Even a refused or failed bind of the recorded receiver invalidates it. */
    fun <R> observe(view: V, item: Any?, cell: Any?, current: () -> Scope?, boundDrawable: () -> Any?, original: () -> R): R {
        if (retired) return original()
        if (observing) {
            nested = true
            pending = null
            return original()
        }
        observing = true
        nested = false
        if (pending?.view?.get() === view) pending = null
        try {
            val result = original()
            if (!nested && !retired && pending == null && item != null && cell != null) {
                try {
                    val at = clock()
                    if (at >= 0 && serial < Long.MAX_VALUE && current() == scope) {
                        val drawable = boundDrawable()
                        if (drawable != null && current() == scope && !retired && !nested) {
                            pending = Pending(view, item, cell, drawable, ++serial, at)
                        }
                    }
                } catch (_: Exception) { retire() } catch (_: LinkageError) { retire() }
            }
            return result
        } finally { observing = false }
    }

    /** Not-ready layout can remain pending for the bounded interval; stale identity cannot.
     * A handler must call this only after original dispatch, not inside the OEM bind stack. */
    fun <R> take(current: () -> Scope?, matches: (V, Any, Any, Any) -> Boolean,
                 laidOut: (V) -> Boolean, capture: (V, Any, Long) -> R?): R? {
        if (retired || observing) return null
        val record = pending ?: return null
        try {
            val view = record.view.get() ?: return reject()
            val item = record.item.get() ?: return reject()
            val cell = record.cell.get() ?: return reject()
            val drawable = record.drawable.get() ?: return reject()
            if (!fresh(record, current) || !matches(view, item, cell, drawable)) return reject()
            if (!laidOut(view)) return null
            if (!fresh(record, current)) return reject()
            retire()
            return capture(view, item, record.call)
        } catch (_: Exception) { return reject() } catch (_: LinkageError) { return reject() }
    }

    private fun fresh(record: Pending<V>, current: () -> Scope?): Boolean {
        val value = current()
        val now = clock()
        return pending === record && !retired && !observing && value == scope && now >= record.at && now - record.at < 750L
    }

    private fun reject(): Nothing? { retire(); return null }
    fun retire() { pending = null; retired = true }
}
