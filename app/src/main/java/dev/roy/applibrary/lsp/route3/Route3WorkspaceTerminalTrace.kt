package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.route3.Route3TerminalHandoff.StreamEnd

/** Observes nested OEM delivery, never dispatches events itself. A candidate is not proof that
 * OEM released every input owner (e.g. external system navigation). Cannot authorize a surface. */
internal class Route3WorkspaceTerminalTrace(private val workspace: Any) {
    data class Controllers(val dispatchFlags: Int, val active: Boolean, val proxy: Boolean, val proxyConsumer: Boolean) {
        internal fun ordinary(flags: Int) = dispatchFlags == flags && !active && !proxy && !proxyConsumer
    }

    private class Flight(val terminal: StreamEnd?) {
        var started = false
        var invalid = false
        var received = false
    }

    private var inFlight: Flight? = null
    private var candidate: StreamEnd? = null
    private var retired = false

    fun <R> outer(sample: TerminalGesture.Sample?, controllers: () -> Controllers?, original: () -> R): R {
        if (retired) return original()
        inFlight?.let { it.invalid = true; return original() }
        candidate = null
        val flight = Flight(sample.end())
        inFlight = flight
        try {
            val before = if (flight.terminal != null) read(controllers) else null
            flight.started = true
            val result = try { original() } finally { flight.started = false }
            if (!retired && !flight.invalid && flight.received && before?.ordinary(9) == true) {
                // BaseDragLayer's UP branch applies &= -12 (0xfffffff4), so the ordinary
                // in-window 0x9 dispatch clears to 0; proxy state 0x4 would remain and refuse.
                val after = read(controllers)
                if (!retired && !flight.invalid && after?.ordinary(0) == true) candidate = flight.terminal
            }
            return result
        } finally { inFlight = null }
    }

    fun workspace(receiver: Any?, sample: TerminalGesture.Sample?, original: () -> Boolean): Boolean {
        val flight = inFlight?.takeUnless { retired || it.terminal == null } ?: return original()
        val consistent = flight.started && !flight.received && receiver === workspace && sample.end() == flight.terminal
        // Publish entry before calling OEM, so duplicate or reentrant Workspace delivery fails closed.
        flight.received = true
        val result = try { original() } catch (failure: Throwable) {
            flight.invalid = true
            throw failure
        }
        if (!consistent || !result) flight.invalid = true
        return result
    }

    fun takeFor(terminal: StreamEnd): Boolean {
        if (retired || inFlight != null || candidate != terminal) return false
        candidate = null
        return true
    }

    fun close() {
        retired = true
        candidate = null
        inFlight?.invalid = true
    }

    private fun read(controllers: () -> Controllers?): Controllers? =
        try { controllers() } catch (_: Exception) { null } catch (_: LinkageError) { null }

    private fun TerminalGesture.Sample?.end(): StreamEnd? = this?.takeIf {
        it.action == TerminalGesture.Action.Up && it.pointerCount == 1 && it.pointerId >= 0
    }?.let(StreamEnd::fromUp)
}
