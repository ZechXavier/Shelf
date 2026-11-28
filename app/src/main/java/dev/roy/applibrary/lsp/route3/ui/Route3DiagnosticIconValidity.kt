package dev.roy.applibrary.lsp.route3.ui

/** An optional, UI-thread-only validity check for a diagnostic icon. A timeout, observed
 * appearance change, or failed read permanently invalidates the material. */
internal class Route3DiagnosticIconValidity(
    private val clock: () -> Long,
    private val current: () -> Boolean,
) {
    private val start = clock()
    private var retired = false
    private var reading = false

    fun isCurrent(): Boolean {
        if (retired || reading) {
            retired = true
            return false
        }
        reading = true
        try {
            if (!inTime() || !current() || !inTime()) retired = true
        } catch (_: Exception) { retired = true } catch (_: LinkageError) { retired = true }
        finally { reading = false }
        return !retired
    }

    private fun inTime(): Boolean {
        val now = clock()
        return start >= 0 && now >= start && now - start < 3_000L
    }
}
