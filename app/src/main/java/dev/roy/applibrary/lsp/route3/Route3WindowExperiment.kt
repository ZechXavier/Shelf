package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View

/** Uninstalled composition for one externally verified, explicitly armed lab window. Caller must
 * deliver lifecycle and input observation; never invoke this from default launcher startup. */
internal class Route3WindowExperiment private constructor(
    private val pageHost: Route3PageHost<View, Route3SurfaceLease.Ticket>,
    private val input: Route3OemTerminalInput,
    private val permit: Route3LabArm.Permit,
    private val stillArmed: () -> Boolean,
) {
    val pendingToken: Route3Session.Token? get() = input.pendingToken
    val phase: Route3Session.Phase get() = pageHost.session.phase

    fun dispatch(event: MotionEvent, original: () -> Boolean): Boolean {
        if (Looper.myLooper() !== Looper.getMainLooper()) return original()
        if (!stillArmed()) {
            disposeAfterFailure()
            return original()
        }
        return input.dispatch(event, original)
    }

    /** Actual host input handoff proof is supplied by the operator/integration. Layout readiness is
     * measured separately. No callback automatically retries or treats readiness as presentation. */
    fun confirm(token: Route3Session.Token, inputHandoffVerified: Boolean): Boolean {
        checkMain()
        if (!stillArmed() || !inputHandoffVerified || input.pendingToken !== token) return false
        return guarded(false) { pageHost.ready(token) && input.commitPrepared(token, true) }
    }

    fun layerShown(token: Route3Session.Token, layer: Route3Session.Layer): Boolean {
        checkMain()
        return pageHost.session.layerShown(token, layer)
    }

    /** Use only for an explicit Shelf affordance, not for a system Home or overview gesture. */
    fun closePage(token: Route3Session.Token): Boolean {
        checkMain()
        return pageHost.session.revokeEntry(token)
    }

    fun onNativeNavigation(destination: Route3Session.SystemDestination) {
        checkMain()
        end { pageHost.session.onSystemDestination(destination) }
    }

    fun onPause() = end { pageHost.session.onPause() }
    fun onConfigurationChanged() = end { pageHost.session.onConfigurationChanged() }
    fun dispose() = end { }

    private fun end(event: () -> Unit) {
        checkMain()
        permit.revoke()
        try { input.close() } finally {
            try { event() } finally { pageHost.dispose() }
        }
    }

    private inline fun <T> guarded(fallback: T, action: () -> T): T = try { action() } catch (_: Exception) {
        disposeAfterFailure(); fallback
    } catch (_: LinkageError) {
        disposeAfterFailure(); fallback
    }

    private fun disposeAfterFailure() {
        try { dispose() } catch (_: Exception) { } catch (_: LinkageError) { }
    }

    companion object {
        /** Only a correlated external Home observation can supply a permit. Successful arming
         * allocates no page, package data, touch hook, or OEM listener. */
        fun armForLab(activity: Activity, permit: Route3LabArm.Permit,
                      createPage: (Route3Session.Token) -> Route3PageHost.Page<View>): Route3WindowExperiment? {
            checkMain()
            val decor = activity.window.decorView
            val window = decor.windowToken ?: return null
            val display = decor.display?.displayId ?: return null
            if (!permit.consume(window, display)) return null
            val stillArmed = {
                permit.usable(window, display) && activity.window.decorView === decor &&
                    decor.windowToken === window && decor.display?.displayId == display
            }
            var armed = false
            try {
                val read = Route3StandardHostRead.bindForLab(activity) ?: return null
                val initial = read.read() ?: return null
                if (initial.window !== window || !stillArmed()) return null
                val surface = Route3OverlaySurface.resolveForLab(activity, initial.slot) {
                    stillArmed() && read.read() != null && stillArmed()
                } ?: return null
                val pageHost = Route3PageHost(initial.window, object : Route3PageHost.Port<View, Route3SurfaceLease.Ticket> {
                    override fun mount(view: View) = surface.mount { view }
                    override fun ready(ticket: Route3SurfaceLease.Ticket) = surface.ready(ticket)
                    override fun preview(ticket: Route3SurfaceLease.Ticket, fraction: Float) = surface.render(ticket, fraction)
                    override fun commitAfterHandoff(ticket: Route3SurfaceLease.Ticket) = surface.commit(ticket, inputHandoffVerified = true)
                    override fun unmount(ticket: Route3SurfaceLease.Ticket) = surface.unmount(ticket)
                    override fun dispose() = surface.dispose()
                }, createPage)
                val session = pageHost.session
                session.setEnabled(true)
                if (stillArmed() && session.onFirstHomePresented(window)) {
                    val input = Route3OemTerminalInput.bindForLab(activity, read, session)
                    if (input != null && stillArmed()) {
                        armed = true
                        return Route3WindowExperiment(pageHost, input, permit, stillArmed)
                    }
                    input?.close()
                }
                pageHost.dispose()
                return null
            } finally { if (!armed) permit.revoke() }
        }

        private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    }
}
