package dev.roy.applibrary.lsp.route2

/** The caller must justify BOTH independent host-side failure boundaries before invoking factory. */
internal class Route2PlaybackCreationGate(
    private val factoryFailureRollbackVerified: Boolean,
    private val dispatchAndStartAtomic: Boolean,
) {
    val available: Boolean
        get() = factoryFailureRollbackVerified && dispatchAndStartAtomic

    fun <T : Any> create(factory: () -> T): T? {
        if (!available) return null
        return factory()
    }
}
