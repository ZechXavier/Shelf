package dev.roy.applibrary.lsp.route2

/** The original OEM container, controller and store as one identity for a window generation. */
internal class NativeSurface(
    val container: Any,
    val controller: Any,
    val store: Any,
) {
    fun hasSameIdentity(other: NativeSurface): Boolean =
        container === other.container && controller === other.controller && store === other.store
}
