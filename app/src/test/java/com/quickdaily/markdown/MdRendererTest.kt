package com.quickdaily.markdown

import com.quickdaily.DisplayStyleKind
import com.quickdaily.DisplayStyleRange
import com.quickdaily.DisplayText
import com.quickdaily.HiddenTextPolicy
import com.quickdaily.ObsidianFileIndex
import com.quickdaily.ObsidianLinkPolicy
import com.quickdaily.TaskActionRef
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MdRendererTest {
    @Test
    fun nestedTasksKeepTheirOriginalTaskIndexAndIndentLevel() {
        val lines = parseLines(
            """
            |- [ ] Parent
            |  - [x] Child
            |      - [ ] Grandchild
            |- [ ] Other
            """.trimMargin()
        )
        val tasks = lines.filterIsInstance<MdLine.Task>()

        assertEquals(listOf(0, 1, 2, 0), tasks.map { it.indentLevel })
        assertEquals(listOf(0, 1, 2, 3), tasks.map { it.index })
        assertEquals(listOf("Parent", "Child", "Grandchild", "Other"), tasks.map { it.text })
    }

    @Test
    fun actionRefToggleKeepsFrontmatterAndOriginalLineSeparators() {
        val source = "---\r\ntitle: Today\r\n---\r\n- [ ] task\r\nnext\r\n- [ ] second"

        val result = toggleTaskCheck(
            source,
            TaskActionRef(3, "- [ ] task", "\r\n"),
        )

        assertEquals(
            "---\r\ntitle: Today\r\n---\r\n- [x] task\r\nnext\r\n- [ ] second",
            result,
        )
    }

    @Test
    fun actionRefToggleRejectsAStaleRawLine() {
        val source = "- [ ] current\r\nnext"

        assertEquals(
            source,
            toggleTaskCheck(source, TaskActionRef(0, "- [ ] old", "\r\n")),
        )
    }

    @Test
    fun orderedListsPreserveNumberPrefixWithSpacesAndTabs() {
        val lines = parseLines("1. First item\n2.\tTabbed item\n10.   Spaced item\n- Bullet item")
        assertEquals(
            listOf(
                MdLine.Ordered("1.", "First item"),
                MdLine.Ordered("2.", "Tabbed item"),
                MdLine.Ordered("10.", "Spaced item"),
                MdLine.Bullet("Bullet item"),
            ),
            lines,
        )
    }

    @Test
    fun calculateInSampleSizeDownsamplesLargeImagesWithinMaxEdge() {
        assertEquals(1, calculateInSampleSize(1920, 1080))
        assertEquals(1, calculateInSampleSize(800, 600))
        assertEquals(2, calculateInSampleSize(3840, 2160))
        assertEquals(4, calculateInSampleSize(4000, 3000))
        assertEquals(4, calculateInSampleSize(3000, 6000))
        assertEquals(1, calculateInSampleSize(0, 0))
    }

    @Test
    fun decodePreviewImageBoundedHandlesTwelveSlowPhotosWithoutQueueTimeout() = runBlocking {
        // 12 tasks x 80ms at parallelism 3 takes ~320ms total wall time (> 200ms per-task timeout).
        // Because timeout starts only after acquiring a decode slot, all 12 must succeed.
        val results = (1..12).map { index ->
            async {
                decodePreviewImageBounded(timeoutMs = 200L) {
                    Thread.sleep(80L)
                    "decoded-$index"
                }
            }
        }.awaitAll()

        assertEquals((1..12).map { "decoded-$it" }, results)
    }

    @Test
    fun addedCameraPhotosAreImmediatelyLookupableBeforeFullIndexCompletes() {
        ObsidianFileIndex.clearForTest()
        val vault = "/test-vault-camera"
        try {
            val photos = (1..8).map { i -> "Daily/附件/2026-11-19_085154_qd_camera_$i.jpg" }
            photos.forEach { ObsidianFileIndex.added(vault, it) }

            // Uniqueness index must stay null until a full scan completes.
            assertNull(ObsidianFileIndex.paths(vault))
            // Preview lookup paths must immediately contain every newly captured photo.
            val lookup = ObsidianFileIndex.lookupPaths(vault)
            assertEquals(photos, lookup)
            photos.forEach { rel ->
                val name = rel.substringAfterLast('/')
                val candidates = ObsidianLinkPolicy.candidates(
                    path = name,
                    sourceNote = "Daily/2026-11-19.md",
                    wiki = true,
                    knownPaths = lookup,
                    attachmentFolder = "/",
                )
                assertTrue("Expected $rel in candidates=$candidates", candidates.contains(rel))
            }
        } finally {
            ObsidianFileIndex.clearForTest()
        }
    }

    @Test
    fun prepareMdLinesMarksFullyHiddenTaskBulletOrderedAndImageForCleanSpacer() {
        val markdown = listOf(
            "- [ ] 模板任务",
            "- 模板列表",
            "1. 模板序号",
            "![[banner.png]]",
            "正文保留",
        ).joinToString("\r\n")

        val prepared = prepareMdLines(
            text = markdown,
            hiddenDisplayTexts = listOf(
                "- [ ] 模板任务\n- 模板列表\n1. 模板序号\n",
                "![[banner.png]]",
            ),
        )

        assertTrue(prepared[0].fullyHidden && !prepared[0].collapseLine)
        assertTrue(prepared[1].fullyHidden && prepared[1].collapseLine)
        assertTrue(prepared[2].fullyHidden && prepared[2].collapseLine)
        assertTrue(prepared[3].fullyHidden && !prepared[3].collapseLine)
        assertTrue(!prepared[4].fullyHidden && !prepared[4].collapseLine)
    }

    @Test
    fun visibleDisplayForPreviewRemovesHiddenTextIncludingEmojiAndKeepsSurvivingStyles() {
        val prepared = prepareMdLines(
            text = "[[模板页|📌隐藏别名]] **保留加粗**",
            hiddenDisplayTexts = listOf("[[📌隐藏别名]]"),
        ).single()

        val visibleFromPrepared = visibleDisplayForPreview(prepared.display, prepared.hiddenRanges)
        assertEquals(" 保留加粗", visibleFromPrepared.text)
        assertEquals(listOf(DisplayStyleRange(1, 5, DisplayStyleKind.BOLD)), visibleFromPrepared.styles)

        val directDisplay = DisplayText(
            text = "📌隐藏前缀 保留加粗 隐藏链接",
            styles = listOf(
                DisplayStyleRange(7, 11, DisplayStyleKind.BOLD),
                DisplayStyleRange(12, 16, DisplayStyleKind.LINK),
            ),
        )
        val directRanges = HiddenTextPolicy.ranges(directDisplay.text, listOf("📌隐藏前缀 ", " 隐藏链接"))
        val directVisible = visibleDisplayForPreview(directDisplay, directRanges)
        assertEquals("保留加粗", directVisible.text)
        assertEquals(listOf(DisplayStyleRange(0, 4, DisplayStyleKind.BOLD)), directVisible.styles)
    }
}
