package dev.roy.applibrary.lsp.route3

/** Internal lab authorization, not a window observer or a security boundary. The still-unwired
 * evidence collector must correlate its external presentation data to these exact live records.
 * Neither a raw window token, resume, a cached trace nor a preference may directly arm Shelf. */
internal class Route3LabArm(private val home: Target, private val action: Any) {
    /** Process generation is a run-local identity, not a PID. The window identity is the current
     * host binder token, not a component name. The collector owns establishing these correlations. */
    class Target(val process: Any, val window: Any, val display: Int) {
        internal fun matches(other: Target): Boolean = process === other.process && window === other.window && display == other.display
    }

    class Observation(
        val action: Any,
        val before: Target,
        val after: Target,
        val resumed: Target,
        val presented: Target,
        val previousFrame: Long,
        val newFrame: Long,
    )

    /** A proof may be consumed once even if resolving the actual adapter later fails. */
    class Permit private constructor(private val gate: Route3LabArm) {
        fun availableFor(window: Any, display: Int): Boolean = gate.available(this, window, display)
        fun consume(window: Any, display: Int): Boolean = gate.consume(this, window, display)
        fun usable(window: Any, display: Int): Boolean = gate.usable(this, window, display)
        fun revoke() = gate.revoke(this)

        companion object {
            // Forging this object does not make it issued by the gate.
            internal fun issue(gate: Route3LabArm) = Permit(gate)
        }
    }

    private var issued: Permit? = null
    private var consumed = false
    private var revoked = false

    /** One explicit operator action, former focus in another window, same display, then a fresh
     * independently observed presentation from our current focused and resumed Home window.
     * Frame values must belong to one presentation stream or a trace the collector correlates. */
    fun verify(sample: Observation): Permit? {
        if (revoked || issued != null || sample.action !== action || home.display != 0 ||
            sample.before.window === home.window || sample.before.display != home.display ||
            !home.matches(sample.after) || !home.matches(sample.resumed) || !home.matches(sample.presented) ||
            sample.previousFrame < 0 || sample.newFrame <= sample.previousFrame) return null
        return Permit.issue(this).also { issued = it }
    }

    fun revoke() {
        revoked = true
        issued = null
    }

    private fun revoke(permit: Permit) {
        if (issued === permit) revoke()
    }

    private fun auth(permit: Permit, window: Any, display: Int) =
        !revoked && issued === permit && home.window === window && home.display == display

    private fun available(permit: Permit, window: Any, display: Int) = !consumed && auth(permit, window, display)

    private fun consume(permit: Permit, window: Any, display: Int): Boolean {
        if (!available(permit, window, display)) return false
        consumed = true
        return true
    }

    private fun usable(permit: Permit, window: Any, display: Int): Boolean = consumed && auth(permit, window, display)
}
