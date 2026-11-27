package dev.roy.applibrary.lsp.route3.catalog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.UserHandle
import java.util.concurrent.atomic.AtomicReference

/** LauncherApps-only source. It owns no Activity and only asks the platform for profiles visible to
 * this launcher process. Icon loading is intentionally outside this repository. */
internal class LauncherAppsCatalogSource(
    context: Context,
    private val callbackHandler: Handler,
) : CatalogRepositorySource {
    private val applicationContext = requireNotNull(context.applicationContext)
    private val launcherApps: LauncherApps
        get() = checkNotNull(applicationContext.getSystemService(LauncherApps::class.java))

    override fun visibleProfiles(): List<UserHandle> = launcherApps.profiles.toList()

    override fun activities(profile: UserHandle): List<CatalogActivityRecord> =
        launcherApps.getActivityList(null, profile).map(::record)

    override fun observe(callback: CatalogRepositorySource.Callback): CatalogRepositorySource.Registration {
        val service = launcherApps
        val sink = AtomicReference<CatalogRepositorySource.Callback?>(callback)
        val platform = object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) = notifyChanged()
            override fun onPackageChanged(packageName: String, user: UserHandle) = notifyChanged()
            override fun onPackageRemoved(packageName: String, user: UserHandle) = notifyChanged()
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = notifyChanged()
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = notifyChanged()
            override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) = notifyChanged()
            override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) = notifyChanged()

            private fun notifyChanged() { sink.get()?.changed() }
        }
        val profiles = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_MANAGED_PROFILE_ADDED, Intent.ACTION_MANAGED_PROFILE_REMOVED,
                    Intent.ACTION_MANAGED_PROFILE_AVAILABLE, Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
                    Intent.ACTION_LOCALE_CHANGED -> sink.get()?.changed()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
            addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        var receiverRegistered = false
        var callbackAttempted = false
        try {
            applicationContext.registerReceiver(profiles, filter, null, callbackHandler, Context.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
            callbackAttempted = true
            service.registerCallback(platform, callbackHandler)
        } catch (failure: RuntimeException) {
            sink.set(null)
            // LauncherApps can add its local callback before a registering Binder call fails.
            if (callbackAttempted) try { service.unregisterCallback(platform) } catch (_: RuntimeException) { }
            if (receiverRegistered) try { applicationContext.unregisterReceiver(profiles) } catch (_: RuntimeException) { }
            throw failure
        }
        return CatalogRepositorySource.Registration {
            if (sink.getAndSet(null) != null) {
                try { service.unregisterCallback(platform) }
                finally { applicationContext.unregisterReceiver(profiles) }
            }
        }
    }

    private fun record(info: LauncherActivityInfo): CatalogActivityRecord = CatalogActivityRecord(
        component = info.componentName,
        user = info.user,
        label = info.label?.toString().orEmpty(),
        category = CatalogCategory.fromPlatform(info.applicationInfo.category),
    )
}
