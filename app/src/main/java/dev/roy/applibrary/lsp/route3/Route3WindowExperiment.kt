package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.os.Process
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
import dev.roy.applibrary.lsp.route3.catalog.Route3CatalogPageBinding
import dev.roy.applibrary.lsp.route3.catalog.Route3LabIconSource
import dev.roy.applibrary.lsp.route3.ui.Route3ContentStrings
import dev.roy.applibrary.lsp.route3.ui.Route3NativeColors

/** Uninstalled composition for one externally verified, explicitly armed lab window. Caller must
 * deliver lifecycle and input observation; never invoke this from default launcher startup. */
internal class Route3WindowExperiment private constructor(
    private val pageHost: Route3PageHost<View, Route3SurfaceLease.Ticket>,
    private val input: Route3OemTerminalInput,
    private val permit: Route3LabArm.Permit,
    private val stillArmed: () -> Boolean,
    private val launch: Route3AppLaunch<CatalogAppKey>?,
    private val nativeImeAbsent: () -> Boolean,
) {
    val pendingHandoff: Route3TerminalHandoff? get() = input.pendingHandoff
    val pendingToken: Route3Session.Token? get() = pendingHandoff?.token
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
    fun confirm(observation: Route3TerminalHandoff.Observation): Boolean {
        checkMain()
        val request = observation.request
        if (!stillArmed() || input.pendingHandoff !== request) return false
        return guarded(false) { input.commitPrepared(observation) { stillArmed() && pageHost.ready(request.token) } }
    }

    /** Only an original current page click may call this. An active OEM overlay/IME means the
     * current conservative host reader may refuse; no keyboard dismissal to force a launch. */
    fun requestLaunch(token: Route3Session.Token, tap: Route3AppLaunch.Tap<CatalogAppKey>): Route3AppLaunch.Result {
        checkMain()
        return launch?.request(token, tap) ?: Route3AppLaunch.Result.NotRequested.also { tap.takeAuthority() }
    }

    /** Only a real committed Back from the host routing boundary; never register a global
     * callback or use this for Home. Unknown/visible IME state stays entirely native. */
    fun onBack(token: Route3Session.Token): Route3Session.Navigation {
        checkMain()
        return guarded(Route3Session.Navigation.Native) {
            if (!stillArmed() || !nativeImeAbsent()) Route3Session.Navigation.Native
            else pageHost.session.back(token)
        }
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
        /** Compose real directory content only in the unregistered lab seam. Strings must come
         * from Shelf resources; supplying no verified launch port leaves app clicks inert. */
        fun armCatalogForLab(
            activity: Activity,
            permit: Route3LabArm.Permit,
            strings: Route3ContentStrings,
            labels: Route3CatalogPageBinding.Labels,
            verifiedLaunchPort: Route3AppLaunch.Port<CatalogAppKey>? = null,
            labIcon: Route3LabIconSource? = null,
        ): Route3WindowExperiment? {
            var experiment: Route3WindowExperiment? = null
            experiment = armForLab(activity, permit, verifiedLaunchPort) { token, colors ->
                Route3CatalogPageBinding(activity, Process.myUserHandle(), strings, labels,
                    nativeColors = colors, nativeSearch = Route3ColorOsSearchGlyphRead.read(activity), labIcon = labIcon,
                    onPress = if (verifiedLaunchPort == null) null else { tap, _ ->
                        experiment?.requestLaunch(token, tap)
                    })
            }
            return experiment
        }

        /** Only a correlated external Home observation can supply a permit. Successful arming
         * allocates no page, package data, touch hook, or OEM listener. */
        // Supply a launch port only after its per-app OEM policy is verified. The public Android
        // launcher API alone does not prove ColorOS's pre-launch checks were preserved.
        fun armForLab(activity: Activity, permit: Route3LabArm.Permit,
                      verifiedLaunchPort: Route3AppLaunch.Port<CatalogAppKey>? = null,
                      createPage: (Route3Session.Token, Route3NativeColors?) -> Route3PageHost.Page<View>): Route3WindowExperiment? {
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
                    override fun interactive(ticket: Route3SurfaceLease.Ticket) = surface.interactive(ticket)
                    override fun preview(ticket: Route3SurfaceLease.Ticket, fraction: Float) = surface.render(ticket, fraction)
                    override fun commitAfterHandoff(ticket: Route3SurfaceLease.Ticket) = surface.commit(ticket, inputHandoffVerified = true)
                    override fun unmount(ticket: Route3SurfaceLease.Ticket) = surface.unmount(ticket)
                    override fun dispose() = surface.dispose()
                }) { token -> createPage(token, Route3ColorOsPaletteRead.read(activity)) }
                val session = pageHost.session
                session.setEnabled(true)
                if (stillArmed() && session.onFirstHomePresented(window)) {
                    val input = Route3OemTerminalInput.bindForLab(activity, read, session)
                    if (input != null && stillArmed()) {
                        val launch = verifiedLaunchPort?.let { port ->
                            Route3AppLaunch(session, { token -> stillArmed() && pageHost.isInteractive(token) }, port)
                        }
                        armed = true
                        return Route3WindowExperiment(pageHost, input, permit, stillArmed, launch) {
                            decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
                        }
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
