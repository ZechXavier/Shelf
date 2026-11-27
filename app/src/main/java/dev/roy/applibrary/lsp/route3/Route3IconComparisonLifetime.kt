package dev.roy.applibrary.lsp.route3

/** One display-only experiment on the UI thread. No callback reports a presented frame. */
internal class Route3IconComparisonLifetime(
    private val clock: () -> Long,
    private val stillValid: () -> Boolean,
    private val schedule: (Long, () -> Unit) -> (() -> Unit)?,
    private val release: () -> Unit,
) {
    private enum class Phase { Idle, Staged, Active, Closed }
    private var phase = Phase.Idle
    private var deadline = 0L
    private var cancel: (() -> Unit)? = null
    private val durationMs = 3_000L

    fun start(mount: () -> Boolean): Boolean {
        if (phase != Phase.Idle) return false
        phase = Phase.Staged
        var retained = false
        try {
            val now = clock()
            if (now < 0 || now > Long.MAX_VALUE - durationMs) return false
            deadline = now + durationMs
            if (!canUse()) return false
            val handle = schedule(deadline, ::close) ?: return false
            if (phase != Phase.Staged) {
                handle()
                return false
            }
            cancel = handle
            if (!canUse() || !mount() || !canUse()) return false
            phase = Phase.Active
            retained = true
            return true
        } catch (_: Exception) {
            return false // Never retry this permit or operate on an OEM child.
        } catch (_: LinkageError) {
            return false
        } finally { if (!retained) close() }
    }

    fun canDraw() = phase == Phase.Active && canUse() && phase == Phase.Active

    fun canUse(): Boolean {
        fun eligiblePhase() = phase == Phase.Staged || phase == Phase.Active
        fun withinDeadline() = clock() in (deadline - durationMs) until deadline
        if (!eligiblePhase()) return false
        return try {
            withinDeadline() && stillValid() && eligiblePhase() && withinDeadline()
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }

    fun close() {
        if (phase == Phase.Closed) return
        phase = Phase.Closed
        val handle = cancel
        cancel = null
        try { handle?.invoke() } finally { release() }
    }
}
