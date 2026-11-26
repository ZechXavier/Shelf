package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction

/** The live adapter's single authority for logical Library ownership in one OEM Activity.
 * Playback and category bindings decide if their own leases are valid, not whether a later
 * callback may publish another session. UI thread only; no host methods are invoked here. */
internal class Route2WindowSession {
    class Attempt internal constructor(val direction: Direction, val diagnosticId: Long)

    enum class Result { Refused, Committed, Cancelled, Uncertain }
    class Cleanup internal constructor(val restoreIfOwned: Boolean)
    class Completion internal constructor(val cleanup: Cleanup?)

    private sealed interface State {
        data object Idle : State
        data class Entering(val attempt: Attempt) : State
        data class Showing(val entry: Attempt) : State
        data class Exiting(val entry: Attempt, val attempt: Attempt) : State
        data class Releasing(val task: Cleanup, val next: State) : State
        data object Retired : State
        data object Disposed : State
    }

    private var state: State = State.Idle
    val entry: Attempt? get() = (state as? State.Showing)?.entry
    val active: Attempt? get() = when (val s = state) {
        is State.Entering -> s.attempt
        is State.Exiting -> s.attempt
        else -> null
    }
    val ended: Boolean get() = state == State.Disposed
    val eligible: Boolean get() = state == State.Idle || state is State.Showing

    fun begin(direction: Direction, diagnosticId: Long): Attempt? = when (val s = state) {
        State.Idle -> if (direction != Direction.Enter) null else Attempt(direction, diagnosticId).also { state = State.Entering(it) }
        is State.Showing -> if (direction != Direction.Exit) null else Attempt(direction, diagnosticId).also { state = State.Exiting(s.entry, it) }
        else -> null
    }

    /** Committed means native endpoints were proved by the driver; ownedCategory is fresh
     * evidence that the original category content still belongs to this entry. */
    fun finish(attempt: Attempt, result: Result, ownedCategory: Boolean): Completion? {
        if (active !== attempt) return null
        if (result == Result.Uncertain) return Completion(release(restore = false, State.Retired))
        return when (val s = state) {
            is State.Entering -> when {
                result != Result.Committed -> Completion(release(restore = true, State.Idle))
                !ownedCategory -> Completion(release(restore = false, State.Idle))
                else -> keep(s.attempt)
            }
            is State.Exiting -> when {
                result == Result.Committed -> Completion(release(restore = true, State.Idle))
                ownedCategory -> keep(s.entry)
                else -> Completion(release(restore = false, State.Idle))
            }
            else -> null
        }
    }

    private fun keep(entry: Attempt): Completion {
        state = State.Showing(entry)
        return Completion(null)
    }

    private fun release(restore: Boolean, next: State): Cleanup = Cleanup(restore).also {
        state = State.Releasing(it, next)
    }

    fun released(task: Cleanup, success: Boolean) {
        val s = state as? State.Releasing ?: return
        if (s.task === task) state = if (success) s.next else State.Retired
    }

    /** Observations of external navigation may be delivered later; they only revoke the matching
     * live entry and never restore a tab after another owner has taken over. */
    fun externalExit(observedEntry: Attempt): Cleanup? {
        if (entry !== observedEntry) return null
        return release(restore = false, State.Idle)
    }

    fun dispose(): Boolean {
        if (ended) return false
        state = State.Disposed
        return true
    }
}
