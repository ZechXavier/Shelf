package dev.roy.applibrary.lsp.route2

/** A new process treats saved preferences as history, never as a fresh experiment invitation. */
internal class Route2DrawerDemoArm(initial: Snapshot) {
    data class Snapshot(val enabled: Boolean, val arm: Long)
    class Ticket internal constructor(internal val arm: Long)

    private var observed = initial
    private var pending: Long? = null
    private var live: Ticket? = null

    fun update(snapshot: Snapshot) {
        if (snapshot == observed) return
        val previous = observed
        observed = snapshot
        live = null
        pending = if (snapshot.enabled && snapshot.arm > previous.arm && snapshot.arm > 0L) snapshot.arm else null
    }

    fun take(): Ticket? {
        val arm = pending ?: return null
        pending = null
        if (!observed.enabled || observed.arm != arm) return null
        return Ticket(arm).also { live = it }
    }

    fun permits(ticket: Ticket, snapshot: Snapshot): Boolean = live === ticket && observed == snapshot &&
        snapshot.enabled && snapshot.arm == ticket.arm

    fun retire() { live = null; pending = null }
}

internal object DrawerDemoPreferences {
    const val GROUP = "shelf_drawer_demo"
    const val ENABLED = "enabled"
    const val ARM = "arm"
}
