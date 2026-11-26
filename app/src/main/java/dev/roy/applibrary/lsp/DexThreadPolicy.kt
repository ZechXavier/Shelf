package dev.roy.applibrary.lsp

import android.os.StrictMode

internal object DexThreadPolicy {
    fun <T> allowDiskReads(block: () -> T): T {
        val old = StrictMode.allowThreadDiskReads()
        try {
            return block()
        } finally {
            StrictMode.setThreadPolicy(old)
        }
    }

    fun <T> allowDiskWrites(block: () -> T): T {
        val old = StrictMode.allowThreadDiskWrites()
        try {
            return block()
        } finally {
            StrictMode.setThreadPolicy(old)
        }
    }
}
