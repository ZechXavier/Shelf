package dev.roy.applibrary.lsp.route3.catalog

/** One explicit, UI-thread attempt for the chosen app. Generation/window checks are supplied by
 * the committed lab page; supplying a sample does not itself authorize rendering. */
internal class Route3SingleIconDelivery<K : Any, S : Any>(
    private val target: K,
    private val discard: (S) -> Unit,
) {
    private var attempted = false

    fun take(key: K, current: () -> Boolean, acquire: () -> S?, matches: (S) -> Boolean): S? {
        if (key != target || attempted) return null
        // Consume before any external callback to reject synchronous reentry.
        attempted = true
        var held: S? = null
        try {
            if (!current()) return null
            held = acquire() ?: return null
            if (!matches(held) || !current()) return null
            return held.also { held = null }
        } catch (_: Exception) { return null } catch (_: LinkageError) { return null }
        finally { held?.let(discard) }
    }
}
