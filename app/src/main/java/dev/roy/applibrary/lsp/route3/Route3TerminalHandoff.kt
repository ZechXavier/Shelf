package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture

/** Contract for an independently observed OEM terminal handoff. Issuing a request is not
 * evidence; the integration still needs to observe the actual native input owner. */
internal class Route3TerminalHandoff(
    val token: Route3Session.Token,
    val eligibility: TerminalGesture.Eligibility,
    val terminal: StreamEnd,
) {
    data class StreamEnd(val downAt: Long, val upAt: Long, val device: Int, val source: Int, val pointer: Int) {
        companion object {
            fun fromUp(sample: TerminalGesture.Sample): StreamEnd {
                require(sample.action == TerminalGesture.Action.Up && sample.pointerCount == 1)
                return StreamEnd(sample.downTime, sample.eventTime, sample.deviceId, sample.source, sample.pointerId)
            }
        }
    }

    enum class Outcome { ReleasedToWorkspace, NativeTakeover, Cancelled, Unknown }

    /** Runtime evidence adapter must independently correlate the original terminal and its owner
     * after dispatch; neither a handled Boolean nor the request itself authorizes drawing/input. */
    class Observation(
        val request: Route3TerminalHandoff,
        val observedTerminal: StreamEnd,
        val observedOwner: TerminalGesture.Eligibility,
        val outcome: Outcome,
    )

    fun identifies(observation: Observation): Boolean = observation.request === this &&
        terminal == observation.observedTerminal && eligibility.matches(observation.observedOwner)
}
