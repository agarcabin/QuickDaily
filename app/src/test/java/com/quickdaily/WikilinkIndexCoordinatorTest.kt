package com.quickdaily

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WikilinkIndexCoordinatorTest {

    @Test
    fun cancellingPreviousRefreshDoesNotEmitJobCancelledError() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = WikilinkIndexCoordinator(scope)
            val firstStarted = CountDownLatch(1)

            val job1 = coordinator.refresh(root = "/vaultA", force = true, fallbackError = "failed") {
                firstStarted.countDown()
                delay(5_000)
                WikilinkIndexRepository.ScanResult(listOf("OldNote"), emptyList(), emptyList())
            }
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

            val job2 = coordinator.refresh(root = "/vaultA", force = true, fallbackError = "failed") {
                WikilinkIndexRepository.ScanResult(listOf("NewNote"), emptyList(), listOf("tag1"))
            }
            job1?.join()
            job2?.join()

            val finalState = coordinator.indexState.value
            assertNull(finalState.error)
            assertTrue(finalState.indexed)
            assertEquals(listOf("NewNote"), finalState.entries)
            assertEquals(listOf("tag1"), finalState.tags)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleSlowVaultScanCannotOverwriteNewerVaultIndex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = WikilinkIndexCoordinator(scope)
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CompletableDeferred<Unit>()

            val job1 = coordinator.refresh(root = "/vaultOld", force = true, fallbackError = "failed") {
                firstStarted.countDown()
                // Non-cancellable wait to simulate blocking IO finishing after a vault switch.
                try {
                    releaseFirst.await()
                } catch (_: Exception) {
                }
                WikilinkIndexRepository.ScanResult(listOf("StaleNote"), emptyList(), listOf("stale"))
            }
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

            val job2 = coordinator.refresh(root = "/vaultNew", force = true, fallbackError = "failed") {
                WikilinkIndexRepository.ScanResult(listOf("FreshNote"), emptyList(), listOf("fresh"))
            }
            job2?.join()
            releaseFirst.complete(Unit)
            job1?.join()

            val finalState = coordinator.indexState.value
            assertEquals("/vaultNew", finalState.rootPath)
            assertNull(finalState.error)
            assertEquals(listOf("FreshNote"), finalState.entries)
            assertEquals(listOf("fresh"), finalState.tags)
        } finally {
            scope.cancel()
        }
    }
}
