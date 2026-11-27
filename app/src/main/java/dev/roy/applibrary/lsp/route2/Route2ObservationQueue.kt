package dev.roy.applibrary.lsp.route2

/** Main-thread sampler coalescing lifecycle bursts; queued work belongs to one capture epoch.
 * It stores only reason bits/ids, not Activities or host state. */
internal class Route2ObservationQueue(
    private val post: (Runnable) -> Boolean,
    private val activeCapture: () -> Long,
    private val sample: (capture: Long, reasonBits: Int) -> Unit,
) {
    private class Pending(val capture: Long, var reasons: Int)
    private var pending: Pending? = null

    fun request(reasonBit: Int) {
        val epoch = activeCapture()
        if (epoch == 0L) return
        val previous = pending
        if (previous?.capture == epoch) {
            previous.reasons = previous.reasons or reasonBit
            return
        }
        val next = Pending(epoch, reasonBit)
        pending = next
        try {
            if (!post(Runnable { run(next) }) && pending === next) pending = null
        } catch (failure: Throwable) {
            if (pending === next) pending = null
            throw failure
        }
    }

    private fun run(work: Pending) {
        if (pending !== work) return
        pending = null
        if (activeCapture() == work.capture) sample(work.capture, work.reasons)
    }

    fun clear() { pending = null }
}
