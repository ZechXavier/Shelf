package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2ObservationQueueTest {
    private var active = 8L
    private val posts = ArrayDeque<Runnable>()
    private val samples = mutableListOf<Pair<Long, Int>>()
    private val queue = Route2ObservationQueue({ posts.addLast(it); true }, { active }) { id, bits -> samples.add(id to bits) }
    private fun runPosted() { while (posts.isNotEmpty()) posts.removeFirst().run() }

    @Test fun nearbyLifecycleReasonsCoalesceIntoOneSample() {
        repeat(30) { queue.request(1); queue.request(2) }
        assertEquals(1, posts.size)
        runPosted()
        assertEquals(listOf(8L to 3), samples)
    }

    @Test fun oldCaptureCannotRunOrEraseAQueuedNewCapture() {
        queue.request(1)
        active = 9
        queue.request(2); queue.request(4)
        runPosted()
        assertEquals(listOf(9L to 6), samples)
    }

    @Test fun stoppedRecordingAndWindowReplacementInvalidatePendingWork() {
        queue.request(1)
        active = 0; queue.request(2)
        runPosted()
        active = 9; queue.request(2)
        queue.clear()
        runPosted()
        assertTrue(samples.isEmpty())
    }

    @Test fun thrownPostDoesNotWedgeLaterObservations() {
        var fail = true
        val another = Route2ObservationQueue({
            if (fail) throw IllegalStateException("handler closed")
            posts.addLast(it); true
        }, { active }) { id, bits -> samples.add(id to bits) }
        assertTrue(runCatching { another.request(1) }.isFailure)
        fail = false
        another.request(2); runPosted()
        assertEquals(listOf(8L to 2), samples)
    }

    @Test fun rejectedPostDoesNotPermanentlyBlockSampling() {
        var accepted = false
        val another = Route2ObservationQueue({ if (accepted) posts.addLast(it); accepted }, { active }) { id, bits -> samples.add(id to bits) }
        another.request(1); accepted = true; another.request(2); runPosted()
        assertEquals(listOf(8L to 2), samples)
    }
}
