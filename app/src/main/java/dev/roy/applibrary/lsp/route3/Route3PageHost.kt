package dev.roy.applibrary.lsp.route3

/** Connects a Shelf-owned page and an exact surface ticket to one window's session. No OEM calls
 * are made here. The Android owner supplies readiness and routing separately. UI thread only. */
internal class Route3PageHost<V : Any, T : Any>(
    window: Any, private val port: Port<V, T>, private val create: (Route3Session.Token) -> Page<V>,
) {
    interface Page<V> {
        val view: V
        fun handleBack(): Route3Session.Navigation
        /** Optional content acquisition, only after this exact surface commits. */
        fun onCommitted(isCurrent: () -> Boolean) = Unit
        fun dispose()
    }

    interface Port<V, T> {
        fun mount(view: V): T?
        fun ready(ticket: T): Boolean
        fun interactive(ticket: T): Boolean
        fun preview(ticket: T, fraction: Float): Boolean
        fun commitAfterHandoff(ticket: T): Boolean
        fun unmount(ticket: T): Boolean
        /** Closes this slot; retry removal solely of a stranded Shelf-owned view. */
        fun dispose()
    }

    private class Prepared<V, T>(val token: Route3Session.Token, val page: Page<V>) {
        var ticket: T? = null
    }
    private var current: Prepared<V, T>? = null

    val session: Route3Session = Route3Session(window, object : Route3Session.Host {
        override fun prepare(token: Route3Session.Token) = preparePage(token)
        override fun preview(token: Route3Session.Token, progress: Float) {
            check(port.preview(requireNotNull(owned(token)?.ticket), progress)) { "Shelf preview invalidated" }
        }
        override fun commit(token: Route3Session.Token) {
            val prepared = requireNotNull(owned(token))
            val ticket = requireNotNull(prepared.ticket)
            session.onCommitted(token, port.commitAfterHandoff(ticket))
            fun currentCommit() = session.token === token && session.phase == Route3Session.Phase.Visible && owned(token) === prepared
            if (currentCommit()) prepared.page.onCommitted(::currentCommit)
        }
        // No independent asynchronous work is started here. Page.dispose cancels its own work.
        override fun cancel(token: Route3Session.Token) = Unit
        override fun release(token: Route3Session.Token, reason: Route3Session.ReleaseReason) = releasePage(token)
        override fun handleBack(token: Route3Session.Token): Route3Session.Navigation {
            val prepared = owned(token) ?: return Route3Session.Navigation.Native
            if (!isInteractive(token)) return Route3Session.Navigation.Native
            return prepared.page.handleBack()
        }
    })

    private fun owned(token: Route3Session.Token) = current?.takeIf { it.token === token }

    private fun preparePage(token: Route3Session.Token) {
        check(current == null)
        val prepared = Prepared<V, T>(token, create(token))
        current = prepared
        // The factory/attach path can synchronously lose the window. Session defers cleanup
        // until this call returns, so even a ticket published late still belongs to cleanup.
        if (session.token === token) prepared.ticket = port.mount(prepared.page.view)
        session.onPrepared(token, prepared.ticket != null)
    }

    fun ready(token: Route3Session.Token): Boolean {
        if (session.token !== token || session.phase != Route3Session.Phase.Preview) return false
        val ticket = owned(token)?.ticket ?: return false
        return port.ready(ticket) && session.token === token && owned(token)?.ticket === ticket
    }

    fun isInteractive(token: Route3Session.Token): Boolean {
        if (session.token !== token || (session.phase != Route3Session.Phase.Visible && !session.isDispatchingLaunch(token))) return false
        val ticket = owned(token)?.ticket ?: return false
        return port.interactive(ticket) && session.token === token && owned(token)?.ticket === ticket &&
            (session.phase == Route3Session.Phase.Visible || session.isDispatchingLaunch(token))
    }

    private fun releasePage(token: Route3Session.Token) {
        val prepared = owned(token) ?: return
        current = null
        try {
            val ticket = prepared.ticket
            if (ticket != null && !port.unmount(ticket)) {
                port.dispose()
                error("Shelf surface release was not proved")
            }
        } finally { prepared.page.dispose() }
    }

    fun dispose() {
        try { session.dispose() } finally { port.dispose() }
    }
}
