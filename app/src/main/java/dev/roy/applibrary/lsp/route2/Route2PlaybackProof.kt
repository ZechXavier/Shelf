package dev.roy.applibrary.lsp.route2

import kotlin.math.abs

/** Native playback is source->target even when vertical progress *decreases*. The two coordinates
 * must not be interchanged. This class verifies evidence; it never assigns a Launcher state. */
internal class Route2PlaybackProof private constructor(val source: Float, val destination: Float) {
    /** Shelf may reset only its own not-yet-started preview. After dispatchOnStart the native
     * StateManager/Quickstep pipeline owns cancellation and destination recovery. */
    fun mayResetOnInterruption(stateStartDispatched: Boolean, rootStarted: Boolean): Boolean =
        !stateStartDispatched && !rootStarted

    fun committed(rootStarted: Boolean, rootEnded: Boolean, rootCancelled: Boolean,
                  nativeStableAtDestination: Boolean, playerFraction: Float, nativeProgress: Float,
                  surfaceMatches: Boolean): Boolean =
        rootStarted && rootEnded && !rootCancelled && nativeStableAtDestination && surfaceMatches &&
            near(playerFraction, 1f) && near(nativeProgress, destination)

    fun cancelled(beforeStateStart: Boolean, rootEnded: Boolean, rootCancelled: Boolean,
                  nativeStableAtSource: Boolean, playerFraction: Float, nativeProgress: Float,
                  sourceVisualsRestored: Boolean): Boolean =
        beforeStateStart && rootEnded && rootCancelled && nativeStableAtSource && sourceVisualsRestored &&
            near(playerFraction, 0f) && near(nativeProgress, source)

    companion object {
        fun of(source: Float, destination: Float): Route2PlaybackProof? =
            if (!source.isFinite() || !destination.isFinite() || near(source, destination)) null
            else Route2PlaybackProof(source, destination)
        fun near(a: Float, b: Float): Boolean = a.isFinite() && b.isFinite() && abs(a - b) < 0.001f
    }
}
