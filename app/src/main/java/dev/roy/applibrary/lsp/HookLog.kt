package dev.roy.applibrary.lsp

import android.util.Log
import dev.roy.applibrary.lsp.compat.ModernHookRuntime

/** Hook diagnostics to logcat (shim, from ONEXTBox). Logcat tag: AppLibrary-LSP. */
internal object HookLog {
    private const val LOGCAT_TAG = "AppLibrary-LSP"

    fun d(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.DEBUG, tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.INFO, tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.WARN, tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        write(Log.ERROR, tag, message, throwable)

    private fun write(priority: Int, tag: String, message: String, throwable: Throwable?) {
        ModernHookRuntime.log(priority, LOGCAT_TAG, "[$tag] $message", throwable)
    }
}
