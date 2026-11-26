package dev.roy.applibrary.lsp

import android.content.Context
import android.content.SharedPreferences
import dev.roy.applibrary.ShelfStatusProvider

/**
 * Single source of truth for Shelf configuration via libxposed RemotePreferences ("lsp_features").
 *
 * v1.1.0 enhancements:
 * 1. Added configurable folder return threshold (`folder_return_threshold_ms`, default 5000ms).
 * 2. Fixed status reporting: libxposed API 102 RemotePreferences is read-only inside the hooked
 *    host process (`com.android.launcher`). `reportStatus` now reports directly to `ShelfStatusProvider`
 *    via ContentResolver + live Binder heartbeat token whenever a host Context is available, while
 *    keeping a process-local cache so any later Context attachment flushes the report immediately.
 */
internal object FeatureConfig {
    const val GROUP = "lsp_features"
    const val KEY = "launcher_rightmost_categories"
    const val KEY_FOLDER_THRESHOLD_MS = "launcher_folder_return_threshold_ms"
    const val DEFAULT_FOLDER_RETURN_THRESHOLD_MS = 5_000L

    // Theme preferences (stored locally in module app)
    const val KEY_THEME_MODE = "shelf_theme_mode" // 0 = Follow System, 1 = Light, 2 = Dark
    const val KEY_OLED_BLACK = "shelf_oled_pure_black" // true = #000000 pure black, false = #121316 dark surface

    // READY/revision handshake
    const val READY_KEY = "__applib_snapshot_ready"
    const val REVISION_KEY = "__applib_snapshot_revision"

    // Hook-side install report keys
    const val STATUS_KEY = "hook_status"
    const val STATUS_DETAIL_KEY = "hook_status_detail"
    const val STATUS_TIME_KEY = "hook_status_time"
    const val STATUS_INSTALLED = "installed"
    const val STATUS_DISABLED = "disabled_switch"
    const val STATUS_UNAVAILABLE = "unavailable"
    const val STATUS_PREFS_UNAVAILABLE = "prefs_unavailable"

    @Volatile
    var enabled: Boolean = false

    @Volatile
    var folderReturnThresholdMs: Long = DEFAULT_FOLDER_RETURN_THRESHOLD_MS

    /** Read accessor used by the hook side (v1.3.0 Rules/Hooker call this). */
    fun currentFolderThresholdMs(): Long = folderReturnThresholdMs

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var hostContext: Context? = null

    private data class Report(val status: String, val detail: String)
    @Volatile private var report: Report? = null
    private val reports = DeferredStatus(java.util.concurrent.Executors.newSingleThreadExecutor { job ->
        Thread(job, "Shelf-status").apply { isDaemon = true }
    }) {
        val ctx = hostContext
        val cached = report
        if (ctx != null && cached != null) ShelfStatusProvider.reportFromHook(
            context = ctx, status = cached.status, detail = cached.detail,
            enabled = enabled, thresholdMs = folderReturnThresholdMs,
        )
    }

    @Volatile
    var onEnabled: (() -> Unit)? = null

    @Volatile
    var onDisabled: (() -> Unit)? = null

    // Android preferences may retain listeners weakly. Keep the live hook listener owned here.
    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
        val previous = enabled
        readPreferences(sp)
        if (previous != enabled) {
            if (enabled) onEnabled?.invoke() else onDisabled?.invoke()
        }
        flushStatusToProvider()
    }

    fun pushEntries(
        checked: Boolean,
        revision: Long,
        thresholdMs: Long = DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
    ): Map<String, Any> = mapOf(
        KEY to checked,
        KEY_FOLDER_THRESHOLD_MS to thresholdMs.coerceIn(0L, 60_000L),
        READY_KEY to true,
        REVISION_KEY to revision,
    )

    fun attach(p: SharedPreferences) {
        val previous = prefs
        if (previous === p) return
        runCatching { previous?.unregisterOnSharedPreferenceChangeListener(changeListener) }
        prefs = p
        refresh()
        runCatching { p.registerOnSharedPreferenceChangeListener(changeListener) }
    }

    fun bindHostContext(context: Context) {
        val appCtx = context.applicationContext ?: context
        val isNew = hostContext == null
        hostContext = appCtx
        if (isNew) {
            flushStatusToProvider()
        }
    }

    fun refresh() {
        prefs?.let(::readPreferences)
    }

    private fun readPreferences(prefs: SharedPreferences) {
        enabled = prefs.getBoolean(KEY, false)
        folderReturnThresholdMs = prefs.getLong(
            KEY_FOLDER_THRESHOLD_MS, DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
        ).coerceIn(0L, 60_000L)
    }

    /**
     * Report the hook install outcome back to the module app via ShelfStatusProvider
     * (cross-process Binder heartbeat). Prefer losing telemetry to blocking the host lifecycle.
     */
    fun reportStatus(status: String, detail: String) {
        report = Report(status, detail.take(200))
        flushStatusToProvider()
    }

    fun flushStatusToProvider() {
        if (hostContext != null && report != null) reports.signal()
    }
}
