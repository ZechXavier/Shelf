package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.ComparisonPlacement
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import java.lang.reflect.Method

/** Unregistered experiment owner; no hook, automatic scheduling of captures, or source discovery.
 * Caller supplies verified Home permission, actual OEM calls and a witnessed empty screen region. */
internal class Route3IconComparisonRun private constructor(
    private val activity: Activity,
    private val host: Route3StandardHostRead,
    private val permit: Route3LabArm.Permit,
    private val window: Any,
    private val scope: Scope,
    private val relay: Route3WorkspaceBindRead,
    private val readScope: () -> Scope?,
) : AutoCloseable {
    private var attempted = false
    private var closed = false
    private var display: Route3IconComparisonLifetime? = null

    fun <R> observe(method: Method, receiver: Any?, args: Array<out Any?>, original: () -> R): R {
        if (Looper.myLooper() !== Looper.getMainLooper() || closed || attempted ||
            !permit.availableFor(window, scope.display)) return original()
        return relay.observe(method, receiver, args, original)
    }

    /** Call explicitly after layout; a false result means no verified display, not a request to retry.
     * Vacancy must be independently revalidated if anything on the original workspace changes. */
    fun tryDisplay(placement: ComparisonPlacement, vacancyCurrent: () -> Boolean): Boolean {
        checkMain()
        if (closed || attempted || !permit.availableFor(window, scope.display)) return false
        val sample = relay.takeStaticLayers() ?: return false
        attempted = true
        try {
            val started = Route3IconComparison.mountForLab(activity, host, permit, sample, placement, readScope, vacancyCurrent)
                ?: return false
            if (closed) {
                started.close()
                return false
            }
            display = started
            return true
        } catch (_: Exception) { return false } catch (_: LinkageError) { return false }
        finally {
            // If it never reached the renderer, free the unpublished copy. If transferred,
            // discard is a no-op and rendering retains its normal bitmap lifetime.
            try { sample.discard() } finally { if (display == null) close() }
        }
    }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        permit.revoke()
        try { relay.retire() } finally {
            val old = display
            display = null
            old?.close()
        }
    }

    companion object {
        fun bindForLab(activity: Activity, host: Route3StandardHostRead, permit: Route3LabArm.Permit, scope: Scope,
                       app: CatalogAppKey, readScope: () -> Scope?): Route3IconComparisonRun? {
            checkMain()
            val evidence = host.read() ?: return null
            if (!scope.valid() || !permit.availableFor(evidence.window, scope.display)) return null
            val framework = Route3WindowAppearanceFence.open(activity, evidence.window) ?: return null
            val external = Route3AppearanceFence(scope, readScope)
            val current = { scope.takeIf { framework.current() && external.current() && framework.current() } }
            val relay = Route3WorkspaceBindRead.bindForLab(activity, host, scope, app, current) ?: return null
            if (!permit.availableFor(evidence.window, scope.display)) {
                relay.retire()
                return null
            }
            return Route3IconComparisonRun(activity, host, permit, evidence.window, scope, relay, current)
        }

        private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    }
}
