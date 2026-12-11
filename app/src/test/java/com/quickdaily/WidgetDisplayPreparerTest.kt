package com.quickdaily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetDisplayPreparerTest {
    @Test
    fun readWidgetUsesFinalMarkdownTextAndKeepsPlainModeLiteral() {
        val items = listOf(
            ReadWidgetItem(
                type = "quote",
                text = "**hello** #tag [[Page|Alias]]",
            ),
            ReadWidgetItem(
                type = "plain",
                text = "**literal** [[Page]]",
                renderInlineMarkdown = false,
            ),
        )

        val prepared = WidgetDisplayPreparer.prepareRead(items, listOf("hello"))

        assertEquals(" ▍ hello #tag [[Alias]]", prepared[0].display.text)
        assertEquals("**literal** [[Page]]", prepared[1].display.text)
        assertEquals(
            listOf(
                DisplayRange(3, 8),
            ),
            prepared[0].hiddenRanges,
        )
        assertTrue(!prepared[0].collapseLine)
        assertTrue(prepared[0].display.styles.any { it.kind == DisplayStyleKind.WIKILINK })
    }

    @Test
    fun readWidgetCanMatchAcrossOrdinaryLinesButImagesAreBarriers() {
        val visible = listOf(
            ReadWidgetItem("plain", "alpha"),
            ReadWidgetItem("plain", "beta"),
        )
        val blocked = listOf(
            ReadWidgetItem("plain", "alpha"),
            ReadWidgetItem("image"),
            ReadWidgetItem("plain", "beta"),
        )

        val visiblePrepared = WidgetDisplayPreparer.prepareRead(visible, listOf("alpha\nbeta"))
        val blockedPrepared = WidgetDisplayPreparer.prepareRead(blocked, listOf("alpha\nbeta"))

        assertEquals(listOf(DisplayRange(0, 5)), visiblePrepared[0].hiddenRanges)
        assertEquals(listOf(DisplayRange(0, 4)), visiblePrepared[1].hiddenRanges)
        assertTrue(blockedPrepared.all { it.hiddenRanges.isEmpty() })
    }

    @Test
    fun readWidgetCanMatchPastedMarkdownSourceAfterRenderTransforms() {
        val items = listOf(
            ReadWidgetItem(
                type = "heading",
                text = "最近修改",
                rawLine = "# 最近修改",
                lineSeparator = "\n",
            ),
            ReadWidgetItem(
                type = "plain",
                text = "key: value",
                rawLine = "  key: value",
                lineSeparator = "",
            ),
        )

        val prepared = WidgetDisplayPreparer.prepareRead(
            items,
            listOf("# 最近修改\n  key: value"),
        )

        assertEquals("最近修改", prepared[0].display.text)
        assertEquals("key: value", prepared[1].display.text)
        assertEquals(listOf(DisplayRange(0, 4)), prepared[0].hiddenRanges)
        assertEquals(listOf(DisplayRange(0, 10)), prepared[1].hiddenRanges)
        assertTrue(!prepared[0].collapseLine)
        assertTrue(prepared[1].collapseLine)
    }

    @Test
    fun taskWidgetOnlyJoinsConsecutiveRowsFromTheSameSourceAndPreservesPayload() {
        val first = task("alpha", "/vault/a.md", 4)
        val second = task("beta", "/vault/a.md", 5)
        val gap = task("gamma", "/vault/a.md", 7)
        val otherPath = task("delta", "/vault/b.md", 8)

        val prepared = WidgetDisplayPreparer.prepareTasks(
            listOf(first, second, gap, otherPath),
            listOf("alpha\nbeta"),
        )

        assertEquals(listOf(DisplayRange(0, 5)), prepared[0].hiddenRanges)
        assertEquals(listOf(DisplayRange(0, 4)), prepared[1].hiddenRanges)
        assertTrue(prepared[2].hiddenRanges.isEmpty())
        assertTrue(prepared[3].hiddenRanges.isEmpty())
        assertEquals(first, prepared[0].source)
        assertEquals("- [ ] beta", prepared[1].source.rawLine)
    }

    @Test
    fun taskHeadersAreBarriersAndAreNeverHidden() {
        val header = TaskWidgetTaskParser.fileHeader("a.md", true)
        val tasks = listOf(
            task("alpha", "/vault/a.md", 0),
            header,
            task("beta", "/vault/a.md", 1),
        )

        val prepared = WidgetDisplayPreparer.prepareTasks(tasks, listOf("alpha\nbeta"))

        assertTrue(prepared.all { it.hiddenRanges.isEmpty() })
        assertEquals("a", prepared[1].display.text)
    }

    @Test
    fun taskHeadersRemainVisibleEvenWhenTheirLabelMatches() {
        val header = TaskWidgetTaskParser.fileHeader("private.md", true)

        val prepared = WidgetDisplayPreparer.prepareTasks(listOf(header), listOf("private"))

        assertEquals("private", prepared.single().display.text)
        assertTrue(prepared.single().hiddenRanges.isEmpty())
    }

    @Test
    fun taskWidgetRendersInlineMarkdownSoAliasAndBoldRulesMatchConsistently() {
        val tasks = listOf(
            task("**模板** [[长页面名|别名提示]]", "/vault/today.md", 0),
            task("真正要做的事", "/vault/today.md", 1),
        )

        val prepared = WidgetDisplayPreparer.prepareTasks(tasks, listOf("[[别名提示]]"))
        val filtered = WidgetDisplayPreparer.filterForTaskWidget(prepared)

        assertEquals("模板 [[别名提示]]", prepared[0].display.text)
        assertTrue(prepared[0].hiddenRanges.isNotEmpty())
        assertTrue(prepared[1].hiddenRanges.isEmpty())
        assertEquals(2, filtered.size)

        val fullHidePrepared = WidgetDisplayPreparer.prepareTasks(tasks, listOf("模板 [[别名提示]]"))
        val fullHideFiltered = WidgetDisplayPreparer.filterForTaskWidget(fullHidePrepared)
        assertTrue(fullHidePrepared[0].fullyHidden)
        assertEquals(listOf("真正要做的事"), fullHideFiltered.map { it.display.text })
    }

    @Test
    fun filterForTaskWidgetDropsFullyHiddenTasksAndOrphanHeaders() {
        val headerA = TaskWidgetTaskParser.fileHeader("a.md", true)
        val hiddenTask = task("占位任务", "/vault/a.md", 0)
        val headerB = TaskWidgetTaskParser.fileHeader("b.md", false)
        val visibleTask = task("正常任务", "/vault/b.md", 0)

        val prepared = WidgetDisplayPreparer.prepareTasks(
            listOf(headerA, hiddenTask, headerB, visibleTask),
            listOf("占位任务"),
        )
        val filtered = WidgetDisplayPreparer.filterForTaskWidget(prepared)

        assertEquals(listOf("b", "正常任务"), filtered.map { it.display.text })
    }

    @Test
    fun readWidgetCollapsesMultilineBlockWithBlankLineAndTrailingNewline() {
        val body = "## 复盘\r\n\r\n- 模板项 \r\n正常正文"
        val items = WidgetContentLoader.parseReadLines(body, body, "/vault/today.md", 0)

        val prepared = WidgetDisplayPreparer.prepareRead(items, listOf("## 复盘\n\n- 模板项\n"))
        val filtered = WidgetDisplayPreparer.filterForReadWidget(prepared)

        assertEquals(2, filtered.size)
        assertTrue(filtered[0].fullyHidden)
        assertEquals("正常正文", filtered[1].display.text)
    }

    @Test
    fun readWidgetPreservesSurroundingTextForInlinePartialRulesAndHidesFullLines() {
        val body = buildString {
            append("VisibleKeepTop\n")
            append("- [ ] SecretTaskHidden 🔥\n")
            append("- SecretBulletHidden\n")
            append("1. SecretOrderedHidden\n")
            append("BlockHead  \r\n\r\nBlockTail\n")
            append("![[cover.png]]\n")
            append("PlainLeft SecretLink🎉 PlainRight\n")
            append("KeepLeft [SecretLink🎉](https://example.com) KeepRight\n")
            append("- BulletLeft [SecretLink🎉](https://example.com) BulletRight")
        }
        val items = WidgetContentLoader.parseReadLines(body, body, "/vault/today.md", 0)

        val preparedDisplayRule = WidgetDisplayPreparer.prepareRead(
            items,
            listOf(
                "\n\n- [ ] SecretTaskHidden 🔥\n\n",
                "- SecretBulletHidden",
                "1. SecretOrderedHidden",
                "\nBlockHead\n\nBlockTail\n",
                "![[cover.png]]",
                "SecretLink🎉",
            ),
        )
        val visibleDisplayRule = WidgetDisplayPreparer.filterForReadWidget(preparedDisplayRule)
            .filterNot { it.fullyHidden }
            .map { HiddenTextPolicy.stripHiddenRanges(it.display, it.hiddenRanges).text }

        assertEquals(
            listOf(
                "VisibleKeepTop",
                "PlainLeft  PlainRight",
                "KeepLeft  KeepRight",
                "  •  BulletLeft  BulletRight",
            ),
            visibleDisplayRule,
        )

        val preparedRawLinkRule = WidgetDisplayPreparer.prepareRead(
            items,
            listOf("[SecretLink🎉](https://example.com)"),
        )
        val linkLine = preparedRawLinkRule.first { it.source.rawLine?.startsWith("KeepLeft") == true }
        val bulletLine = preparedRawLinkRule.first { it.source.rawLine?.startsWith("- BulletLeft") == true }
        assertTrue(!linkLine.fullyHidden)
        assertEquals("KeepLeft  KeepRight", HiddenTextPolicy.stripHiddenRanges(linkLine.display, linkLine.hiddenRanges).text)
        assertTrue(!bulletLine.fullyHidden)
        assertEquals("  •  BulletLeft  BulletRight", HiddenTextPolicy.stripHiddenRanges(bulletLine.display, bulletLine.hiddenRanges).text)
    }

    @Test
    fun taskWidgetPreservesSurroundingTextForInlinePartialRulesAndHidesFullTask() {
        val tasks = listOf(
            task("SecretTaskHidden 🔥", "/vault/today.md", 0),
            task("KeepLeft [SecretLink🎉](https://example.com) KeepRight", "/vault/today.md", 1),
            task("PlainLeft SecretLink🎉 PlainRight", "/vault/today.md", 2),
        )

        val byDisplay = WidgetDisplayPreparer.prepareTasks(
            tasks,
            listOf("\n- [ ] SecretTaskHidden 🔥\n", "SecretLink🎉"),
        )
        val filteredByDisplay = WidgetDisplayPreparer.filterForTaskWidget(byDisplay)
        assertEquals(2, filteredByDisplay.size)
        assertEquals(
            listOf("KeepLeft  KeepRight", "PlainLeft  PlainRight"),
            filteredByDisplay.map { HiddenTextPolicy.stripHiddenRanges(it.display, it.hiddenRanges).text },
        )

        val byRawLink = WidgetDisplayPreparer.prepareTasks(
            tasks,
            listOf("[SecretLink🎉](https://example.com)"),
        )
        assertTrue(!byRawLink[1].fullyHidden)
        assertEquals(
            "KeepLeft  KeepRight",
            HiddenTextPolicy.stripHiddenRanges(byRawLink[1].display, byRawLink[1].hiddenRanges).text,
        )
    }

    private fun task(text: String, path: String, lineIndex: Int) = TaskWidgetItem(
        text = text,
        sourcePath = path,
        lineIndex = lineIndex,
        rawLine = "- [ ] $text",
        checked = false,
        indentLevel = 0,
        rootLineIndex = lineIndex,
        lineSeparator = "\n",
    )
}
