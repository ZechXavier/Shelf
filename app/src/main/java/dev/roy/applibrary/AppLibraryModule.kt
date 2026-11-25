package dev.roy.applibrary

import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookLog
import dev.roy.applibrary.lsp.LauncherCategoryPageHooker
import dev.roy.applibrary.lsp.LauncherDexResolver
import dev.roy.applibrary.lsp.compat.ModernHookRuntime
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Standalone LSPosed module: ONEXTBox "仿 iOS 资源库" only.
 * Hooks com.android.launcher and nothing else.
 *
 * v1.0.1: install is no longer a one-shot read in onPackageReady. The switch
 * may flip after the launcher process started (or the RemotePreferences
 * snapshot may not be ready at load time), so tryInstall() can be re-run
 * from the config-change listener; an AtomicBoolean + lock guard against
 * double installation, and a failed install stays retryable.
 */
class AppLibraryModule : XposedModule() {
    private val installed = AtomicBoolean(false)
    private val installLock = Any()

    @Volatile
    private var savedLoader: ClassLoader? = null

    @Volatile
    private var savedSourceDir: String? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        ModernHookRuntime.attach(this)
        if (param.isSystemServer) return
        runCatching {
            val prefs = getRemotePreferences(FeatureConfig.GROUP)
            ModernHookRuntime.attachRemotePreferences(FeatureConfig.GROUP, prefs)
            // Wire the re-install callback before attach(): if the switch
            // flips false -> true later, retry the install on the main
            // thread instead of only flipping a cached flag.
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
        if (param.packageName != LAUNCHER_PACKAGE) return
        // Refuse other packages sharing the launcher process.
        val process = param.applicationInfo.processName
        if (process != null && process.substringBefore(':') != LAUNCHER_PACKAGE) return
        savedLoader = param.classLoader
        savedSourceDir = param.applicationInfo.sourceDir
        tryInstall()
    }

    /**
     * Read the switch and install the category hooks if enabled. Safe to
     * call repeatedly: returns immediately once installed; a failed install
     * does not set [installed] so a later retry (switch flip / scope
     * restart) can try again.
     */
    private fun tryInstall() {
        synchronized(installLock) {
            if (installed.get()) return
            val loader = savedLoader ?: return
            FeatureConfig.refresh()
            if (!FeatureConfig.enabled) {
                FeatureConfig.reportStatus(FeatureConfig.STATUS_DISABLED, "")
                HookLog.i(TAG, "Rightmost category page disabled by switch, skipping hooks")
                return
            }
            // ColorOS 17 only (minSdk 35 = Android 15 baseline); older ROMs are
            // not attempted because the feature was never approved for ColorOS 16.
            if (Build.VERSION.SDK_INT < 35) {
                FeatureConfig.reportStatus(
                    FeatureConfig.STATUS_UNAVAILABLE,
                    "ColorOS 17 (Android 15+) required",
                )
                HookLog.w(TAG, "ColorOS 17 (Android 15+) required, skipping hooks")
                return
            }
            savedSourceDir?.let { sourceDir ->
                runCatching { LauncherDexResolver.bind(loader, sourceDir) }
                    .onFailure { HookLog.w(TAG, "Launcher APK metadata unavailable", it) }
            }
            val failure = runCatching { LauncherCategoryPageHooker.hook(loader) }.getOrElse { it }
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
