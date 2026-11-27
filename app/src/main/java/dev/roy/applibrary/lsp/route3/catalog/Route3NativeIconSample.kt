package dev.roy.applibrary.lsp.route3.catalog

/** Admission for one diagnostic icon, not a resolver or runtime observer. No View, OEM model,
 * cache, or mutable Drawable crosses the evidence boundary. Generations are assigned by the
 * eventual collector; they must change on the corresponding lifetime change. UI thread only. */
internal class Route3NativeIconSample<K : Any>(private val target: K, private val scope: Scope) {
    data class Scope(
        val process: Long,
        val window: Long,
        val catalog: Long,
        val appearance: Long,
        val display: Int,
        val densityDpi: Int,
    ) {
        internal fun valid() = process > 0 && window > 0 && catalog > 0 && appearance > 0 && display == 0 && densityDpi > 0
    }

    enum class MaterialKind { Workspace, Drawer, PlatformFallback, Placeholder, Unknown }

    /** Item identity must be exact component plus profile. This is evidence from a completed
     * native workspace bind, not a guessed style or a bitmap produced by LauncherApps. */
    data class Observed<K>(val app: K, val scope: Scope, val nativeBind: Long, val kind: MaterialKind)

    /** Ownership of a newly allocated, unpublished result stays with this handle until accepted.
     * Rejection discards only that owned result, never an icon still used by Launcher. */
    interface Owned<T : Any> {
        val material: T
        fun discard()
    }

    private var used = false

    fun <T : Any> acquire(
        evidence: Observed<K>,
        currentScope: () -> Scope?,
        takeOwned: (Observed<K>) -> Owned<T>?,
    ): Owned<T>? {
        if (used || !scope.valid() || evidence.app != target || evidence.scope != scope ||
            evidence.kind != MaterialKind.Workspace || evidence.nativeBind <= 0) return null
        used = true // This exact diagnostic acquisition cannot be reentered or retried.
        var staged: Owned<T>? = null
        try {
            if (currentScope() != scope) return null
            staged = takeOwned(evidence) ?: return null
            if (currentScope() != scope) return null
            return staged.also { staged = null }
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        } finally {
            try { staged?.discard() } catch (_: Exception) { } catch (_: LinkageError) { }
        }
    }
}
