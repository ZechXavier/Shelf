package dev.roy.applibrary.lsp.route3.catalog

import android.os.UserHandle
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class CatalogSourceFailureTest {
    private class Queue : CatalogDispatcher {
        val jobs = ArrayDeque<() -> Unit>()
        override fun execute(task: () -> Unit) { jobs += task }
        override fun post(task: () -> Unit) = true.also { jobs += task }
        fun runJobs() { while (jobs.isNotEmpty()) jobs.removeFirst().invoke() }
    }

    @Test fun callbackRegistrationSecurityDoesNotBecomeEmptyCatalog() {
        val source = object : CatalogRepositorySource {
            override fun visibleProfiles(): List<UserHandle> = error("Registration failed")
            override fun activities(profile: UserHandle) = error("Registration failed")
            override fun observe(callback: CatalogRepositorySource.Callback): CatalogRepositorySource.Registration {
                callback.changed() // Must not schedule work until registration actually succeeds.
                throw SecurityException("launcher permission")
            }
        }
        val queue = Queue()
        val reports = mutableListOf<CatalogSnapshot>()
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { reports += it }
        repo.refresh()
        queue.runJobs()
        assertEquals(CatalogStatus.Unknown, repo.snapshot.status)
        assertEquals(CatalogFailure.Security, repo.snapshot.failure)
        assertEquals(listOf(repo.snapshot), reports)
    }

    @Test fun callbackFailureInvalidatesPriorSnapshot() {
        lateinit var observer: CatalogRepositorySource.Callback
        val source = object : CatalogRepositorySource {
            override fun visibleProfiles() = emptyList<UserHandle>()
            override fun activities(profile: UserHandle) = error("No visible profile")
            override fun observe(callback: CatalogRepositorySource.Callback): CatalogRepositorySource.Registration {
                observer = callback
                return CatalogRepositorySource.Registration { }
            }
        }
        val queue = Queue(); val reports = mutableListOf<CatalogSnapshot>()
        val repo = CatalogRepository(source, queue, queue, { Locale.US }) { reports += it }
        queue.runJobs()
        assertEquals(CatalogStatus.Empty, repo.snapshot.status)
        observer.failed(CatalogFailure.Security)
        queue.runJobs()
        assertEquals(CatalogStatus.Unknown, repo.snapshot.status)
        assertEquals(CatalogFailure.Security, repo.snapshot.failure)
        assertEquals(repo.snapshot, reports.last())
    }
}
