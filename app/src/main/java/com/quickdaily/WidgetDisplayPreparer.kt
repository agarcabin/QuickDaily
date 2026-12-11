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
        val displays = items.map { item -> readDisplay(item, imagePlaceholder) }
        val flow = items.mapIndexed { index, item ->
            HiddenFlowItem(
                display = displays[index],
                sourceText = item.rawLine,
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
        val displays = items.map { item ->
            if (item.isDateHeader || item.isFileHeader) {
                DisplayText(item.text)
            } else {
                InlineDisplayPolicy.render(item.text.trim(), InlineSurface.WIDGET)
            }
        }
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
                HiddenFlowItem(
                    display = displays[index],
                    sourceText = item.rawLine,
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

    private fun readDisplay(item: ReadWidgetItem, imagePlaceholder: String): DisplayText = when (item.type) {
        "task", "heading", "ordered" -> InlineDisplayPolicy.render(item.text, InlineSurface.WIDGET)
        "quote" -> DisplayText(" ▍ ").plus(InlineDisplayPolicy.render(item.text, InlineSurface.WIDGET))
        "bullet" -> DisplayText("  •  ").plus(InlineDisplayPolicy.render(item.text, InlineSurface.WIDGET))
        "image" -> DisplayText(imagePlaceholder)
        "hr" -> DisplayText(" ─────────────────")
        "blank" -> DisplayText("")
        else -> if (item.renderInlineMarkdown) {
            InlineDisplayPolicy.render(item.text, InlineSurface.WIDGET)
        } else {
            DisplayText(item.text)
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
