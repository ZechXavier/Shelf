package dev.roy.applibrary.lsp

import android.util.Log
import dev.roy.applibrary.lsp.compat.ModernHookRuntime

internal object HookLog {
    fun d(tag: String, message: String) {
        ModernHookRuntime.log(Log.DEBUG, tag, message)
    }

    fun i(tag: String, message: String) {
        ModernHookRuntime.log(Log.INFO, tag, message)
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        ModernHookRuntime.log(Log.WARN, tag, message, throwable)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        ModernHookRuntime.log(Log.ERROR, tag, message, throwable)
    }
}
