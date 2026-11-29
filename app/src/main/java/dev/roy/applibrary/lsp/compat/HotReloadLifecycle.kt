package dev.roy.applibrary.lsp.compat

import java.util.concurrent.ConcurrentHashMap

internal object HotReloadLifecycle {
    private data class Entry(val canReload: () -> Boolean, val detach: () -> Unit)
    private val entries = ConcurrentHashMap<String, Entry>()

    @Volatile
    var isRetiring: Boolean = false
        private set

    fun register(key: String, canReload: () -> Boolean, detach: () -> Unit) {
        entries[key] = Entry(canReload, detach)
    }

    fun unregister(key: String) {
        entries.remove(key)
    }
}
