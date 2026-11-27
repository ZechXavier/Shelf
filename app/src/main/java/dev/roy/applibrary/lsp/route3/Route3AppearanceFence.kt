package dev.roy.applibrary.lsp.route3

/** One window's observed appearance. A mismatch, unavailable sample, or reentrant read retires
 * it permanently; returning to an equal-looking theme doesn't reauthorize old material. */
internal class Route3AppearanceFence<T : Any>(private val initial: T, private val read: () -> T?) {
    private var retired = false
    private var reading = false

    fun current(): Boolean {
        if (retired) return false
        if (reading) { retire(); return false }
        reading = true
        try {
            if (read() != initial) retire()
        } catch (_: Exception) { retire() } catch (_: LinkageError) { retire() }
        finally { reading = false }
        return !retired
    }

    fun retire() { retired = true }
}
