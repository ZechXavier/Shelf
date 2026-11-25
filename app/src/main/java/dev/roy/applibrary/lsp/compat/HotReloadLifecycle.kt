package dev.roy.applibrary.lsp.compat

/**
 * Hot-reload shim: the standalone module has no hot reload. register() is a
 * no-op and isRetiring is always false; apply switch/code changes by
 * restarting the launcher scope in LSPosed (see BUILD_NOTES.md).
 */
internal object HotReloadLifecycle {
    @Volatile
    var isRetiring: Boolean = false

    fun register(key: String, canReload: () -> Boolean, detach: () -> Unit) {
        // No-op by design.
    }

    fun <T> withInfrastructureHook(fallback: () -> T, block: () -> T): T = block()
}
