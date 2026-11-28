package dev.roy.applibrary

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import dev.roy.applibrary.lsp.route2.DrawerDemoPreferences
import dev.roy.applibrary.lsp.route2.Route2DrawerDemoHook
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookLog
import dev.roy.applibrary.lsp.LauncherCategoryPageHooker
import dev.roy.applibrary.lsp.LauncherDexResolver
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import dev.roy.applibrary.lsp.compat.ModernHookRuntime
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Standalone LSPosed / Vector module: Shelf (iOS App Library for ColorOS 17 Launcher).
 * Hooks com.android.launcher and nothing else.
 */
class AppLibraryModule : XposedModule() {
    private val installed = AtomicBoolean(false)
    private val contextHooked = AtomicBoolean(false)
    private val installLock = Any()

    @Volatile
    private var savedLoader: ClassLoader? = null

    @Volatile
    private var savedSourceDir: String? = null

    @Volatile
    private var demoPreferences: SharedPreferences? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        // Quarantined release: no host Context, provider handshake, prefs listener or hooks.
        if (BuildConfig.ROUTE2_LIBRARY_BUILD) return
        ModernHookRuntime.attach(this)
        if (param.isSystemServer) return
        if (BuildConfig.DRAWER_DEMO) {
            // Separate preference group. A persisted legacy enabled key cannot arm the demo.
            demoPreferences = runCatching { getRemotePreferences(DrawerDemoPreferences.GROUP) }.getOrNull()
            return
        }
        runCatching {
            val prefs = getRemotePreferences(FeatureConfig.GROUP)
            ModernHookRuntime.attachRemotePreferences(FeatureConfig.GROUP, prefs)
            FeatureConfig.onEnabled = {
                Handler(Looper.getMainLooper()).post { tryInstall() }
            }
            FeatureConfig.attach(prefs)
        }.onFailure {
            FeatureConfig.reportStatus(
                FeatureConfig.STATUS_PREFS_UNAVAILABLE,
                "${it.javaClass.simpleName}: ${it.message ?: ""}".take(200),
            )
            HookLog.w(TAG, "RemotePreferences unavailable, feature stays off", it)
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (BuildConfig.ROUTE2_LIBRARY_BUILD) return
        if (param.packageName != LAUNCHER_PACKAGE) return
        if (Application.getProcessName() != LAUNCHER_PACKAGE) return
        if (BuildConfig.DRAWER_DEMO) {
            val preferences = demoPreferences ?: return
            if (!installed.compareAndSet(false, true)) return
            Route2DrawerDemoHook.install(param.classLoader, preferences)?.let { failure ->
                HookLog.w(TAG, "Drawer experiment entry unavailable", failure)
            }
            return
        }
        savedLoader = param.classLoader
        savedSourceDir = param.applicationInfo.sourceDir
        installContextHeartbeatHook()
        tryInstall()
    }

    /**
     * Hook Application.onCreate so we capture the Launcher's Context even when the module switch
     * is currently disabled, allowing real-time Binder heartbeat reporting to ShelfStatusProvider.
     */
    private fun installContextHeartbeatHook() {
        if (!contextHooked.compareAndSet(false, true)) return
        runCatching {
            val onCreate = Application::class.java.getDeclaredMethod("onCreate")
            ModernHookRegistry.installFast("$TAG:Application.onCreate", onCreate, XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                val app = chain.thisObject as? Context
                if (app != null) {
                    FeatureConfig.bindHostContext(app)
                }
                result
            })
        }
    }

    private fun tryInstall() {
        // Keep this guard even for a future callback added independently of onPackageReady.
        if (BuildConfig.ROUTE2_LIBRARY_BUILD) return
        if (BuildConfig.DRAWER_DEMO) return
        synchronized(installLock) {
            if (installed.get()) {
                FeatureConfig.reportStatus(FeatureConfig.STATUS_INSTALLED, "")
                return
            }
            val loader = savedLoader ?: return
            FeatureConfig.refresh()
            if (!FeatureConfig.enabled) {
                FeatureConfig.reportStatus(FeatureConfig.STATUS_DISABLED, "")
                HookLog.i(TAG, "Rightmost category page disabled by switch, skipping hooks")
                return
            }
            if (Build.VERSION.SDK_INT < 35) {
                FeatureConfig.reportStatus(
                    FeatureConfig.STATUS_UNAVAILABLE,
                    "ColorOS 17 (Android 15+) required",
                )
                HookLog.w(TAG, "ColorOS 17 (Android 15+) required, skipping hooks")
                return
            }
            // Exclusive binary choice: the probe must see untouched native instances. Never
            // fall back to the legacy clone if the observer cannot resolve this host profile.
            val failure = if (BuildConfig.ROUTE2_OBSERVE_ONLY) {
                dev.roy.applibrary.lsp.route2.Route2Observer.install(loader)
            } else {
                savedSourceDir?.let { sourceDir ->
                    runCatching { LauncherDexResolver.bind(loader, sourceDir) }
                        .onFailure { HookLog.w(TAG, "Launcher APK metadata unavailable", it) }
                }
                runCatching { LauncherCategoryPageHooker.hook(loader) }.getOrElse { it }
            }
            if (failure == null) {
                installed.set(true)
                FeatureConfig.reportStatus(FeatureConfig.STATUS_INSTALLED, "")
            } else {
                val detail = "${failure.javaClass.simpleName}: ${failure.message ?: ""}".take(200)
                FeatureConfig.reportStatus(FeatureConfig.STATUS_UNAVAILABLE, detail)
                HookLog.w(TAG, "Rightmost category page hooks unavailable", failure)
            }
        }
    }

    companion object {
        private const val TAG = "AppLibraryModule"
        const val LAUNCHER_PACKAGE = "com.android.launcher"
    }
}
