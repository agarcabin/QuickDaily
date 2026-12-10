package com.quickdaily

import com.quickdaily.util.FileFingerprint
import com.quickdaily.util.FileUtil
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedDiaryAppendPolicyTest {

    private val templateWithFrontmatter = """
        ---
        tags: [daily]
        ---
        ## Inbox
        - existing item

        ## Summary
    """.trimIndent() + "\n"

    @Test
    fun emptyDiaryWithFrontmatterTemplatePreservesFrontmatterAboveAnchor() {
        val output = SharedDiaryAppendPolicy.buildAppendedContent(
            existing = "",
            templateContent = templateWithFrontmatter,
            lines = listOf("- 09:30 shared note"),
            anchor = "## Inbox",
            addAnchorIfMissing = true,
            timestampOrder = "above",
        )

        assertTrue(output.startsWith("---\ntags: [daily]\n---\n"))
        assertTrue(output.contains("## Inbox\n- 09:30 shared note\n- existing item"))
    }

    @Test
    fun emptyDiaryWithFrontmatterTemplateAppendsAtAnchorSectionEndWhenBelow() {
        val output = SharedDiaryAppendPolicy.buildAppendedContent(
            existing = "",
            templateContent = templateWithFrontmatter,
            lines = listOf("- 09:30 shared note", "![[doc.pdf]]"),
            anchor = "## Inbox",
            addAnchorIfMissing = true,
            timestampOrder = "below",
        )

        assertTrue(output.startsWith("---\ntags: [daily]\n---\n"))
        val inboxIdx = output.indexOf("## Inbox")
        val existingIdx = output.indexOf("- existing item")
        val sharedIdx = output.indexOf("- 09:30 shared note")
        val docIdx = output.indexOf("![[doc.pdf]]")
        val summaryIdx = output.indexOf("## Summary")
        assertTrue(inboxIdx in 0 until existingIdx)
        assertTrue(existingIdx < sharedIdx)
        assertTrue(sharedIdx < docIdx)
        assertTrue(docIdx < summaryIdx)
    }

    @Test
    fun frontmatterOnlyDiaryLoadsTemplateAndAddsMissingAnchorWhenEnabled() {
        val frontmatterOnly = "---\ndate: 2026-12-10\n---\n"
        val templateNoAnchor = "---\ndate: 2026-12-10\ntags: [tpl]\n---\nHello\n"

        val output = SharedDiaryAppendPolicy.buildAppendedContent(
            existing = frontmatterOnly,
            templateContent = templateNoAnchor,
            lines = listOf("- 10:00 hello"),
            anchor = "## Quick",
            addAnchorIfMissing = true,
            timestampOrder = "above",
        )

        assertTrue(output.startsWith("---\ndate: 2026-12-10\ntags: [tpl]\n---\n"))
        assertTrue(output.contains("## Quick\n- 10:00 hello"))
    }

    @Test
    fun conflictingExpectedFingerprintFailsSaveSoCallerDoesNotReportSuccess() {
        val dir = Files.createTempDirectory("qd-share-fail").toFile()
        try {
            val file = File(dir, "2026-12-10.md")
            file.writeText("disk version\n", Charsets.UTF_8)
            val staleFingerprint = FileFingerprint.fromBytes("old version\n".toByteArray(Charsets.UTF_8))

            val saveResult = FileUtil.saveTextResult(
                path = file.path,
                content = "disk version\n- shared\n",
                expectedFingerprint = staleFingerprint,
            )

            assertFalse(saveResult.succeeded)
            assertEquals("disk version\n", file.readText(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }
}
