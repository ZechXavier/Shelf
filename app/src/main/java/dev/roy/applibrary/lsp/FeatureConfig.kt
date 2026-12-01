package dev.roy.applibrary.lsp

import android.app.Application
import android.content.SharedPreferences
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import dev.roy.applibrary.ShelfStatusProvider
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object FeatureConfig {
    const val GROUP = "lsp_features"
    const val KEY = "launcher_rightmost_categories"
    const val KEY_FOLDER_THRESHOLD_MS = "folder_return_threshold_ms"
    const val KEY_THEME_MODE = "shelf_theme_mode"
    const val KEY_OLED_BLACK = "shelf_oled_black"
    const val DEFAULT_FOLDER_RETURN_THRESHOLD_MS = 5_000L

    const val READY_KEY = "__applib_snapshot_ready"
    const val REVISION_KEY = "__applib_snapshot_revision"

    const val STATUS_KEY = "hook_status"
    const val STATUS_DETAIL_KEY = "hook_status_detail"
    const val STATUS_TIME_KEY = "hook_status_time"
    const val STATUS_INSTALLED = "installed"
    const val STATUS_DISABLED = "disabled_switch"
    const val STATUS_UNAVAILABLE = "unavailable"
    const val STATUS_PREFS_UNAVAILABLE = "prefs_unavailable"

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var folderReturnThresholdMs: Long = DEFAULT_FOLDER_RETURN_THRESHOLD_MS

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    var onEnabled: (() -> Unit)? = null

    private val heartbeatBinder by lazy { Binder() }
    @Volatile private var hostApp: Application? = null
    @Volatile private var lastReport: Pair<String, String>? = null

    fun bindHostContext(context: android.content.Context) {
        hostApp = context as? Application ?: context.applicationContext as? Application
        syncFromProviderAsync()
        lastReport?.let { (status, detail) -> reportStatus(status, detail) }
    }
    private val ipcExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shelf-ipc-worker").apply { isDaemon = true }
    }
    private val syncInFlight = AtomicBoolean(false)

    fun pushEntries(
        checked: Boolean,
        revision: Long,
        thresholdMs: Long = DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
    ): Map<String, Any> = mapOf(
        KEY to checked,
        KEY_FOLDER_THRESHOLD_MS to thresholdMs,
        READY_KEY to true,
        REVISION_KEY to revision,
    )

    fun attach(p: SharedPreferences) {
        prefs = p
        refreshFromPrefsOnly()
        syncFromProviderAsync()
        runCatching {
            p.registerOnSharedPreferenceChangeListener { sp, _ ->
                val old = enabled
                if (sp.contains(KEY)) {
                    enabled = sp.getBoolean(KEY, true)
                }
                if (sp.contains(KEY_FOLDER_THRESHOLD_MS)) {
                    folderReturnThresholdMs = sp.getLong(
                        KEY_FOLDER_THRESHOLD_MS,
                        DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                    ).coerceIn(0L, 60_000L)
                }
                if (!old && enabled) onEnabled?.invoke()
            }
        }
    }

    private fun refreshFromPrefsOnly() {
        val sp = prefs
        if (sp != null) {
            if (sp.contains(KEY)) {
                enabled = sp.getBoolean(KEY, true)
            }
            if (sp.contains(KEY_FOLDER_THRESHOLD_MS)) {
                folderReturnThresholdMs = sp.getLong(
                    KEY_FOLDER_THRESHOLD_MS,
                    DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                ).coerceIn(0L, 60_000L)
            }
        }
    }

    /**
     * Non-blocking refresh: reads in-memory / RemotePreferences immediately on the calling thread,
     * and dispatches any cross-process ContentProvider query to `ipcExecutor` so the Launcher UI
     * thread NEVER blocks waiting on `dev.roy.applibrary` (which ColorOS Hans freezer may suspend!).
     */
    fun refresh() {
        refreshFromPrefsOnly()
        syncFromProviderAsync()
    }

    fun currentFolderThresholdMs(): Long {
        val sp = prefs
        if (sp != null && sp.contains(KEY_FOLDER_THRESHOLD_MS)) {
            folderReturnThresholdMs = sp.getLong(
                KEY_FOLDER_THRESHOLD_MS,
                DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
            ).coerceIn(0L, 60_000L)
        }
        return folderReturnThresholdMs
    }

    private fun syncFromProviderAsync() {
        if (!syncInFlight.compareAndSet(false, true)) return
        ipcExecutor.execute {
            try {
                val app = currentHostApplication() ?: return@execute
                val uri = Uri.parse("content://${ShelfStatusProvider.AUTHORITY}")
                val bundle = app.contentResolver.call(uri, ShelfStatusProvider.METHOD_GET_CONFIG, null, null)
                if (bundle != null) {
                    val sp = prefs
                    if ((sp == null || !sp.contains(KEY)) && bundle.containsKey(ShelfStatusProvider.EXTRA_ENABLED)) {
                        enabled = bundle.getBoolean(ShelfStatusProvider.EXTRA_ENABLED, true)
                    }
                    if (bundle.containsKey(ShelfStatusProvider.EXTRA_THRESHOLD_MS)) {
                        folderReturnThresholdMs = bundle.getLong(
                            ShelfStatusProvider.EXTRA_THRESHOLD_MS,
                            DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                        ).coerceIn(0L, 60_000L)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                syncInFlight.set(false)
            }
        }
    }

    fun reportStatus(status: String, detail: String) {
        val now = System.currentTimeMillis()
        val trimmedDetail = detail.take(200)
        lastReport = status to trimmedDetail
        val pid = Process.myPid()
        val currentEnabled = enabled
        val currentThreshold = folderReturnThresholdMs
        runCatching {
            prefs?.edit()
                ?.putString(STATUS_KEY, status)
                ?.putString(STATUS_DETAIL_KEY, trimmedDetail)
                ?.putLong(STATUS_TIME_KEY, now)
                ?.commit()
        }
        ipcExecutor.execute {
            runCatching {
                val app = currentHostApplication() ?: return@runCatching
                val extras = Bundle().apply {
                    putString(ShelfStatusProvider.EXTRA_STATUS, status)
                    putString(ShelfStatusProvider.EXTRA_DETAIL, trimmedDetail)
                    putLong(ShelfStatusProvider.EXTRA_TIME, now)
                    putInt(ShelfStatusProvider.EXTRA_PID, pid)
                    putBoolean(ShelfStatusProvider.EXTRA_ENABLED, currentEnabled)
                    putLong(ShelfStatusProvider.EXTRA_THRESHOLD_MS, currentThreshold)
                    putBinder(ShelfStatusProvider.EXTRA_HEARTBEAT_BINDER, heartbeatBinder)
                }
                val uri = Uri.parse("content://${ShelfStatusProvider.AUTHORITY}")
                app.contentResolver.call(uri, ShelfStatusProvider.METHOD_REPORT_STATUS, null, extras)
            }
        }
    }

    private fun currentHostApplication(): Application? = hostApp ?: runCatching {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val method = activityThreadClass.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Application
    }.getOrNull()
}
