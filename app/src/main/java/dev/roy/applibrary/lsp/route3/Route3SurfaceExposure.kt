package dev.roy.applibrary.lsp.route3

/** Visibility and interactivity are separate. A fully translated-in preview is still inert. */
internal class Route3SurfaceExposure {
    private enum class Phase { Preview, Committed, Retired }
    private var phase = Phase.Preview
    private var fraction = 0f

    val visible: Boolean get() = phase != Phase.Retired && fraction > 0f
    val interactive: Boolean get() = phase == Phase.Committed

    fun preview(openFraction: Float): Boolean {
        if (phase != Phase.Preview || !openFraction.isFinite()) return false
        fraction = openFraction.coerceIn(0f, 1f)
        return true
    }

    /** Readiness is evidence of a valid laid-out child and a verified input handoff, not of an
     * actual presented SF frame. Failed commit does not make the root interactive. */
    fun commit(ready: Boolean): Boolean {
        if (phase != Phase.Preview || fraction != 1f || !ready) return false
        phase = Phase.Committed
        return true
    }

    fun retire() { phase = Phase.Retired }
}
