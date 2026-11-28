package dev.roy.applibrary.lsp.route3.catalog

import org.junit.Assert.*
import org.junit.Test

class Route3VisibleIconsTest {
    private data class Key(val component: String, val user: String)
    private class Worker : Route3VisibleIcons.Work {
        val pending = ArrayDeque<Runnable>()
        var closed = false
        override fun submit(task: Runnable): Route3VisibleIcons.Cancel {
            check(!closed)
            pending += task
            return Route3VisibleIcons.Cancel { pending.remove(task) }
        }
        override fun close() { closed = true; pending.clear() }
        fun run() { while (pending.isNotEmpty()) pending.removeFirst().run() }
    }
    private val first = Key("notes/Main", "personal")
    private val second = first.copy(user = "work")

    private class Fixture(limit: Int = 2) {
        val worker = Worker()
        val callbacks = ArrayDeque<Runnable>()
        val queries = mutableListOf<Key>()
        val results = mutableListOf<String?>()
        val discarded = mutableListOf<String>()
        var current = true
        var post = true
        var duringLoad: () -> Unit = {}
        val icons = Route3VisibleIcons<Key, String>(worker, { post && callbacks.add(it) }, {
            queries += it
            duringLoad()
            it.user
        }, { discarded += it }, limit)
        fun request(key: Key) = icons.request(key, { current }) { results += it }
        fun deliver() { while (callbacks.isNotEmpty()) callbacks.removeFirst().run() }
    }

    @Test fun identicalComponentsInDifferentProfilesAreDistinctWorkAndResults() {
        val f = Fixture()
        f.request(first); f.request(second)
        assertTrue(f.queries.isEmpty())
        f.worker.run()
        assertTrue(f.results.isEmpty())
        f.deliver()
        assertEquals(listOf(first, second), f.queries)
        assertEquals(listOf("personal", "work"), f.results)
    }

    @Test fun recycledRowsCancelQueuedAndAlreadyPostedWork() {
        val f = Fixture()
        requireNotNull(f.request(first)).cancel()
        val handle = requireNotNull(f.request(second))
        f.worker.run()
        assertEquals(listOf(second), f.queries)
        handle.cancel(); handle.cancel()
        assertEquals(listOf("work"), f.discarded)
        f.deliver()
        assertTrue(f.results.isEmpty())
        assertEquals(listOf("work"), f.discarded)
    }

    @Test fun generationChangeBeforeQueryOrBeforeUiDeliveryCannotPublishIcon() {
        val f = Fixture()
        f.request(first); f.current = false
        f.worker.run(); f.deliver()
        assertTrue(f.queries.isEmpty())
        f.current = true
        f.request(second); f.worker.run(); f.current = false; f.deliver()
        assertEquals(listOf(second), f.queries)
        assertTrue(f.results.isEmpty())
        assertEquals(listOf("work"), f.discarded)
    }

    @Test fun boundedOutstandingRequestsAndRejectedPostsReleaseTheQueue() {
        val f = Fixture(limit = 1)
        f.post = false
        assertNotNull(f.request(first)); assertNull(f.request(second))
        f.worker.run()
        f.post = true
        assertNotNull(f.request(second)); f.worker.run(); f.deliver()
        assertEquals(listOf("work"), f.results)
        assertEquals(listOf("personal"), f.discarded)
    }

    @Test fun closeDuringLookupAndAfterPostingCannotRetainUiDelivery() {
        val during = Fixture()
        during.duringLoad = { during.icons.close() }
        during.request(first); during.worker.run(); during.deliver()
        assertTrue(during.worker.closed)
        assertEquals(listOf("personal"), during.discarded)
        assertTrue(during.results.isEmpty())
        assertNull(during.request(second))
        val after = Fixture()
        after.request(first); after.worker.run(); after.icons.close(); after.icons.close()
        assertEquals(listOf("personal"), after.discarded)
        after.deliver()
        assertTrue(after.worker.closed)
        assertTrue(after.results.isEmpty())
        assertEquals(listOf("personal"), after.discarded)
    }

    @Test fun closingDuringFinalAuthorityCheckStillDiscardsAlreadyExtractedValue() {
        val f = Fixture()
        var checks = 0
        assertNotNull(f.icons.request(first, { if (++checks == 3) f.icons.close(); true }) { fail("closed") })
        f.worker.run(); f.deliver()
        assertEquals(listOf("personal"), f.discarded)
    }

    @Test fun deliveryFailureDiscardsButSuccessfulOwnershipTransferDoesNot() {
        val f = Fixture()
        val error = IllegalStateException("binding failed")
        assertNotNull(f.icons.request(first, { true }) { throw error })
        f.worker.run()
        assertSame(error, runCatching { f.deliver() }.exceptionOrNull())
        f.request(second); f.worker.run(); f.deliver(); f.icons.close()
        assertEquals(listOf("personal"), f.discarded)
        assertEquals(listOf("work"), f.results)
    }
}
