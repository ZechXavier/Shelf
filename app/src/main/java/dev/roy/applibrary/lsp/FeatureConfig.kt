package dev.roy.applibrary.lsp

import android.content.SharedPreferences

/**
 * Single source of truth for the on/off switch: libxposed RemotePreferences,
 * group "lsp_features", key "launcher_rightmost_categories" (same group/key as
 * ONEXTBox, so users migrating from ONEXTBox keep their switch state).
 * The hook process caches the value; the entry refreshes it on every package
 * load and listens for changes.
 *
 * v1.0.1: the hook side also writes its install report back through the same
 * RemotePreferences (STATUS_* keys) so the settings page can show whether the
 * hooks actually installed, without the user reading logcat.
 */
internal object FeatureConfig {
    const val GROUP = "lsp_features"
    const val KEY = "launcher_rightmost_categories"

    // READY/revision handshake (same idea as upstream's __onextbox_api102_*
    // keys, renamed): the settings page bumps the revision on every write so
    // the hook side can tell a fresh snapshot from a stale file observation.
    const val READY_KEY = "__applib_snapshot_ready"
    const val REVISION_KEY = "__applib_snapshot_revision"

    // Hook-side install report, written by the launcher process via
    // RemotePreferences and read by SettingsActivity.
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
    private var prefs: SharedPreferences? = null

    /**
     * Called on the listener thread when the switch flips false -> true.
     * The entry sets this to re-run tryInstall() on the main thread.
     * Null until the entry wires it up; refresh() never fires it.
     */
    @Volatile
    var onEnabled: (() -> Unit)? = null

    /**
     * The exact key/value set pushed to the framework daemon for one switch
     * change (v1.0.2). Pure: unit-testable without Android. The daemon's
     * RemotePreferences database is the only store the hook side reads, so
     * these three entries — not the local file — are the real sync payload.
     */
    fun pushEntries(checked: Boolean, revision: Long): Map<String, Any> = mapOf(
        KEY to checked,
        READY_KEY to true,
        REVISION_KEY to revision,
    )

    fun attach(p: SharedPreferences) {
        prefs = p
        refresh()
        runCatching {
            p.registerOnSharedPreferenceChangeListener { sp, _ ->
                val old = enabled
                enabled = sp.getBoolean(KEY, false)
                if (!old && enabled) onEnabled?.invoke()
            }
        }
    }

    fun refresh() {
        prefs?.let { enabled = it.getBoolean(KEY, false) }
    }

    /**
     * Report the hook install outcome back to the module app's prefs file
     * (via RemotePreferences). Best effort: failures are swallowed so a
     * status-write problem can never break hook installation.
     */
    fun reportStatus(status: String, detail: String) {
        runCatching {
            prefs?.edit()
                ?.putString(STATUS_KEY, status)
                ?.putString(STATUS_DETAIL_KEY, detail.take(200))
                ?.putLong(STATUS_TIME_KEY, System.currentTimeMillis())
                ?.commit()
        }
    }
}
