package dev.roy.applibrary

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import dev.roy.applibrary.lsp.FeatureConfig

/**
 * Cross-process status, heartbeat, config, and live diagnostic log provider.
 */
class ShelfStatusProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        val prefs = ctx.getSharedPreferences(FeatureConfig.GROUP, Context.MODE_PRIVATE)
        val out = Bundle()
        when (method) {
            METHOD_REPORT_STATUS -> {
                if (extras != null) {
                    val status = extras.getString(EXTRA_STATUS, FeatureConfig.STATUS_INSTALLED)
                    val detail = extras.getString(EXTRA_DETAIL, "")
                    val time = extras.getLong(EXTRA_TIME, System.currentTimeMillis())
                    val pid = extras.getInt(EXTRA_PID, -1)
                    val activeEnabled = extras.getBoolean(EXTRA_ENABLED, true)
                    val activeThreshold = extras.getLong(
                        EXTRA_THRESHOLD_MS,
                        FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                    )
                    val binder = extras.getBinder(EXTRA_HEARTBEAT_BINDER)
                    synchronized(lock) {
                        lastStatus = status
                        lastDetail = detail.orEmpty()
                        lastTime = time
                        lastPid = pid
                        lastActiveEnabled = activeEnabled
                        lastActiveThresholdMs = activeThreshold
                        if (binder != null) {
                            heartbeatBinder = binder
                        }
                    }
                    prefs.edit()
                        .putString(FeatureConfig.STATUS_KEY, status)
                        .putString(FeatureConfig.STATUS_DETAIL_KEY, detail)
                        .putLong(FeatureConfig.STATUS_TIME_KEY, time)
                        .putInt(KEY_LAST_PID, pid)
                        .apply()
                    out.putBoolean(EXTRA_OK, true)
                }
            }

            METHOD_GET_CONFIG -> {
                val enabled = prefs.getBoolean(FeatureConfig.KEY, true)
                val threshold = prefs.getLong(
                    FeatureConfig.KEY_FOLDER_THRESHOLD_MS,
                    FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                )
                val revision = prefs.getLong(FeatureConfig.REVISION_KEY, 0L)
                out.putBoolean(EXTRA_ENABLED, enabled)
                out.putLong(EXTRA_THRESHOLD_MS, threshold)
                out.putLong(EXTRA_REVISION, revision)
            }

            METHOD_QUERY_SNAPSHOT -> {
                return querySnapshotBundle()
            }

            METHOD_APPEND_LOGS -> {
                val lines = extras?.getStringArrayList(EXTRA_LOG_LINES)
                if (!lines.isNullOrEmpty()) {
                    appendLogsInternal(lines)
                }
                out.putBoolean(EXTRA_OK, true)
            }

            METHOD_GET_LOGS -> {
                out.putString(EXTRA_LOG_TEXT, readAllLogsText())
            }

            METHOD_CLEAR_LOGS -> {
                clearLogsInternal()
                out.putBoolean(EXTRA_OK, true)
            }
        }
        return out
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
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "dev.roy.applibrary.status"
        const val METHOD_REPORT_STATUS = "report_status"
        const val METHOD_GET_CONFIG = "get_config"
        const val METHOD_QUERY_SNAPSHOT = "query_snapshot"
        const val METHOD_APPEND_LOGS = "append_logs"
        const val METHOD_GET_LOGS = "get_logs"
        const val METHOD_CLEAR_LOGS = "clear_logs"

        const val EXTRA_OK = "ok"
        const val EXTRA_STATUS = "status"
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_TIME = "time"
        const val EXTRA_PID = "pid"
        const val EXTRA_ALIVE = "alive"
        const val EXTRA_ENABLED = "enabled"
        const val EXTRA_THRESHOLD_MS = "threshold_ms"
        const val EXTRA_REVISION = "revision"
        const val EXTRA_HEARTBEAT_BINDER = "heartbeat_binder"
        const val EXTRA_LOG_LINES = "log_lines"
        const val EXTRA_LOG_TEXT = "log_text"

        private const val KEY_LAST_PID = "last_launcher_pid"
        private const val MAX_LOG_ENTRIES = 500
        private val lock = Any()
        private val logLock = Any()
        private val logRing = ArrayDeque<String>(MAX_LOG_ENTRIES)

        @Volatile
        private var heartbeatBinder: IBinder? = null

        @Volatile
        private var lastStatus: String? = null

        @Volatile
        private var lastDetail: String = ""

        @Volatile
        private var lastTime: Long = 0L

        @Volatile
        private var lastPid: Int = -1

        @Volatile
        private var lastActiveEnabled: Boolean = true

        @Volatile
        private var lastActiveThresholdMs: Long = FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS

        fun appendLogsInternal(lines: List<String>) {
            synchronized(logLock) {
                for (line in lines) {
                    if (logRing.size >= MAX_LOG_ENTRIES) {
                        logRing.removeFirst()
                    }
                    logRing.addLast(line)
                }
            }
        }

        fun readAllLogsText(): String = synchronized(logLock) {
            if (logRing.isEmpty()) "" else logRing.joinToString("\n")
        }

        fun clearLogsInternal() {
            synchronized(logLock) {
                logRing.clear()
            }
        }

        fun querySnapshotBundle(): Bundle {
            val b = Bundle()
            synchronized(lock) {
                val alive = heartbeatBinder?.isBinderAlive == true
                b.putBoolean(EXTRA_ALIVE, alive)
                b.putString(EXTRA_STATUS, lastStatus)
                b.putString(EXTRA_DETAIL, lastDetail)
                b.putLong(EXTRA_TIME, lastTime)
                b.putInt(EXTRA_PID, if (alive) lastPid else -1)
                b.putBoolean(EXTRA_ENABLED, lastActiveEnabled)
                b.putLong(EXTRA_THRESHOLD_MS, lastActiveThresholdMs)
            }
            return b
        }
    }
}
