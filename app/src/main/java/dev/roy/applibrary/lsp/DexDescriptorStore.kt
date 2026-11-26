package dev.roy.applibrary.lsp

import java.util.concurrent.ConcurrentHashMap

internal class DexDescriptorStore {
    private val cache = ConcurrentHashMap<String, String>()

    fun get(key: String): String? = cache[key]

    fun put(key: String, descriptor: String) {
        cache[key] = descriptor
    }

    fun clear() {
        cache.clear()
    }
}
