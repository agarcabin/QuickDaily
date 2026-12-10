package com.quickdaily

import com.quickdaily.util.ImageUtil
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageUtilCollisionAndSanitizeTest {

    @Test
    fun sameSecondMultipleImagesGetIncrementalSuffixesWithoutConflict() {
        val vault = Files.createTempDirectory("qd-img-batch").toFile()
        try {
            val bytesA = byteArrayOf(1, 2, 3)
            val bytesB = byteArrayOf(4, 5, 6)
            val bytesC = byteArrayOf(7, 8, 9)

            val rel1 = ImageUtil.saveUniqueBytesToVault(vault.path, "assets", "2026-12-10_120000.jpg", bytesA)
            val rel2 = ImageUtil.saveUniqueBytesToVault(vault.path, "assets", "2026-12-10_120000.jpg", bytesB)
            val rel3 = ImageUtil.saveUniqueBytesToVault(vault.path, "assets", "2026-12-10_120000.jpg", bytesC)

            assertEquals("assets/2026-12-10_120000.jpg", rel1)
            assertEquals("assets/2026-12-10_120000_1.jpg", rel2)
            assertEquals("assets/2026-12-10_120000_2.jpg", rel3)
            assertArrayEquals(bytesA, File(vault, rel1!!).readBytes())
            assertArrayEquals(bytesB, File(vault, rel2!!).readBytes())
            assertArrayEquals(bytesC, File(vault, rel3!!).readBytes())
        } finally {
            vault.deleteRecursively()
        }
    }

    @Test
    fun originalNameConflictAppendsSuffixWhileIdenticalBytesReusePath() {
        val vault = Files.createTempDirectory("qd-img-original").toFile()
        try {
            val existing = byteArrayOf(10, 20, 30)
            val different = byteArrayOf(40, 50, 60)

            val first = ImageUtil.saveUniqueBytesToVault(vault.path, "attachments", "report.pdf", existing)
            val sameReplay = ImageUtil.saveUniqueBytesToVault(vault.path, "attachments", "report.pdf", existing, existingRelativePath = first)
            val conflict = ImageUtil.saveUniqueBytesToVault(vault.path, "attachments", "report.pdf", different)

            assertEquals("attachments/report.pdf", first)
            assertEquals("attachments/report.pdf", sameReplay)
            assertEquals("attachments/report_1.pdf", conflict)
        } finally {
            vault.deleteRecursively()
        }
    }

    @Test
    fun reservedWikilinkCharactersAreSanitizedAndSafeLinkWorksInBothModes() {
        val generated = ImageUtil.generateFileName("original", "photo[1]#2|test^note", ".jpg")
        assertFalse(generated.any { it in "#|[]^" })
        assertEquals("photo_1__2_test_note.jpg", generated)

        val sharedName = SharedDocumentClassifier.sanitizeFileName("report #2 [final]^v1|draft.pdf", "application/pdf")
        assertFalse(sharedName.any { it in "#|[]^" })
        assertTrue(sharedName.endsWith(".pdf"))

        val wikiRules = ObsidianRules(markdownLinks = false, linkPathFormat = "shortest")
        val mdRules = ObsidianRules(markdownLinks = true, linkPathFormat = "relative")

        val wikiLink = ObsidianLinkPolicy.safeLink("Daily/2026-12-10.md", "assets/$generated", wikiRules, knownPaths = listOf("assets/$generated"))
        assertEquals("![[$generated]]", wikiLink)

        val mdLink = ObsidianLinkPolicy.safeLink("Daily/2026-12-10.md", "assets/$generated", mdRules)
        assertTrue(mdLink.startsWith("!["))
        assertTrue(mdLink.contains("../assets/$generated"))

        // Even if an existing folder or legacy path still contains reserved characters, safeLink falls back cleanly instead of throwing.
        val fallback = ObsidianLinkPolicy.safeLink("Daily/2026-12-10.md", "folder#1/photo[1]^a.jpg", wikiRules)
        assertNotNull(fallback)
        assertTrue(fallback.startsWith("!["))
        assertTrue(fallback.contains("%231"))
        assertTrue(fallback.contains("%5B1%5D"))
    }
}
