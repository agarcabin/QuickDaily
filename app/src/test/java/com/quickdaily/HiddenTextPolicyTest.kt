package com.quickdaily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenTextPolicyTest {
    @Test
    fun matchingIsLiteralCaseSensitiveAndMergesOverlaps() {
        assertEquals(
            listOf(DisplayRange(0, 5)),
            HiddenTextPolicy.ranges("ababa", listOf("aba", "bab")),
        )
        assertTrue(HiddenTextPolicy.ranges("ABC", listOf("abc")).isEmpty())
        assertEquals(
            listOf(DisplayRange(1, 4)),
            HiddenTextPolicy.ranges("a.*[", listOf(".*[")),
        )
    }

    @Test
    fun rulesNormalizeLineEndingsAndDropOnlyBlankRules() {
        assertEquals(
            listOf("a\nb", "a\nb"),
            HiddenTextPolicy.normalizeRules(listOf("a\r\nb", "a\rb", " \t")),
        )
    }

    @Test
    fun multilineMatchMasksOwnedCharactersButNeverSyntheticNewline() {
        val hidden = HiddenTextPolicy.apply(
            listOf(
                HiddenFlowItem(DisplayText("alpha")),
                HiddenFlowItem(DisplayText("beta")),
            ),
            listOf("alpha\nbeta"),
        )

        assertEquals(listOf(DisplayRange(0, 5)), hidden[0])
        assertEquals(listOf(DisplayRange(0, 4)), hidden[1])
    }

    @Test
    fun rawSourceMatchCanHideMarkdownSyntaxThatWasRemovedFromDisplay() {
        val flow = listOf(
                HiddenFlowItem(
                    display = DisplayText("最近修改"),
                    sourceText = "# 最近修改",
                ),
                HiddenFlowItem(
                    display = DisplayText("key: value"),
                    sourceText = "  key: value",
                ),
        )
        val hidden = HiddenTextPolicy.apply(
            flow,
            listOf("# 最近修改\n  key: value"),
        )

        assertEquals(listOf(DisplayRange(0, 4)), hidden[0])
        assertEquals(listOf(DisplayRange(0, 10)), hidden[1])
        assertEquals(
            listOf(false, true),
            HiddenTextPolicy.collapseExtraRows(flow, hidden),
        )
    }

    @Test
    fun barriersPreventCrossItemMatches() {
        val hidden = HiddenTextPolicy.apply(
            listOf(
                HiddenFlowItem(DisplayText("alpha")),
                HiddenFlowItem(
                    DisplayText("[图片]"),
                    barrierBefore = true,
                    barrierAfter = true,
                ),
                HiddenFlowItem(DisplayText("beta")),
            ),
            listOf("alpha\nbeta"),
        )

        assertEquals(listOf(emptyList<DisplayRange>(), emptyList(), emptyList()), hidden)
    }

    @Test
    fun emojiRangesUseUtf16Offsets() {
        assertEquals(
            listOf(DisplayRange(0, 2)),
            HiddenTextPolicy.ranges("🙂abc", listOf("🙂")),
        )
    }

    @Test
    fun rulesWithLeadingOrTrailingNewlinesMatchAtDocumentEdgesAndBarriers() {
        val flow = listOf(
            HiddenFlowItem(DisplayText("顶部模板"), sourceText = "## 顶部模板"),
            HiddenFlowItem(DisplayText("正文"), sourceText = "正文"),
            HiddenFlowItem(DisplayText("[图片]"), sourceText = "![[a.png]]", barrierBefore = true, barrierAfter = true),
            HiddenFlowItem(DisplayText("底部模板"), sourceText = "## 底部模板"),
            HiddenFlowItem(DisplayText("结束行"), sourceText = "- 结束行"),
        )

        val applied = HiddenTextPolicy.applyDetailed(
            flow,
            listOf(
                "\n## 顶部模板\n",
                "## 底部模板\n- 结束行\n",
            ),
        )

        assertTrue(HiddenTextPolicy.isFullyHidden(flow[0].display, applied.rangesByItem[0]))
        assertTrue(applied.rangesByItem[1].isEmpty())
        assertTrue(applied.rangesByItem[2].isEmpty())
        assertTrue(HiddenTextPolicy.isFullyHidden(flow[3].display, applied.rangesByItem[3]))
        assertTrue(HiddenTextPolicy.isFullyHidden(flow[4].display, applied.rangesByItem[4]))
    }

    @Test
    fun trailingSpacesAndBomDoNotBreakRuleMatching() {
        val flow = listOf(
            HiddenFlowItem(DisplayText("今日复盘"), sourceText = "\uFEFF## 今日复盘  "),
            HiddenFlowItem(DisplayText("做得好的事"), sourceText = "- 做得好的事\t "),
            HiddenFlowItem(DisplayText("正常内容"), sourceText = "正常内容"),
        )

        val applied = HiddenTextPolicy.applyDetailed(
            flow,
            listOf("## 今日复盘\n- 做得好的事"),
        )

        assertTrue(HiddenTextPolicy.isFullyHidden(flow[0].display, applied.rangesByItem[0]))
        assertTrue(HiddenTextPolicy.isFullyHidden(flow[1].display, applied.rangesByItem[1]))
        assertTrue(applied.rangesByItem[2].isEmpty())
    }

    @Test
    fun multilineRuleWithInternalBlankLineCollapsesEntireBlockToSingleSpacer() {
        val flow = listOf(
            HiddenFlowItem(DisplayText("模板头"), sourceText = "## 模板头"),
            HiddenFlowItem(DisplayText(""), sourceText = ""),
            HiddenFlowItem(DisplayText("模板尾"), sourceText = "- 模板尾"),
            HiddenFlowItem(DisplayText("正常内容"), sourceText = "正常内容"),
        )

        val applied = HiddenTextPolicy.applyDetailed(flow, listOf("## 模板头\n\n- 模板尾"))
        val collapsed = HiddenTextPolicy.collapseExtraRows(flow, applied.rangesByItem, applied.hiddenEmptyItems)

        assertTrue(applied.hiddenEmptyItems[1])
        assertEquals(listOf(false, true, true, false), collapsed)
    }

    @Test
    fun regexMetacharactersAndMultipleOccurrencesAndCrLfAllMatchLiterally() {
        val text = "a [x](1)*+?^\$.|\\ b\r\nc [x](1)*+?^\$.|\\ d"
        val rule = "[x](1)*+?^\$.|\\"

        val ranges = HiddenTextPolicy.ranges(text, listOf(rule))
        assertEquals(2, ranges.size)
        assertEquals(rule, text.substring(ranges[0].start, ranges[0].end))
        assertEquals(rule, text.substring(ranges[1].start, ranges[1].end))

        val multilineRanges = HiddenTextPolicy.ranges("foo\r\nbar\r\nfoo\r\nbar", listOf("foo\nbar"))
        assertEquals(listOf(DisplayRange(0, 8), DisplayRange(10, 18)), multilineRanges)
    }

    @Test
    fun stripHiddenRangesRemovesHiddenSlicesAndRemapsStylesAndTags() {
        val display = DisplayText(
            text = "📌secret hello world #keep #drop",
            styles = listOf(
                DisplayStyleRange(0, 8, DisplayStyleKind.LINK),
                DisplayStyleRange(9, 14, DisplayStyleKind.BOLD),
            ),
        )
        val hidden = HiddenTextPolicy.ranges(display.text, listOf("📌secret ", "#drop"))

        val stripped = HiddenTextPolicy.stripHiddenRanges(display, hidden)
        val remappedTags = HiddenTextPolicy.remapTagRanges(
            TagHighlightPolicy.ranges(display.text),
            display.text.length,
            hidden,
        )

        assertEquals("hello world #keep ", stripped.text)
        assertEquals(listOf(DisplayStyleRange(0, 5, DisplayStyleKind.BOLD)), stripped.styles)
        assertEquals(listOf(TagHighlightRange(12, 17)), remappedTags)
    }

    @Test
    fun inlinePartialMatchInPlainTextNeverHidesWholeLine() {
        val raw = "PlainLeft SecretLink🎉 PlainRight"
        val mapped = InlineDisplayPolicy.renderMapped(raw, InlineSurface.EDITOR)
        val flow = listOf(
            HiddenFlowItem(
                display = mapped.display,
                sourceText = raw,
                sourceMap = mapped.sourceMap,
            ),
        )

        val applied = HiddenTextPolicy.applyDetailed(flow, listOf("SecretLink🎉"))
        val visible = HiddenTextPolicy.stripHiddenRanges(mapped.display, applied.rangesByItem[0])

        assertTrue(!HiddenTextPolicy.isFullyHidden(mapped.display, applied.rangesByItem[0]))
        assertEquals("PlainLeft  PlainRight", visible.text)
    }

    @Test
    fun inlinePartialMatchInMarkdownLinkHidesOnlyLinkForBothDisplayAndRawRules() {
        val raw = "KeepLeft [SecretLink🎉](https://example.com) KeepRight"
        val mapped = InlineDisplayPolicy.renderMapped(raw, InlineSurface.EDITOR)
        val flow = listOf(
            HiddenFlowItem(
                display = mapped.display,
                sourceText = raw,
                sourceMap = mapped.sourceMap,
            ),
        )

        val byDisplayRule = HiddenTextPolicy.applyDetailed(flow, listOf("SecretLink🎉"))
        val visibleByDisplay = HiddenTextPolicy.stripHiddenRanges(mapped.display, byDisplayRule.rangesByItem[0])
        assertTrue(!HiddenTextPolicy.isFullyHidden(mapped.display, byDisplayRule.rangesByItem[0]))
        assertEquals("KeepLeft  KeepRight", visibleByDisplay.text)
        assertTrue(visibleByDisplay.styles.isEmpty())

        val byRawLinkRule = HiddenTextPolicy.applyDetailed(flow, listOf("[SecretLink🎉](https://example.com)"))
        val visibleByRawLink = HiddenTextPolicy.stripHiddenRanges(mapped.display, byRawLinkRule.rangesByItem[0])
        assertTrue(!HiddenTextPolicy.isFullyHidden(mapped.display, byRawLinkRule.rangesByItem[0]))
        assertEquals("KeepLeft  KeepRight", visibleByRawLink.text)
        assertTrue(visibleByRawLink.styles.isEmpty())
    }

    @Test
    fun rawPartialMatchWithoutSourceMapDoesNotEscalateToFullLineHide() {
        val flow = listOf(
            HiddenFlowItem(
                display = DisplayText("KeepLeft SecretLink🎉 KeepRight"),
                sourceText = "KeepLeft [SecretLink🎉](https://example.com) KeepRight",
            ),
        )

        val applied = HiddenTextPolicy.applyDetailed(flow, listOf("SecretLink🎉"))
        val visible = HiddenTextPolicy.stripHiddenRanges(flow[0].display, applied.rangesByItem[0])

        assertTrue(!HiddenTextPolicy.isFullyHidden(flow[0].display, applied.rangesByItem[0]))
        assertEquals("KeepLeft  KeepRight", visible.text)
    }
}
