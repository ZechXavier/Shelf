package dev.roy.applibrary.lsp.route3.catalog

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.LauncherApps
import dev.roy.applibrary.lsp.route3.Route3AppLaunch

/** Public profile-aware launch request. The platform checks launcher activity and profile access.
 * No alternative Intent, fabricated source bounds, native item tag, cookie, or animation hook. */
internal class Route3PlatformLaunch(context: Context) : Route3AppLaunch.Port<CatalogAppKey> {
    private val app = requireNotNull(context.applicationContext)

    override fun request(key: CatalogAppKey, confirm: () -> Boolean): Route3AppLaunch.Result {
        val launcher = app.getSystemService(LauncherApps::class.java) ?: return Route3AppLaunch.Result.NotRequested
        if (!confirm()) return Route3AppLaunch.Result.NotRequested
        return try {
            launcher.startMainActivity(key.component, key.user, null, null)
            Route3AppLaunch.Result.RequestReturned
        } catch (_: SecurityException) {
            Route3AppLaunch.Result.Refused
        } catch (_: ActivityNotFoundException) {
            Route3AppLaunch.Result.Refused
        }
        // Unknown exceptions propagate to the coordinator, which retires this page without retry.
    }
}
