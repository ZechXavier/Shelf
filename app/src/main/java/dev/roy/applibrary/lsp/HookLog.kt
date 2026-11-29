package dev.roy.applibrary.lsp

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.util.Log
import dev.roy.applibrary.ShelfStatusProvider
import dev.roy.applibrary.lsp.compat.ModernHookRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object HookLog {
    private const val LOGCAT_TAG = "AppLibrary-LSP"
    private val pendingQueue = ConcurrentLinkedQueue<String>()
    private val flushScheduled = AtomicBoolean(false)
    private val logFlushExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shelf-log-flusher").apply { isDaemon = true }
    }

    fun d(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.DEBUG, "D", tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.INFO, "I", tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.WARN, "W", tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.ERROR, "E", tag, message, throwable)

    private fun write(priority: Int, level: String, tag: String, message: String, throwable: Throwable?) {
        ModernHookRuntime.log(priority, LOGCAT_TAG, "[$tag] $message", throwable)
        runCatching {
            val timeStr = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            val errSuffix = if (throwable != null) " | ${throwable.javaClass.simpleName}: ${throwable.message}" else ""
            val formatted = "$timeStr [${Process.myPid()}] $level/$tag: $message$errSuffix"
            pendingQueue.offer(formatted)
            scheduleFlush()
        }
    }

    private fun scheduleFlush() {
        if (!flushScheduled.compareAndSet(false, true)) return
        logFlushExecutor.execute {
            try {
                Thread.sleep(250L)
                val batch = ArrayList<String>(64)
                while (batch.size < 120) {
                    val item = pendingQueue.poll() ?: break
                    batch.add(item)
                }
                if (batch.isNotEmpty()) {
                    val app = currentHostApplication()
                    if (app != null) {
                        val extras = Bundle().apply {
                            putStringArrayList(ShelfStatusProvider.EXTRA_LOG_LINES, batch)
                        }
                        val uri = Uri.parse("content://${ShelfStatusProvider.AUTHORITY}")
                        app.contentResolver.call(uri, ShelfStatusProvider.METHOD_APPEND_LOGS, null, extras)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                flushScheduled.set(false)
                if (!pendingQueue.isEmpty()) {
                    scheduleFlush()
                }
            }
        }
    }

    private fun currentHostApplication(): Application? = runCatching {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val method = activityThreadClass.getDeclaredMethod("currentApplication")
        method.isAccessible = true
        method.invoke(null) as? Application
    }.getOrNull()
}
