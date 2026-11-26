package dev.roy.applibrary.lsp.route2

/**
 * Ownership protocol for one OEM StateManager playback. A preview is still Shelf-owned until
 * dispatchOnStart. From that exact call onward, StateManager listeners can publish a destination
 * synchronously, before AnimatorPlaybackController.start() has actually started the player.
 * Reentrant interruption in that gap is deferred until the same playback has either been started
 * or another native owner has demonstrably replaced it. Cleanup is never inferred from a deadline.
 */
internal class Route2PlaybackLease {
    enum class Stage { Preview, Dispatching, Starting, Playing, Done }
    enum class Action { None, ResetOwnedPreview, ContinueCommitByStartingSamePlayer, PreserveNativeOwner, HostTookOver }

    var stage: Stage = Stage.Preview
        private set
    var interruptionPending: Boolean = false
        private set

    fun beginDispatch(owned: Boolean): Boolean {
        if (stage != Stage.Preview || !owned) return false
        stage = Stage.Dispatching
        return true
    }

    fun dispatchReturned(stillOwned: Boolean): Action {
        if (stage != Stage.Dispatching) return Action.PreserveNativeOwner
        if (!stillOwned) {
            stage = Stage.Done
            return Action.HostTookOver
        }
        // Native start already published the target state. Starting this exact player is safer
        // than leaving StateManager with a target and an unstarted playbackController.
        stage = Stage.Starting
        return Action.ContinueCommitByStartingSamePlayer
    }

    fun rootStarted() {
        if (stage == Stage.Starting) stage = Stage.Playing
    }

    fun startReturned(stillOwned: Boolean, rootIsStarted: Boolean): Action {
        if (stage != Stage.Starting && stage != Stage.Playing) return Action.PreserveNativeOwner
        if (!stillOwned) {
            stage = Stage.Done
            return Action.HostTookOver
        }
        if (!rootIsStarted) {
            // State has been published. No target-independent rollback is safe here.
            stage = Stage.Done
            return Action.PreserveNativeOwner
        }
        stage = Stage.Playing
        if (interruptionPending) {
            stage = Stage.Done
            return Action.PreserveNativeOwner
        }
        return Action.None
    }

    /** Called for abort, timeout, or adapter failure. `owned` must be a live identity check. */
    fun interrupt(owned: Boolean): Action {
        if (stage == Stage.Done) return Action.None
        if (!owned) {
            stage = Stage.Done
            return Action.HostTookOver
        }
        return when (stage) {
            Stage.Preview -> { stage = Stage.Done; Action.ResetOwnedPreview }
            Stage.Dispatching, Stage.Starting -> { interruptionPending = true; Action.None }
            Stage.Playing -> { stage = Stage.Done; Action.PreserveNativeOwner }
            Stage.Done -> Action.None
        }
    }

    fun playerEnded() {
        if (stage == Stage.Starting || stage == Stage.Playing) stage = Stage.Done
    }

    fun abandonWithoutRecovery() {
        stage = Stage.Done
    }

    fun committedEnd(stillOwned: Boolean): Action {
        if (stage != Stage.Playing && stage != Stage.Done) return Action.PreserveNativeOwner
        stage = Stage.Done
        return if (stillOwned) Action.None else Action.HostTookOver
    }
}
