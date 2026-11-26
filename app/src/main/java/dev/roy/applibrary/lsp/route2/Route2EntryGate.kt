package dev.roy.applibrary.lsp.route2

/** Receives a classified desktop entry before the adapter considers cancelling native input.
 * The result is a preparation token, not permission to consume MOVE or publish Visible. */
internal class Route2EntryGate(private val coordinator: Route2Coordinator) {
    sealed interface Result {
        data object NativePassThrough : Result
        data class MissingCapabilities(val reasons: Set<Route2Capabilities.Missing>) : Result
        data object Unavailable : Result
        data class Preparing(val token: TransitionToken) : Result
    }

    fun tryPrepare(origin: EntryOrigin, capabilities: () -> Route2Capabilities): Result {
        if (origin == EntryOrigin.NativeDrawer) return Result.NativePassThrough
        val missing = try { capabilities().missingForLibrary() } catch (_: Exception) { return Result.Unavailable }
        if (missing.isNotEmpty()) return Result.MissingCapabilities(missing)
        return coordinator.begin(origin)?.let(Result::Preparing) ?: Result.Unavailable
    }
}
