package com.quickdaily.markdown

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.quickdaily.TaskActionRef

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
    fun previewImageReaderHandlesSixConcurrentRequestsWithoutRejection() {
        val pool = Executors.newFixedThreadPool(6)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        try {
            val futures = (1..6).map { index ->
                pool.submit(Callable {
                    previewImageReader.load("test-preview-image-$index", index) {
                        started.countDown()
                        release.await(1, TimeUnit.SECONDS)
                        "decoded-$index"
                    }
                })
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            release.countDown()
            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals((1..6).map { "decoded-$it" }, results)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
