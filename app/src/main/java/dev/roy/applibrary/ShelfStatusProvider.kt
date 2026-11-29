package dev.roy.applibrary

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import dev.roy.applibrary.lsp.FeatureConfig

/**
 * Cross-process Binder heartbeat & status bridge between com.android.launcher and Shelf Manager.
 *
 * Why RemotePreferences status failed previously:
 * In libxposed API 102, XposedModule.getRemotePreferences() inside the hooked process (com.android.launcher)
 * is a READ-ONLY mirror! Calling prefs.edit().putString(...).commit() from the hooked process either throws
 * UnsupportedOperationException or is silently discarded by the daemon, leaving the Manager UI permanently
 * stuck at "尚未上报".
 *
 * Solution:
 * The hooked com.android.launcher process calls ContentResolver.call("content://dev.roy.applibrary.status", "report", ...)
 * passing a live anonymous Binder token, its PID, hook install status, detail message, and active config revision.
 * When Shelf's SettingsActivity queries status, it checks binder.isBinderAlive() — if the launcher process
 * is restarted or killed, isBinderAlive() immediately turns false!
 */
class ShelfStatusProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        when (method) {
            METHOD_REPORT -> {
                if (extras == null) return null
                synchronized(lock) {
                    launcherBinder = extras.getBinder(EXTRA_BINDER)
                    launcherPid = extras.getInt(EXTRA_PID, -1)
                    hookStatus = extras.getString(EXTRA_STATUS, FeatureConfig.STATUS_INSTALLED)
                    hookDetail = extras.getString(EXTRA_DETAIL, "") ?: ""
                    reportTimeMillis = System.currentTimeMillis()
                    activeEnabledState = extras.getBoolean(EXTRA_ENABLED, true)
                    folderThresholdMs = extras.getLong(EXTRA_THRESHOLD_MS, FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS)
                }
                context?.getSharedPreferences(FeatureConfig.GROUP, Context.MODE_PRIVATE)?.edit()
                    ?.putString(FeatureConfig.STATUS_KEY, hookStatus)
                    ?.putString(FeatureConfig.STATUS_DETAIL_KEY, hookDetail)
                    ?.putLong(FeatureConfig.STATUS_TIME_KEY, reportTimeMillis)
                    ?.apply()
                return Bundle().apply { putBoolean("ok", true) }
            }
            METHOD_GET_CONFIG -> {
                val prefs = context?.getSharedPreferences(FeatureConfig.GROUP, Context.MODE_PRIVATE) ?: return null
                return Bundle().apply {
                    if (prefs.contains(FeatureConfig.KEY)) putBoolean(EXTRA_ENABLED, prefs.getBoolean(FeatureConfig.KEY, false))
                    if (prefs.contains(FeatureConfig.KEY_FOLDER_THRESHOLD_MS)) putLong(EXTRA_THRESHOLD_MS,
                        prefs.getLong(FeatureConfig.KEY_FOLDER_THRESHOLD_MS, FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS))
                }
            }
            METHOD_QUERY -> {
                return querySnapshotBundle()
            }
        }
        return null
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "dev.roy.applibrary.status"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")
        const val METHOD_REPORT = "report_hook_status"
        const val METHOD_GET_CONFIG = "get_config"
        const val METHOD_QUERY = "query_hook_status"

        const val EXTRA_BINDER = "binder"
        const val EXTRA_PID = "pid"
        const val EXTRA_STATUS = "status"
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_TIME = "time"
        const val EXTRA_ALIVE = "alive"
        const val EXTRA_ENABLED = "enabled"
        const val EXTRA_THRESHOLD_MS = "threshold_ms"

        private val lock = Any()
        private var launcherBinder: IBinder? = null
        private var launcherPid: Int = -1
        private var hookStatus: String? = null
        private var hookDetail: String = ""
        private var reportTimeMillis: Long = 0L
        private var activeEnabledState: Boolean = false
        private var folderThresholdMs: Long = FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS

        /** Process-local heartbeat token held alive by the hooked com.android.launcher process. */
        private val heartbeatToken: Binder by lazy { Binder() }

        /**
         * Called from the hooked com.android.launcher process to push live status + Binder heartbeat
         * to the Shelf module app process.
         */
        fun reportFromHook(
            context: Context,
            status: String,
            detail: String = "",
            enabled: Boolean = FeatureConfig.enabled,
            thresholdMs: Long = FeatureConfig.folderReturnThresholdMs,
        ) {
            runCatching {
                val bundle = Bundle().apply {
                    putBinder(EXTRA_BINDER, heartbeatToken)
                    putInt(EXTRA_PID, Process.myPid())
                    putString(EXTRA_STATUS, status)
                    putString(EXTRA_DETAIL, detail.take(200))
                    putBoolean(EXTRA_ENABLED, enabled)
                    putLong(EXTRA_THRESHOLD_MS, thresholdMs)
                }
                context.contentResolver.call(CONTENT_URI, METHOD_REPORT, null, bundle)
            }
        }

        fun querySnapshotBundle(): Bundle = synchronized(lock) {
            val alive = launcherBinder?.isBinderAlive == true
            if (!alive && launcherBinder != null) {
                launcherBinder = null
                launcherPid = -1
            }
            Bundle().apply {
                putBoolean(EXTRA_ALIVE, alive)
                putInt(EXTRA_PID, if (alive) launcherPid else -1)
                putString(EXTRA_STATUS, if (alive) hookStatus else null)
                putString(EXTRA_DETAIL, hookDetail)
                putLong(EXTRA_TIME, reportTimeMillis)
                putBoolean(EXTRA_ENABLED, activeEnabledState)
                putLong(EXTRA_THRESHOLD_MS, folderThresholdMs)
            }
        }
    }
}
