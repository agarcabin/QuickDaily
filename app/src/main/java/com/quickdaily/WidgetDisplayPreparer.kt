package com.quickdaily

import android.content.Context

internal data class PreparedReadWidgetItem(
    val source: ReadWidgetItem,
    val display: DisplayText,
    val hiddenRanges: List<DisplayRange>,
    val collapseLine: Boolean,
    val fullyHidden: Boolean = false,
)

internal data class PreparedTaskWidgetItem(
    val source: TaskWidgetItem,
    val display: DisplayText,
    val hiddenRanges: List<DisplayRange>,
    val collapseLine: Boolean,
    val fullyHidden: Boolean = false,
)

internal object WidgetDisplayPreparer {
    fun rules(context: Context): List<String> = HiddenTextConfig.read(
        context.getSharedPreferences("QuickDaily", Context.MODE_PRIVATE),
    )

    fun prepareRead(
        items: List<ReadWidgetItem>,
        rules: List<String>,
        imagePlaceholder: String = "[图片]",
    ): List<PreparedReadWidgetItem> {
        val mappedDisplays = items.map { item -> readDisplayMapped(item, imagePlaceholder) }
        val displays = mappedDisplays.map { it.first }
        val flow = items.mapIndexed { index, item ->
            val (display, inlineOffset, sourceMap) = mappedDisplays[index]
            HiddenFlowItem(
                display = display,
                sourceText = item.rawLine,
                sourceInlineOffset = inlineOffset,
                sourceMap = sourceMap,
                joinsPrevious = true,
                barrierBefore = item.type == "image",
                barrierAfter = item.type == "image",
            )
        }
        val applied = HiddenTextPolicy.applyDetailed(flow, rules)
        val collapsed = HiddenTextPolicy.collapseExtraRows(flow, applied.rangesByItem, applied.hiddenEmptyItems)
        return items.indices.map { index ->
            val hiddenRanges = applied.rangesByItem[index]
            val fullyHidden = HiddenTextPolicy.isFullyHidden(displays[index], hiddenRanges) ||
                applied.hiddenEmptyItems[index]
            PreparedReadWidgetItem(items[index], displays[index], hiddenRanges, collapsed[index], fullyHidden)
        }
    }

    fun filterForReadWidget(items: List<PreparedReadWidgetItem>): List<PreparedReadWidgetItem> =
        items.filterNot { it.collapseLine }

    fun prepareTasks(
        items: List<TaskWidgetItem>,
        rules: List<String>,
    ): List<PreparedTaskWidgetItem> {
        val mappedDisplays = items.map { item ->
            if (item.isDateHeader || item.isFileHeader) {
                Triple(DisplayText(item.text), 0, null as SourceDisplayMap?)
            } else {
                val inlineText = item.text.trim()
                val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, inlineText)
                val mapped = InlineDisplayPolicy.renderMapped(
                    raw = inlineText,
                    surface = InlineSurface.WIDGET,
                    rawOffset = offset,
                    displayOffset = 0,
                )
                Triple(mapped.display, offset, mapped.sourceMap)
            }
        }
        val displays = mappedDisplays.map { it.first }
        val flow = items.mapIndexed { index, item ->
            if (item.isDateHeader || item.isFileHeader) {
                HiddenFlowItem(
                    // Headers delimit task groups but are not task text targets.
                    display = DisplayText(""),
                    sourceText = null,
                    joinsPrevious = false,
                    barrierBefore = true,
                    barrierAfter = true,
                )
            } else {
                val previous = items.getOrNull(index - 1)
                val continuous = previous != null &&
                    !previous.isDateHeader &&
                    !previous.isFileHeader &&
                    previous.sourcePath == item.sourcePath &&
                    previous.lineIndex >= 0 &&
                    item.lineIndex == previous.lineIndex + 1
                val (display, inlineOffset, sourceMap) = mappedDisplays[index]
                HiddenFlowItem(
                    display = display,
                    sourceText = item.rawLine,
                    sourceInlineOffset = inlineOffset,
                    sourceMap = sourceMap,
                    joinsPrevious = continuous,
                    barrierBefore = !continuous,
                )
            }
        }
        val applied = HiddenTextPolicy.applyDetailed(flow, rules)
        val collapsed = HiddenTextPolicy.collapseExtraRows(flow, applied.rangesByItem, applied.hiddenEmptyItems)
        return items.indices.map { index ->
            val isHeader = items[index].isDateHeader || items[index].isFileHeader
            val hiddenRanges = applied.rangesByItem[index]
            val fullyHidden = !isHeader && HiddenTextPolicy.isFullyHidden(displays[index], hiddenRanges)
            PreparedTaskWidgetItem(items[index], displays[index], hiddenRanges, collapsed[index], fullyHidden)
        }
    }

    fun filterForTaskWidget(items: List<PreparedTaskWidgetItem>): List<PreparedTaskWidgetItem> {
        val visible = items.filterNot { it.collapseLine || it.fullyHidden }
        return buildList {
            visible.forEachIndexed { index, item ->
                val isHeader = item.source.isDateHeader || item.source.isFileHeader
                if (!isHeader) {
                    add(item)
                    return@forEachIndexed
                }
                val hasVisibleTaskAfter = visible
                    .drop(index + 1)
                    .takeWhile { !it.source.isDateHeader && !it.source.isFileHeader }
                    .isNotEmpty()
                if (hasVisibleTaskAfter) {
                    add(item)
                }
            }
        }
    }

    private fun readDisplayMapped(
        item: ReadWidgetItem,
        imagePlaceholder: String,
    ): Triple<DisplayText, Int, SourceDisplayMap?> = when (item.type) {
        "task", "heading", "ordered" -> {
            val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, item.text)
            val mapped = InlineDisplayPolicy.renderMapped(item.text, InlineSurface.WIDGET, rawOffset = offset)
            Triple(mapped.display, offset, mapped.sourceMap)
        }
        "quote" -> {
            val prefix = DisplayText(" ▍ ")
            val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, item.text)
            val mapped = InlineDisplayPolicy.renderMapped(
                raw = item.text,
                surface = InlineSurface.WIDGET,
                rawOffset = offset,
                displayOffset = prefix.text.length,
            )
            Triple(prefix.plus(mapped.display), offset, mapped.sourceMap)
        }
        "bullet" -> {
            val prefix = DisplayText("  •  ")
            val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, item.text)
            val mapped = InlineDisplayPolicy.renderMapped(
                raw = item.text,
                surface = InlineSurface.WIDGET,
                rawOffset = offset,
                displayOffset = prefix.text.length,
            )
            Triple(prefix.plus(mapped.display), offset, mapped.sourceMap)
        }
        "image" -> Triple(DisplayText(imagePlaceholder), 0, null)
        "hr" -> Triple(DisplayText(" ─────────────────"), 0, null)
        "blank" -> Triple(DisplayText(""), 0, null)
        else -> if (item.renderInlineMarkdown) {
            val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, item.text)
            val mapped = InlineDisplayPolicy.renderMapped(item.text, InlineSurface.WIDGET, rawOffset = offset)
            Triple(mapped.display, offset, mapped.sourceMap)
        } else {
            val offset = InlineDisplayPolicy.findInlineSourceOffset(item.rawLine, item.text)
            Triple(DisplayText(item.text), offset, SourceDisplayMap.literal(offset, 0, item.text.length))
        }
    }

    private fun DisplayText.plus(other: DisplayText): DisplayText {
        val offset = text.length
        return DisplayText(
            text = text + other.text,
            styles = styles + other.styles.map { it.copy(start = it.start + offset, end = it.end + offset) },
        )
    }
}
