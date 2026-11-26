package dev.roy.applibrary.lsp

/** One Launcher instance owns at most one return. No Android or animation objects are required by the policy. */
internal class ShelfReturnSession<T : Any> {
    enum class Phase { Pending, Launched, Backgrounded, Returning }
    enum class FolderTarget { Grid, Expanded }

    class Launch<T> internal constructor(val source: T, val startedAtMs: Long, val fromFolder: Boolean) {
        var phase = Phase.Pending
            internal set
        var folderTarget: FolderTarget? = null
            private set

        private var recoveryAttempted = false

        fun takeRecovery(): Boolean {
            if (recoveryAttempted) return false
            recoveryAttempted = true
            return true
        }

        fun freezeTarget(nowMs: Long, thresholdMs: Long, folderAvailable: Boolean): FolderTarget =
            folderTarget ?: (if (fromFolder && folderAvailable && thresholdMs > 0 &&
                nowMs - startedAtMs in 0..thresholdMs) FolderTarget.Expanded else FolderTarget.Grid)
                .also { folderTarget = it }
    }

    var current: Launch<T>? = null
        private set

    val retainsPanel: Boolean get() = current?.phase?.let { it != Phase.Pending } == true

    /** Multiple native hooks can describe the same launch before Launcher pauses. */
    fun begin(source: T, nowMs: Long, fromFolder: Boolean): Launch<T>? {
        if (current != null) return null
        return Launch(source, nowMs, fromFolder).also { current = it }
    }

    fun confirm(launch: Launch<T>) {
        if (current === launch && launch.phase == Phase.Pending) launch.phase = Phase.Launched
    }

    fun pause() {
        current?.let {
            if (it.phase != Phase.Returning) it.phase = Phase.Backgrounded
        }
    }

    fun returning(): Launch<T>? = current?.takeIf { it.phase == Phase.Backgrounded || it.phase == Phase.Returning }
        ?.also { it.phase = Phase.Returning }

    fun clear(launch: Launch<T>? = current): Boolean {
        if (launch == null || current !== launch) return false
        current = null
        return true
    }
}
