package com.quickdaily.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun detectsNewerReleaseAcrossFormatsAndPrefixes() {
        assertTrue(UpdateChecker.isNewerVersion("2.0.3", "2.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("v2.0.3", "2.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("V2.0.3", "2.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("  v2.0.10  ", "2.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.3-beta", "2.0.2"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.3", "2.0.3-beta"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.3-beta.2", "2.0.3-beta.1"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.3-rc.1", "2.0.3-beta.9"))
    }

    @Test
    fun rejectsSameOrOlderVersions() {
        assertFalse(UpdateChecker.isNewerVersion("2.0.2", "2.0.2"))
        assertFalse(UpdateChecker.isNewerVersion("v2.0.2", "2.0.2"))
        assertFalse(UpdateChecker.isNewerVersion("2.0.1", "2.0.2"))
        assertFalse(UpdateChecker.isNewerVersion("2.0.3-beta", "2.0.3"))
        assertFalse(UpdateChecker.isNewerVersion("2.0.3-beta.1", "2.0.3-beta.2"))
    }
}
