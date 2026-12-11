package com.quickdaily.markdown

import android.graphics.BitmapFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quickdaily.WidgetContentLoader
import com.quickdaily.TagHighlightPolicy
import com.quickdaily.DisplayRange
import com.quickdaily.DisplayStyleKind
import com.quickdaily.DisplayText
import com.quickdaily.HiddenFlowItem
import com.quickdaily.HiddenTextPolicy
import com.quickdaily.InlineDisplayPolicy
import com.quickdaily.InlineSurface
import com.quickdaily.MappedDisplayText
import com.quickdaily.SourceDisplayMap
import com.quickdaily.SourceDocument
import com.quickdaily.TaskActionRef
import com.quickdaily.util.SafVirtualPath
import com.quickdaily.util.VaultStorage
import com.quickdaily.util.VaultPathUtil
import com.quickdaily.ObsidianConfigSync
import com.quickdaily.ObsidianFileIndex
import com.quickdaily.ObsidianLinkPolicy
import com.quickdaily.BoundedLoader
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// ── Renderer ────────────────────────────────────────────

@Composable
fun MdRenderer(
    text: String,
    vaultBasePath: String? = null,
    imageStoragePath: String? = null,
    sourceNotePath: String? = null,
    hiddenDisplayTexts: List<String> = emptyList(),
    onToggleCheckbox: ((TaskActionRef) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val lines = remember(text, hiddenDisplayTexts) {
        prepareMdLines(text, hiddenDisplayTexts)
    }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val indexedPaths by ObsidianFileIndex.lookupEntries.collectAsStateWithLifecycle()
    LaunchedEffect(vaultBasePath) { vaultBasePath?.let { ObsidianFileIndex.request(context, it) } }
    Column(modifier = modifier.fillMaxWidth()) {
        lines.forEach { prepared ->
            if (prepared.collapseLine) return@forEach
            if (prepared.fullyHidden) {
                Spacer(Modifier.height(8.dp))
                return@forEach
            }
            val line = prepared.line
            when (line) {
                is MdLine.Blank -> Spacer(Modifier.height(8.dp))
                is MdLine.Heading -> {
                    val scale = when (line.level) {
                        1 -> 1.5f; 2 -> 1.3f; 3 -> 1.15f
                        4 -> 1.1f; else -> 1.0f
                    }
                    TagHighlightedBasicText(
                        display = prepared.display,
                        hiddenRanges = prepared.hiddenRanges,
                        style = LocalTextStyle.current.copy(
                            fontSize = (MaterialTheme.typography.bodyLarge.fontSize * scale),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = (20 * scale).sp
                        ),
                        modifier = Modifier.padding(top = if (line.level == 1) 8.dp else 4.dp)
                    )
                }
                is MdLine.Task -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = onToggleCheckbox != null) {
                                onToggleCheckbox?.invoke(line.actionRef)
                            }
                            .padding(
                                start = (line.indentLevel * WidgetContentLoader.SUBTASK_INDENT_DP).dp,
                                top = 2.dp,
                                bottom = 2.dp,
                            )
                    ) {
                        Icon(
                            imageVector = if (line.checked) Icons.Outlined.CheckBox
                                else Icons.Outlined.CheckBoxOutlineBlank,
                            contentDescription = stringResource(
                                if (line.checked) com.quickdaily.R.string.qd_common_checked
                                else com.quickdaily.R.string.qd_common_unchecked,
                            ),
                            tint = if (line.checked) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        TagHighlightedBasicText(
                            display = prepared.display,
                            hiddenRanges = prepared.hiddenRanges,
                            style = LocalTextStyle.current.copy(
                                color = if (line.checked)
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                else MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                }
                is MdLine.Bullet -> {
                    Row(modifier = Modifier.padding(start = 8.dp, top = 1.dp, bottom = 1.dp)) {
                        BasicText(
                            text = AnnotatedString("•"),
                            style = LocalTextStyle.current.copy(
                                color = colors.onSurface,
                                fontWeight = FontWeight.Bold,
                            )
                        )
                        Spacer(Modifier.width(8.dp))
                        TagHighlightedBasicText(
                            display = prepared.display,
                            hiddenRanges = prepared.hiddenRanges,
                            style = LocalTextStyle.current.copy(color = colors.onSurface)
                        )
                    }
                }
                is MdLine.Ordered -> {
                    Row(modifier = Modifier.padding(start = 8.dp, top = 1.dp, bottom = 1.dp)) {
                        BasicText(
                            text = AnnotatedString(line.prefix),
                            style = LocalTextStyle.current.copy(
                                color = colors.onSurface,
                                fontWeight = FontWeight.Medium,
                            )
                        )
                        Spacer(Modifier.width(6.dp))
                        TagHighlightedBasicText(
                            display = prepared.display,
                            hiddenRanges = prepared.hiddenRanges,
                            style = LocalTextStyle.current.copy(color = colors.onSurface)
                        )
                    }
                }
                is MdLine.Image -> {
                    val known = indexedPaths[vaultBasePath]
                    var bitmap by remember(line, vaultBasePath, sourceNotePath, imageStoragePath) {
                        mutableStateOf<android.graphics.Bitmap?>(null)
                    }
                    LaunchedEffect(line, vaultBasePath, sourceNotePath, imageStoragePath, known) {
                        if (bitmap != null) return@LaunchedEffect
                        val decoded = decodePreviewImageBounded {
                            val paths = resolveImagePaths(context, line, vaultBasePath, sourceNotePath, imageStoragePath, known.orEmpty())
                            paths.firstNotNullOfOrNull { decodeImageBitmap(context, it) }
                        }
                        if (decoded != null) {
                            bitmap = decoded
                        }
                    }
                    val loadedBitmap = bitmap
                    if (loadedBitmap != null) {
                        Image(
                            bitmap = loadedBitmap.asImageBitmap(),
                            contentDescription = line.alt,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        BasicText(
                            text = buildAnnotated(prepared.display, prepared.hiddenRanges),
                            style = LocalTextStyle.current.copy(color = colors.onSurfaceVariant),
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
                is MdLine.Plain -> {
                    TagHighlightedBasicText(
                        display = prepared.display,
                        hiddenRanges = prepared.hiddenRanges,
                        style = LocalTextStyle.current.copy(color = colors.onSurface),
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
            }
        }
    }
}

internal data class PreparedMdLine(
    val line: MdLine,
    val display: DisplayText,
    val hiddenRanges: List<DisplayRange>,
    val collapseLine: Boolean,
    val fullyHidden: Boolean = false,
)

internal fun prepareMdLines(
    text: String,
    hiddenDisplayTexts: List<String>,
): List<PreparedMdLine> {
    val lines = parseLines(text)
    val sourceLines = SourceDocument.splitLines(text)
    val mappedDisplays = lines.mapIndexed { index, line ->
        val rawLine = sourceLines.getOrNull(index)?.rawLine
        when (line) {
            MdLine.Blank -> Triple(DisplayText(""), 0, null as SourceDisplayMap?)
            is MdLine.Image -> Triple(DisplayText(line.alt.ifEmpty { "[图片: ${line.path}]" }), 0, null)
            is MdLine.Heading -> mappedMdInline(rawLine, line.text)
            is MdLine.Task -> mappedMdInline(rawLine, line.text)
            is MdLine.Bullet -> mappedMdInline(rawLine, line.text)
            is MdLine.Ordered -> mappedMdInline(rawLine, line.text)
            is MdLine.Plain -> mappedMdInline(rawLine, line.text)
        }
    }
    val displays = mappedDisplays.map { it.first }
    val flow = lines.mapIndexed { index, line ->
        val (display, inlineOffset, sourceMap) = mappedDisplays[index]
        HiddenFlowItem(
            display = display,
            sourceText = sourceLines.getOrNull(index)?.rawLine,
            sourceInlineOffset = inlineOffset,
            sourceMap = sourceMap,
            barrierBefore = line is MdLine.Image,
            barrierAfter = line is MdLine.Image,
        )
    }
    val applied = HiddenTextPolicy.applyDetailed(flow, hiddenDisplayTexts)
    val collapsed = HiddenTextPolicy.collapseExtraRows(flow, applied.rangesByItem, applied.hiddenEmptyItems)
    return lines.indices.map { index ->
        val hiddenRanges = applied.rangesByItem[index]
        val fullyHidden = HiddenTextPolicy.isFullyHidden(displays[index], hiddenRanges) ||
            applied.hiddenEmptyItems[index]
        PreparedMdLine(lines[index], displays[index], hiddenRanges, collapsed[index], fullyHidden)
    }
}

private fun mappedMdInline(
    rawLine: String?,
    inlineText: String,
): Triple<DisplayText, Int, SourceDisplayMap> {
    val offset = InlineDisplayPolicy.findInlineSourceOffset(rawLine, inlineText)
    val mapped: MappedDisplayText = InlineDisplayPolicy.renderMapped(
        raw = inlineText,
        surface = InlineSurface.EDITOR,
        rawOffset = offset,
        displayOffset = 0,
    )
    return Triple(mapped.display, offset, mapped.sourceMap)
}

// ── Inline Parser ────────────────────────────────────────

internal fun visibleDisplayForPreview(
    display: DisplayText,
    hiddenRanges: List<DisplayRange> = emptyList(),
): DisplayText = HiddenTextPolicy.stripHiddenRanges(display, hiddenRanges)

@Composable
private fun buildAnnotated(
    display: DisplayText,
    hiddenRanges: List<DisplayRange> = emptyList(),
): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    val visible = visibleDisplayForPreview(display, hiddenRanges)
    val tagRanges = HiddenTextPolicy.remapTagRanges(
        TagHighlightPolicy.ranges(display.text),
        display.text.length,
        hiddenRanges,
    )
    return AnnotatedString.Builder().apply {
        append(visible.text)
        visible.styles.forEach { range ->
            addStyle(
                when (range.kind) {
                    DisplayStyleKind.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    DisplayStyleKind.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                    DisplayStyleKind.STRIKETHROUGH -> SpanStyle(color = colors.onSurfaceVariant)
                    DisplayStyleKind.CODE -> SpanStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    DisplayStyleKind.LINK -> SpanStyle(
                        color = colors.primary,
                        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                    )
                    DisplayStyleKind.WIKILINK -> SpanStyle(color = colors.primary)
                },
                range.start,
                range.end,
            )
        }
        tagRanges.forEach { range ->
            addStyle(SpanStyle(color = colors.primary), range.start, range.end)
        }
    }.toAnnotatedString()
}

@Composable
private fun TagHighlightedBasicText(
    display: DisplayText,
    hiddenRanges: List<DisplayRange>,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val annotated = buildAnnotated(display, hiddenRanges)
    BasicText(
        text = annotated,
        style = style,
        modifier = modifier,
    )
}

// ── Line Model ───────────────────────────────────────────

sealed class MdLine {
    data object Blank : MdLine()
    data class Heading(val level: Int, val text: String) : MdLine()
    data class Image(val path: String, val alt: String, val wiki: Boolean = false) : MdLine()
    data class Task(
        val index: Int,
        val checked: Boolean,
        val text: String,
        val indentLevel: Int = 0,
        val actionRef: TaskActionRef = TaskActionRef(index, "", ""),
    ) : MdLine()
    data class Bullet(val text: String) : MdLine()
    data class Ordered(val prefix: String, val text: String) : MdLine()
    data class Plain(val text: String) : MdLine()
}

// ── Parser ───────────────────────────────────────────────

private val ORDERED_LIST_RE = Regex("^(\\d+\\.)\\s+(.*)$")
private val IMAGE_INLINE_RE = Regex("""^!\[((?:\\.|[^\]])*)\]\((.+)\)\s*$""")
private val TOGGLE_CHECK_RE = Regex("- \\[x\\]", RegexOption.IGNORE_CASE)
private val IMAGE_WIKI_RE = Regex("""^!\[\[([^\]|]+)(?:\|([^\]]*))?\]\]\s*$""")

fun parseLines(markdown: String): List<MdLine> {
    val result = mutableListOf<MdLine>()
    var taskIndex = 0
    val taskIndentStack = ArrayDeque<TaskIndentEntry>()

    for (record in SourceDocument.splitLines(markdown)) {
        val line = record.rawLine
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> result.add(MdLine.Blank)
            // 图片行 ![](path) 或 ![alt](path)
            trimmed.matches(IMAGE_INLINE_RE) -> {
                val match = IMAGE_INLINE_RE.find(trimmed)!!
                result.add(MdLine.Image(match.groupValues[2], match.groupValues[1]))
            }
            // ![[filename]] wikilink 图片格式
            trimmed.matches(IMAGE_WIKI_RE) -> {
                val match = IMAGE_WIKI_RE.find(trimmed)!!
                val path = match.groupValues[1]
                val alt = match.groupValues.getOrElse(2) { "" }
                result.add(MdLine.Image(path, alt, wiki = true))
            }
            // 标题
            trimmed.matches(Regex("^#{1,6} .*")) -> {
                val level = trimmed.takeWhile { it == '#' }.length
                val text = trimmed.drop(level).trimStart()
                result.add(MdLine.Heading(level.coerceIn(1, 6), text))
            }
            // 任务勾选（必须在普通列表之前判断）
            trimmed.startsWith("- [ ]") || trimmed.startsWith("- [x]") || trimmed.startsWith("- [X]") -> {
                val leadingWhitespace = line.takeWhile { it == ' ' || it == '\t' }
                val indentColumns = leadingWhitespace.fold(0) { total, char ->
                    total + if (char == '\t') 4 else 1
                }
                while (taskIndentStack.isNotEmpty() && taskIndentStack.last().indentColumns >= indentColumns) {
                    taskIndentStack.removeLast()
                }
                val indentLevel = taskIndentStack.lastOrNull()?.let { it.level + 1 } ?: 0
                val checked = trimmed[3] == 'x' || trimmed[3] == 'X'
                val text = trimmed.drop(6).trimStart()
                result.add(
                    MdLine.Task(
                        index = taskIndex++,
                        checked = checked,
                        text = text,
                        indentLevel = indentLevel,
                        actionRef = TaskActionRef(record.index, record.rawLine, record.separator),
                    )
                )
                taskIndentStack.addLast(TaskIndentEntry(indentColumns, indentLevel))
            }
            // 无序列表
            trimmed.startsWith("- ") -> {
                result.add(MdLine.Bullet(trimmed.drop(2).trimStart()))
            }
            // 有序列表
            ORDERED_LIST_RE.matchEntire(trimmed) != null -> {
                val match = ORDERED_LIST_RE.matchEntire(trimmed)!!
                result.add(MdLine.Ordered(prefix = match.groupValues[1], text = match.groupValues[2].trimStart()))
            }
            // 普通文本
            else -> result.add(MdLine.Plain(trimmed))
        }
    }
    return result
}

private data class TaskIndentEntry(
    val indentColumns: Int,
    val level: Int,
)

// ── 编辑器中切换勾选 ────────────────────────────────────

internal const val MAX_PREVIEW_IMAGE_EDGE_PX = 1920

internal fun calculateInSampleSize(
    rawWidth: Int,
    rawHeight: Int,
    maxEdgePx: Int = MAX_PREVIEW_IMAGE_EDGE_PX,
): Int {
    if (rawWidth <= 0 || rawHeight <= 0 || maxEdgePx <= 0) return 1
    var sampleSize = 1
    val longest = maxOf(rawWidth, rawHeight)
    while (longest / sampleSize > maxEdgePx) {
        sampleSize *= 2
    }
    return sampleSize
}

@OptIn(ExperimentalCoroutinesApi::class)
internal val previewImageDispatcher = Dispatchers.IO.limitedParallelism(3)

internal suspend fun <T> decodePreviewImageBounded(
    timeoutMs: Long = 15_000L,
    block: () -> T,
): T? = withContext(previewImageDispatcher) {
    // Start the timeout only after acquiring a decode slot so queued images
    // in long notes never expire while waiting behind earlier photos.
    withTimeoutOrNull(timeoutMs) {
        runCatching(block).getOrNull()
    }
}

private fun resolveImagePaths(context: android.content.Context, image: MdLine.Image, vault: String?,
    source: String?, attachmentFolder: String?, known: List<String>): List<String> {
    if (vault.isNullOrBlank()) return emptyList()
    val path = image.path.removeSurrounding("<", ">")
    if (SafVirtualPath.isSafPath(path)) return if (VaultPathUtil.relativePath(vault, path) != null) listOf(path) else emptyList()
    val local = if (path.startsWith("file:")) ObsidianLinkPolicy.decode(path.removePrefix("file://")) ?: return emptyList() else path
    if (local.startsWith('/') || Regex("^[A-Za-z]:").containsMatchIn(local)) {
        return if (VaultPathUtil.relativePath(vault, local) != null) listOf(local) else emptyList()
    }
    val rules = ObsidianConfigSync.rules(context, vault)
    val effectiveAttachmentFolder = attachmentFolder?.takeIf { it.isNotBlank() } ?: rules.attachmentFolder
    val note = ObsidianConfigSync.sourceNote(context, vault, source, rules)
    return ObsidianLinkPolicy.candidates(path, note, image.wiki, known, effectiveAttachmentFolder)
        .mapNotNull { VaultPathUtil.resolve(vault, it) }
}

private fun decodeImageBitmap(context: android.content.Context, path: String): android.graphics.Bitmap? {
    if (SafVirtualPath.isSafPath(path)) {
        val document = runCatching { VaultStorage.documentForPath(context, path) }.getOrNull() ?: return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(document.uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: return@runCatching null
            val options = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
            }
            context.contentResolver.openInputStream(document.uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        }.getOrNull()
    }
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
        }
        BitmapFactory.decodeFile(path, options)
    }.getOrNull()
}

/** 在原始文本中切换指定位置的任务勾选状态，返回新文本 */
fun toggleTaskCheck(text: String, taskIndex: Int): String {
    val lines = SourceDocument.splitLines(text)
    var count = 0
    var targetIndex = -1
    lines.forEach { record ->
        val trimmed = record.rawLine.trim()
        if (trimmed.startsWith("- [ ]") || trimmed.startsWith("- [x]") || trimmed.startsWith("- [X]")) {
            if (count == taskIndex) {
                targetIndex = record.index
            }
            count++
        }
    }
    val record = lines.getOrNull(targetIndex) ?: return text
    val toggled = toggleEditorTaskLine(record.rawLine) ?: return text
    return SourceDocument.from(text).replaceLine(targetIndex, toggled)
}

fun toggleTaskCheck(text: String, actionRef: TaskActionRef): String {
    val record = SourceDocument.splitLines(text).getOrNull(actionRef.lineIndex) ?: return text
    if (record.rawLine != actionRef.rawLine || record.separator != actionRef.lineSeparator) return text
    val toggled = toggleEditorTaskLine(record.rawLine) ?: return text
    return SourceDocument.from(text).replaceLine(actionRef.lineIndex, toggled)
}

private fun toggleEditorTaskLine(line: String): String? = when {
    line.trim().startsWith("- [ ]") -> line.replaceFirst("- [ ]", "- [x]")
    line.trim().startsWith("- [x]") || line.trim().startsWith("- [X]") ->
        line.replaceFirst(TOGGLE_CHECK_RE, "- [ ]")
    else -> null
}
