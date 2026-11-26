package dev.roy.applibrary.lsp

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DeferredStatusTest {
    @Test fun startupOnlyQueuesAndRepeatedSignalsReadLatestState() {
        val queue = ArrayDeque<Runnable>()
        var status = "first"
        val published = mutableListOf<String>()
        val channel = DeferredStatus(Executor { queue.addLast(it) }) { published += status }
        channel.signal(); status = "second"; repeat(10) { channel.signal() }
        assertTrue(published.isEmpty()); assertEquals(1,queue.size)
        queue.removeFirst().run(); assertEquals(listOf("second"),published)
    }
    @Test fun slowProviderNeverHoldsTheSignallingThreadOrLock() {
        val worker = Executors.newSingleThreadExecutor(); val caller = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val twice = CountDownLatch(2)
        val channel = DeferredStatus(worker) { entered.countDown(); release.await(); twice.countDown() }
        try {
            caller.submit { channel.signal() }.get(2,TimeUnit.SECONDS)
            assertTrue(entered.await(2,TimeUnit.SECONDS)); caller.submit { channel.signal() }.get(2,TimeUnit.SECONDS)
            release.countDown(); assertTrue(twice.await(2,TimeUnit.SECONDS))
        } finally { release.countDown(); caller.shutdownNow(); worker.shutdownNow() }
    }
    @Test fun failureDoesNotPreventNextReport() {
        val queue = ArrayDeque<Runnable>(); var calls = 0
        val channel = DeferredStatus(Executor { queue.add(it) }) { calls++; if (calls == 1) error("manager unavailable") }
        repeat(2) { channel.signal(); queue.removeFirst().run() }; assertEquals(2,calls)
    }
}
