package com.quickdaily

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class BoundedLoaderTest {
    @Test fun timedOutProviderIsNotRestartedByRepeatedRefreshes() {
        val loader = BoundedLoader(timeoutMs = 150, capacity = 2)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        try {
            repeat(2) {
                try {
                    loader.load("widget", "config") { calls.incrementAndGet(); release.await(2, TimeUnit.SECONDS); "content" }
                    fail("Expected timeout")
                } catch (_: TimeoutException) { }
            }
            assertEquals(1, calls.get())
            assertEquals("other", loader.load("other widget", "config") { "other" })
            try {
                loader.load("widget", "new config") { "wrong" }
                fail("Must not reuse the previous configuration")
            } catch (_: IllegalStateException) { }
        } finally { release.countDown() }
    }

    @Test fun failedReadDoesNotPoisonOtherWidgets() {
        val loader = BoundedLoader(timeoutMs = 1_000)
        assertTrue(runCatching { loader.load("bad", "config") { error("broken provider") } }.isFailure)
        assertEquals("ok", loader.load("good", "config") { "ok" })
    }

    @Test fun concurrentLoadsExceedingCapacityQueueWithoutRejection() {
        val loader = BoundedLoader(timeoutMs = 3_000, capacity = 2, queueCapacity = 16)
        val pool = Executors.newFixedThreadPool(8)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        try {
            val futures = (1..8).map { id ->
                pool.submit(Callable {
                    loader.load("widget-$id", "cfg-$id") {
                        started.countDown()
                        release.await(1, TimeUnit.SECONDS)
                        "ok-$id"
                    }
                })
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            release.countDown()
            assertEquals((1..8).map { "ok-$it" }, futures.map { it.get(5, TimeUnit.SECONDS) })
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun widgetRefreshCoordinatorAllowsImmediateFirstRunEvenRightAfterBoot() {
        assertEquals(0L, WidgetRefreshDelayPolicy.computeDelayMs(nowMs = 500L, lastRunMs = null, immediate = true))
        assertEquals(400L, WidgetRefreshDelayPolicy.computeDelayMs(nowMs = 500L, lastRunMs = null, immediate = false))
        assertEquals(1_500L, WidgetRefreshDelayPolicy.computeDelayMs(nowMs = 2_500L, lastRunMs = 2_000L, immediate = true))
        assertEquals(0L, WidgetRefreshDelayPolicy.computeDelayMs(nowMs = 5_000L, lastRunMs = 2_000L, immediate = true))
    }
}
