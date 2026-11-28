package dev.roy.applibrary.lsp.route3.catalog

import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import dev.roy.applibrary.lsp.route3.ui.Route3DiagnosticIconValidity
import dev.roy.applibrary.lsp.route3.Route3WorkspaceIconCoreRead.StaticLayers
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import dev.roy.applibrary.lsp.route3.ui.Route3IconProvider
import dev.roy.applibrary.lsp.route3.ui.Route3IconRequest
import dev.roy.applibrary.lsp.route3.ui.Route3OwnedIcon

/** Opt-in, unregistered diagnostic input. [acquire] may only transfer an already observed,
 * independent sample; it must not request a native rebind or synchronously resolve an icon. */
internal class Route3LabIconSource(
    private val target: CatalogAppKey,
    private val window: Any,
    private val expected: Scope,
    private val readScope: () -> Scope?,
    private val acquire: () -> StaticLayers?,
) {
    private val delivery = Route3SingleIconDelivery<CatalogAppKey, StaticLayers>(target, StaticLayers::discard)

    fun provider(authority: (CatalogAppKey, Long, Any) -> Boolean): Route3IconProvider =
        Route3IconProvider { key, result -> request(key, authority, result) }

    private fun request(key: Any, authority: (CatalogAppKey, Long, Any) -> Boolean,
                        result: (Route3OwnedIcon<Drawable>?) -> Unit): Route3IconRequest? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return null
        val app = key as? CatalogAppKey ?: return null
        fun current() = expected.valid() && authority(app, expected.catalog, window) && readScope() == expected &&
            authority(app, expected.catalog, window)
        val sample = delivery.take(app, ::current, acquire) {
            it.sourceApp == app && it.sourceWindow === window && it.sourceScope == expected && it.material.callback == null
        } ?: return null
        val validity = Route3DiagnosticIconValidity(SystemClock::uptimeMillis, ::current)
        val owned = sample.takeForRow(validity::isCurrent) ?: run { sample.discard(); return null }
        try { result(owned) } catch (failure: Throwable) {
            owned.close()
            throw failure
        }
        return null // Delivery is synchronous and one-shot.
    }
}
