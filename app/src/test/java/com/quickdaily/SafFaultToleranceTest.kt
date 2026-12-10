package com.quickdaily

import com.quickdaily.util.FileSaveTestHooks
import com.quickdaily.util.FileUtil
import com.quickdaily.util.ReadResult
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafFaultToleranceTest {

    private val safPath = "saf://content://com.android.externalstorage.documents/tree/primary%3AVault/Daily/2026-12-10.md"

    @After
    fun tearDown() {
        FileSaveTestHooks.clear()
    }

    @Test
    fun safReadResultReturnsErrorOnSecurityExceptionAndIoException() {
        FileSaveTestHooks.safTextReader = { throw SecurityException("permission revoked") }
        val securityResult = FileUtil.readResult(safPath)
        assertTrue(securityResult is ReadResult.Error)
        assertTrue((securityResult as ReadResult.Error).exception is SecurityException)

        FileSaveTestHooks.safTextReader = { throw IOException("provider crashed") }
        val ioResult = FileUtil.readResult(safPath)
        assertTrue(ioResult is ReadResult.Error)
        assertTrue((ioResult as ReadResult.Error).exception is IOException)
    }

    @Test
    fun safMetadataQueriesFallbackSafelyOnExceptions() {
        FileSaveTestHooks.safExistsReader = { throw SecurityException("revoked") }
        FileSaveTestHooks.safLastModifiedReader = { throw IOException("query failed") }
        FileSaveTestHooks.fingerprintReader = { throw SecurityException("revoked") }

        assertFalse(FileUtil.exists(safPath))
        assertEquals(0L, FileUtil.lastModified(safPath))
        assertNull(FileUtil.fingerprint(safPath))
    }

    @Test
    fun readStableSnapshotDoesNotThrowWhenSafProviderFails() {
        FileSaveTestHooks.fingerprintReader = { throw SecurityException("revoked") }
        FileSaveTestHooks.safTextReader = { throw SecurityException("revoked") }

        val snapshot = FileUtil.readStableSnapshot(safPath, maxAttempts = 1)
        assertTrue(snapshot.result is ReadResult.Error)
        assertNull(snapshot.fingerprint)
    }

    @Test
    fun saveFailureMessageMapsSecurityAndGenericExceptions() {
        assertEquals(
            UiText.Resource(R.string.qd_editor_save_failed_permission),
            SecurityException("denied").saveFailureMessage(),
        )
        assertEquals(
            UiText.Resource(R.string.qd_editor_save_failed_generic),
            IOException("io").saveFailureMessage(),
        )
    }
}
