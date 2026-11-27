package dev.roy.applibrary.lsp.route3.catalog

import android.os.UserHandle
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class CatalogRepositoryTest {
    private class QueueDispatcher : CatalogDispatcher {
        val work = ArrayDeque<() -> Unit>()
        val posted = ArrayDeque<() -> Unit>()
        override fun execute(task: () -> Unit) { work += task }
        override fun post(task: () -> Unit): Boolean { posted += task; return true }
        fun runWork() { while (work.isNotEmpty()) work.removeFirst().invoke() }
        fun runPosted() { while (posted.isNotEmpty()) posted.removeFirst().invoke() }
    }

    private class FakeSource : CatalogRepositorySource {
        var callback: CatalogRepositorySource.Callback? = null
        var closes = 0
        var reads = 0
        var onRead: () -> Unit = {}
        override fun visibleProfiles(): List<UserHandle> { reads++; onRead(); return emptyList() }
        override fun activities(profile: UserHandle) = error("No profile should be queried")
        override fun observe(callback: CatalogRepositorySource.Callback): CatalogRepositorySource.Registration {
            this.callback = callback
            return CatalogRepositorySource.Registration { closes++ }
        }
        fun changed() { callback?.changed() }
    }

    private data class Record(val profile: String, val component: String, val label: String)
    private fun ordered(records: Map<String, List<Record>>, locale: Locale = Locale.US): List<Record> =
        CatalogProjection.ordered(listOf("personal", "work", "personal"), { records[it].orEmpty() },
            Record::profile, Record::component, { it }, Record::label, locale)

    @Test fun projectionOnlyIncludesQueriedProfileAndExactComponentIdentities() {
        val a = Record("personal", "pkg/A", "Alpha")
        val b = a.copy(profile = "work")
        val c = a.copy(component = "pkg/C", label = "Zoo")
        val mismatched = a.copy(profile = "work", component = "pkg/Rejected", label = "Hidden")
        val unknownUser = a.copy(profile = "unlisted", label = "Hidden")
        assertEquals(listOf(a, b, c), ordered(mapOf(
            "personal" to listOf(c, mismatched, unknownUser, a, a.copy(label = "duplicate")),
            "work" to listOf(b),
        )))
    }

    @Test fun localeCanChangeTheSortOrder() {
        val umlaut = Record("personal", "pkg/A", "Äpple")
        val zoo = Record("personal", "pkg/B", "Zoo")
        val data = mapOf("personal" to listOf(zoo, umlaut))
        assertEquals(listOf(umlaut, zoo), ordered(data))
        assertEquals(listOf(zoo, umlaut), ordered(data, Locale.forLanguageTag("sv-SE")))
    }

    @Test fun emptyVisibleProfilesIsEmptyNotAnUnknownFailure() {
        val source = FakeSource(); val queue = QueueDispatcher()
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { }
        assertEquals(CatalogStatus.Unknown, repo.snapshot.status)
        queue.runWork(); queue.runPosted()
        assertEquals(CatalogStatus.Empty, repo.snapshot.status)
        assertNull(repo.snapshot.failure)
    }

    @Test fun sourceSecurityFailurePublishesUnknown() {
        val source = FakeSource().apply { onRead = { throw SecurityException() } }
        val queue = QueueDispatcher(); val repo = CatalogRepository(source, queue, queue, { Locale.US }) { }
        queue.runWork(); queue.runPosted()
        assertEquals(CatalogStatus.Unknown, repo.snapshot.status)
        assertEquals(CatalogFailure.Security, repo.snapshot.failure)
    }

    @Test fun batchedCallbacksRefreshAndSuppressOutOfDatePostedSnapshot() {
        val source = FakeSource(); val queue = QueueDispatcher(); val reports = mutableListOf<CatalogSnapshot>()
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { reports += it }
        queue.runWork()
        val first = repo.snapshot
        assertTrue(repo.isCurrent(first))
        repeat(5) { source.changed() }
        assertEquals(1, queue.work.size)
        assertEquals(1, queue.posted.size)
        assertFalse(repo.isCurrent(first))
        queue.runPosted()
        val pending = reports.single()
        assertEquals(CatalogStatus.Unknown, pending.status)
        assertTrue(pending.entries.isEmpty())
        assertTrue(repo.isCurrent(pending))
        queue.runWork(); queue.runPosted()
        assertTrue(repo.snapshot.generation > first.generation)
        assertEquals(pending.generation, repo.snapshot.generation)
        assertFalse(repo.isCurrent(pending))
        assertFalse(repo.isCurrent(repo.snapshot.copy()))
        assertEquals(listOf(pending, repo.snapshot), reports)
    }

    @Test fun changeDuringEnumerationDiscardsOldReadAndSchedulesFreshGeneration() {
        val source = FakeSource(); val queue = QueueDispatcher(); val reports = mutableListOf<CatalogSnapshot>()
        source.onRead = {
            source.onRead = {}
            source.changed()
            throw SecurityException("old read failed")
        }
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { reports += it }
        queue.runWork(); queue.runPosted()
        assertEquals(CatalogStatus.Empty, repo.snapshot.status)
        assertEquals(listOf(repo.snapshot), reports)
    }

    @Test fun rejectedPublicationCanRecoverWithoutReplayingOldData() {
        val source = FakeSource(); val queue = QueueDispatcher(); val reports = mutableListOf<CatalogSnapshot>()
        var accept = false
        val callbacks = object : CatalogDispatcher by queue {
            override fun post(task: () -> Unit) = accept && queue.post(task)
        }
        val repo = CatalogRepository(source, queue, callbacks, { Locale.US }) { reports += it }
        queue.runWork()
        val first = repo.snapshot
        assertTrue(reports.isEmpty())
        accept = true
        source.changed()
        val pending = repo.snapshot
        queue.runPosted()
        assertEquals(listOf(pending), reports)
        queue.runWork()
        assertEquals(1, queue.posted.size)
        repo.close()
        queue.runPosted()
        assertEquals(listOf(pending), reports)
        assertFalse(repo.isCurrent(first))
        assertFalse(repo.isCurrent(pending))
    }

    @Test fun closeInvalidatesQueuedWorkAndIsIdempotent() {
        val source = FakeSource(); val queue = QueueDispatcher()
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { fail("closed report") }
        repo.close(); repo.close(); queue.runWork(); queue.runPosted()
        assertEquals(CatalogRepository.State.Closed, repo.lifecycle)
        assertEquals(1, source.closes)
        assertEquals(0, source.reads)
        assertEquals(CatalogStatus.Unknown, repo.snapshot.status)
    }
}
