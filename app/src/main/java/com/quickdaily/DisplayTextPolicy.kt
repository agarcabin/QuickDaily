package com.quickdaily

import com.quickdaily.util.ContentUtil

/** A style range in the final, user-visible text. Offsets are UTF-16 offsets. */
internal data class DisplayStyleRange(
    val start: Int,
    val end: Int,
    val kind: DisplayStyleKind,
)

internal enum class DisplayStyleKind {
    BOLD,
    ITALIC,
    STRIKETHROUGH,
    CODE,
    LINK,
    WIKILINK,
}

/** Text after the current surface's Markdown transformations, before platform spans. */
internal data class DisplayText(
    val text: String,
    val styles: List<DisplayStyleRange> = emptyList(),
)

internal data class DisplayRange(
    val start: Int,
    val end: Int,
)

internal data class SourceDisplaySegment(
    val rawStart: Int,
    val rawEnd: Int,
    val displayStart: Int,
    val displayEnd: Int,
)

internal data class SourceDisplayMap(
    val segments: List<SourceDisplaySegment>,
) {
    fun mapRawRange(rawStart: Int, rawEnd: Int): List<DisplayRange> {
        if (rawStart >= rawEnd || segments.isEmpty()) return emptyList()
        val result = mutableListOf<DisplayRange>()
        for (segment in segments) {
            val overlapStart = maxOf(rawStart, segment.rawStart)
            val overlapEnd = minOf(rawEnd, segment.rawEnd)
            if (overlapStart >= overlapEnd) continue
            val rawLength = segment.rawEnd - segment.rawStart
            val displayLength = segment.displayEnd - segment.displayStart
            if (displayLength <= 0) continue
            if (rawLength == displayLength) {
                val mappedStart = segment.displayStart + (overlapStart - segment.rawStart)
                val mappedEnd = segment.displayStart + (overlapEnd - segment.rawStart)
                if (mappedStart < mappedEnd) {
                    result += DisplayRange(mappedStart, mappedEnd)
                }
            } else if (overlapStart <= segment.rawStart && overlapEnd >= segment.rawEnd) {
                result += DisplayRange(segment.displayStart, segment.displayEnd)
            }
        }
        return result
    }

    fun shiftedDisplay(offset: Int): SourceDisplayMap =
        if (offset == 0) {
            this
        } else {
            SourceDisplayMap(
                segments.map { segment ->
                    segment.copy(
                        displayStart = segment.displayStart + offset,
                        displayEnd = segment.displayEnd + offset,
                    )
                },
            )
        }

    companion object {
        fun literal(rawOffset: Int, displayOffset: Int, length: Int): SourceDisplayMap =
            if (length <= 0) {
                SourceDisplayMap(emptyList())
            } else {
                SourceDisplayMap(
                    listOf(
                        SourceDisplaySegment(
                            rawStart = rawOffset,
                            rawEnd = rawOffset + length,
                            displayStart = displayOffset,
                            displayEnd = displayOffset + length,
                        ),
                    ),
                )
            }
    }
}

internal data class MappedDisplayText(
    val display: DisplayText,
    val sourceMap: SourceDisplayMap,
)

/** A display item in a matching flow. Newlines between items are synthetic and never owned. */
internal data class HiddenFlowItem(
    val display: DisplayText,
    /** The source line before Markdown parsing, when this item came from a document. */
    val sourceText: String? = null,
    val sourceInlineOffset: Int = 0,
    val sourceMap: SourceDisplayMap? = null,
    val joinsPrevious: Boolean = true,
    val barrierBefore: Boolean = false,
    val barrierAfter: Boolean = false,
)

data class TaskActionRef(
    /** Zero-based line index in the source text supplied to the renderer. */
    val lineIndex: Int,
    val rawLine: String,
    val lineSeparator: String,
)

internal data class SourceLineRecord(
    val index: Int,
    val rawLine: String,
    val separator: String,
)

/** Keeps raw line separators while still offering canonical LF text for matching. */
internal class SourceDocument private constructor(
    val source: String,
    val lines: List<SourceLineRecord>,
    val bodyStartLine: Int,
    val hasFrontmatter: Boolean,
) {
    fun bodyTextPreservingSeparators(): String =
        lines.drop(bodyStartLine.coerceIn(0, lines.size))
            .joinToString(separator = "") { it.rawLine + it.separator }

    fun replaceLine(lineIndex: Int, replacement: String): String {
        if (lineIndex !in lines.indices) return source
        return buildString(source.length + replacement.length - lines[lineIndex].rawLine.length) {
            lines.forEach { line ->
                append(if (line.index == lineIndex) replacement else line.rawLine)
                append(line.separator)
            }
        }
    }

    companion object {
        fun from(source: String): SourceDocument {
            val canonical = ContentUtil.canonicalizeLineEndings(source)
            val parsed = ContentUtil.parseFrontmatter(source)
            val bodyStartOffset = if (parsed.hasFrontmatter) {
                (canonical.length - parsed.body.length).coerceIn(0, canonical.length)
            } else {
                0
            }
            val prefix = canonical.substring(0, bodyStartOffset)
            val bodyStartLine = if (prefix.isEmpty()) {
                0
            } else {
                prefix.count { it == '\n' } + if (prefix.last() == '\n') 0 else 1
            }
            return SourceDocument(
                source = source,
                lines = splitLines(source),
                bodyStartLine = bodyStartLine,
                hasFrontmatter = parsed.hasFrontmatter,
            )
        }

        fun splitLines(source: String): List<SourceLineRecord> {
            val result = mutableListOf<SourceLineRecord>()
            var lineStart = 0
            var index = 0
            var lineIndex = 0
            while (index < source.length) {
                val separatorLength = when (source[index]) {
                    '\r' -> if (index + 1 < source.length && source[index + 1] == '\n') 2 else 1
                    '\n' -> 1
                    else -> 0
                }
                if (separatorLength == 0) {
                    index++
                    continue
                }
                val separator = source.substring(index, index + separatorLength)
                result += SourceLineRecord(
                    index = lineIndex++,
                    rawLine = source.substring(lineStart, index),
                    separator = separator,
                )
                index += separatorLength
                lineStart = index
            }
            result += SourceLineRecord(
                index = lineIndex,
                rawLine = source.substring(lineStart),
                separator = "",
            )
            return result
        }
    }
}

internal enum class InlineSurface {
    EDITOR,
    WIDGET,
}

internal data class WikilinkDisplayToken(
    val endExclusive: Int,
    val displayText: String,
    val valid: Boolean,
    val aliasRawStart: Int = -1,
    val aliasRawEnd: Int = -1,
)

internal object WikilinkDisplayPolicy {
    fun tokenAt(text: String, start: Int): WikilinkDisplayToken? {
        if (!text.startsWith("[[", start)) return null
        if (start > 0 && text[start - 1] == '!') return null
        val close = text.indexOf("]]", start + 2)
        if (close < 0) return null
        val body = text.substring(start + 2, close)
        val pipe = body.indexOf('|')
        val page = if (pipe < 0) body else body.substring(0, pipe)
        val alias = pipe.takeIf { it >= 0 }?.let { body.substring(it + 1) }
        val valid = page.isNotBlank() && (alias == null || alias.isNotBlank())
        val raw = text.substring(start, close + 2)
        val display = if (valid && alias != null) "[[$alias]]" else raw
        val aliasRawStart = if (valid && alias != null) start + 2 + pipe + 1 else -1
        val aliasRawEnd = if (valid && alias != null) close else -1
        return WikilinkDisplayToken(
            endExclusive = close + 2,
            displayText = display,
            valid = valid,
            aliasRawStart = aliasRawStart,
            aliasRawEnd = aliasRawEnd,
        )
    }
}

internal object InlineDisplayPolicy {
    fun render(raw: String, surface: InlineSurface): DisplayText =
        renderMapped(raw, surface).display

    fun renderMapped(
        raw: String,
        surface: InlineSurface,
        rawOffset: Int = 0,
        displayOffset: Int = 0,
    ): MappedDisplayText {
        val builder = DisplayTextBuilder(displayOffset)
        appendRange(raw, surface, rawOffset, builder)
        return builder.buildMapped()
    }

    fun findInlineSourceOffset(sourceText: String?, inlineText: String): Int {
        if (sourceText.isNullOrEmpty() || inlineText.isEmpty()) return 0
        val trimmedSource = sourceText.trimEnd(' ', '\t')
        if (trimmedSource.endsWith(inlineText)) {
            return trimmedSource.length - inlineText.length
        }
        val index = sourceText.indexOf(inlineText)
        return if (index >= 0) index else 0
    }

    private fun appendRange(
        raw: String,
        surface: InlineSurface,
        baseRawOffset: Int,
        output: DisplayTextBuilder,
    ) {
        var index = 0
        while (index < raw.length) {
            when {
                surface == InlineSurface.WIDGET && raw[index] == '`' -> {
                    val end = raw.indexOf('`', index + 1)
                    if (end > index + 1) {
                        output.append(
                            raw.substring(index + 1, end),
                            DisplayStyleKind.CODE,
                            rawStart = baseRawOffset + index + 1,
                            rawEnd = baseRawOffset + end,
                        )
                        index = end + 1
                    } else {
                        output.append(
                            raw[index].toString(),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + index + 1,
                        )
                        index++
                    }
                }
                raw.startsWith("![[", index) -> {
                    val end = raw.indexOf("]]", index + 3)
                    if (end >= 0) {
                        output.append(
                            raw.substring(index, end + 2),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + end + 2,
                        )
                        index = end + 2
                    } else {
                        output.append(
                            raw[index].toString(),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + index + 1,
                        )
                        index++
                    }
                }
                raw.startsWith("[[", index) -> {
                    val token = WikilinkDisplayPolicy.tokenAt(raw, index)
                    if (token != null) {
                        if (token.aliasRawStart >= 0 && token.aliasRawEnd >= token.aliasRawStart) {
                            val tokenStyleStart = output.length
                            output.append(
                                "[[",
                                rawStart = baseRawOffset + index,
                                rawEnd = baseRawOffset + index + 2,
                            )
                            output.append(
                                raw.substring(token.aliasRawStart, token.aliasRawEnd),
                                rawStart = baseRawOffset + token.aliasRawStart,
                                rawEnd = baseRawOffset + token.aliasRawEnd,
                            )
                            output.append(
                                "]]",
                                rawStart = baseRawOffset + token.endExclusive - 2,
                                rawEnd = baseRawOffset + token.endExclusive,
                            )
                            if (token.valid) {
                                output.addStyle(tokenStyleStart, output.length, DisplayStyleKind.WIKILINK)
                            }
                        } else {
                            output.append(
                                token.displayText,
                                if (token.valid) DisplayStyleKind.WIKILINK else null,
                                rawStart = baseRawOffset + index,
                                rawEnd = baseRawOffset + token.endExclusive,
                            )
                        }
                        index = token.endExclusive
                    } else {
                        output.append(
                            raw[index].toString(),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + index + 1,
                        )
                        index++
                    }
                }
                raw.startsWith("**", index) -> {
                    index = appendDelimited(raw, index, "**", surface, DisplayStyleKind.BOLD, baseRawOffset, output)
                }
                surface == InlineSurface.WIDGET && raw.startsWith("__", index) -> {
                    index = appendDelimited(raw, index, "__", surface, DisplayStyleKind.BOLD, baseRawOffset, output)
                }
                raw.startsWith("~~", index) -> {
                    index = appendDelimited(raw, index, "~~", surface, DisplayStyleKind.STRIKETHROUGH, baseRawOffset, output)
                }
                raw[index] == '[' -> {
                    val link = ordinaryLinkAt(raw, index)
                    if (link != null) {
                        output.append(
                            link.label,
                            DisplayStyleKind.LINK,
                            rawStart = baseRawOffset + index + 1,
                            rawEnd = baseRawOffset + index + 1 + link.label.length,
                        )
                        index = link.endExclusive
                    } else {
                        output.append(
                            raw[index].toString(),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + index + 1,
                        )
                        index++
                    }
                }
                (raw[index] == '*' && !raw.startsWith("**", index)) || raw[index] == '_' -> {
                    val marker = raw[index].toString()
                    val end = raw.indexOf(marker, index + 1)
                    if (end > index + 1) {
                        val styleStart = output.length
                        appendRange(
                            raw.substring(index + 1, end),
                            surface,
                            baseRawOffset + index + 1,
                            output,
                        )
                        output.addStyle(styleStart, output.length, DisplayStyleKind.ITALIC)
                        index = end + 1
                    } else {
                        output.append(
                            raw[index].toString(),
                            rawStart = baseRawOffset + index,
                            rawEnd = baseRawOffset + index + 1,
                        )
                        index++
                    }
                }
                else -> {
                    output.append(
                        raw[index].toString(),
                        rawStart = baseRawOffset + index,
                        rawEnd = baseRawOffset + index + 1,
                    )
                    index++
                }
            }
        }
    }

    private fun appendDelimited(
        raw: String,
        start: Int,
        marker: String,
        surface: InlineSurface,
        style: DisplayStyleKind,
        baseRawOffset: Int,
        output: DisplayTextBuilder,
    ): Int {
        val end = raw.indexOf(marker, start + marker.length)
        if (end > start + marker.length) {
            val styleStart = output.length
            appendRange(
                raw.substring(start + marker.length, end),
                surface,
                baseRawOffset + start + marker.length,
                output,
            )
            output.addStyle(styleStart, output.length, style)
            return end + marker.length
        }
        output.append(
            raw[start].toString(),
            rawStart = baseRawOffset + start,
            rawEnd = baseRawOffset + start + 1,
        )
        return start + 1
    }

    private data class OrdinaryLink(
        val label: String,
        val endExclusive: Int,
    )

    private fun ordinaryLinkAt(raw: String, start: Int): OrdinaryLink? {
        val closeBracket = raw.indexOf("](", start + 1)
        if (closeBracket <= start) return null
        val closeParen = raw.indexOf(')', closeBracket + 2)
        if (closeParen <= closeBracket) return null
        return OrdinaryLink(
            label = raw.substring(start + 1, closeBracket),
            endExclusive = closeParen + 1,
        )
    }
}

private class DisplayTextBuilder(
    private val displayOffset: Int = 0,
) {
    private val text = StringBuilder()
    private val styles = mutableListOf<DisplayStyleRange>()
    private val segments = mutableListOf<SourceDisplaySegment>()

    val length: Int
        get() = text.length

    fun append(
        value: String,
        style: DisplayStyleKind? = null,
        rawStart: Int = -1,
        rawEnd: Int = -1,
    ) {
        val start = text.length
        text.append(value)
        if (style != null && value.isNotEmpty()) {
            styles += DisplayStyleRange(start, text.length, style)
        }
        if (rawStart >= 0 && rawEnd > rawStart && value.isNotEmpty()) {
            val mappedStart = displayOffset + start
            val mappedEnd = displayOffset + text.length
            val prev = segments.lastOrNull()
            if (
                prev != null &&
                prev.rawEnd == rawStart &&
                prev.displayEnd == mappedStart &&
                (prev.rawEnd - prev.rawStart == prev.displayEnd - prev.displayStart) &&
                (rawEnd - rawStart == mappedEnd - mappedStart)
            ) {
                segments[segments.lastIndex] = prev.copy(rawEnd = rawEnd, displayEnd = mappedEnd)
            } else {
                segments += SourceDisplaySegment(rawStart, rawEnd, mappedStart, mappedEnd)
            }
        }
    }

    fun addStyle(start: Int, end: Int, style: DisplayStyleKind) {
        if (end > start) {
            styles += DisplayStyleRange(start, end, style)
        }
    }

    fun buildMapped(): MappedDisplayText = MappedDisplayText(
        display = DisplayText(text.toString(), styles.toList()),
        sourceMap = SourceDisplayMap(segments.toList()),
    )
}

internal data class HiddenApplyResult(
    val rangesByItem: List<List<DisplayRange>>,
    val hiddenEmptyItems: List<Boolean>,
)

internal object HiddenTextPolicy {
    fun normalizeRules(values: List<String>): List<String> = values
        .map { ContentUtil.canonicalizeLineEndings(it).removePrefix("\uFEFF") }
        .filter(String::isNotBlank)

    fun ranges(text: String, rules: List<String>): List<DisplayRange> {
        val normalizedRules = normalizeRules(rules)
        if (normalizedRules.isEmpty() || text.isEmpty()) return emptyList()
        val canonical = StringBuilder(text.length)
        val startOffsets = IntArray(text.length)
        val endOffsets = IntArray(text.length)
        var canonicalLength = 0
        var index = 0
        while (index < text.length) {
            if (text[index] == '\r') {
                val sepLen = if (index + 1 < text.length && text[index + 1] == '\n') 2 else 1
                canonical.append('\n')
                startOffsets[canonicalLength] = index
                endOffsets[canonicalLength] = index + sepLen
                canonicalLength++
                index += sepLen
            } else {
                canonical.append(text[index])
                startOffsets[canonicalLength] = index
                endOffsets[canonicalLength] = index + 1
                canonicalLength++
                index++
            }
        }
        val canonicalText = canonical.toString()
        val result = mutableListOf<DisplayRange>()
        normalizedRules.forEach { rule ->
            ruleVariants(rule).forEach { candidate ->
                var start = 0
                while (start <= canonicalText.length - candidate.length) {
                    val match = canonicalText.indexOf(candidate, start)
                    if (match < 0) break
                    val matchEnd = match + candidate.length - 1
                    result += DisplayRange(startOffsets[match], endOffsets[matchEnd])
                    start = match + 1
                }
            }
        }
        return mergeRanges(result)
    }

    fun apply(flow: List<HiddenFlowItem>, rules: List<String>): List<List<DisplayRange>> =
        applyDetailed(flow, rules).rangesByItem

    fun applyDetailed(flow: List<HiddenFlowItem>, rules: List<String>): HiddenApplyResult {
        val normalizedRules = normalizeRules(rules)
        if (normalizedRules.isEmpty()) {
            return HiddenApplyResult(
                rangesByItem = List(flow.size) { emptyList() },
                hiddenEmptyItems = List(flow.size) { false },
            )
        }
        val rangesByItem = List(flow.size) { mutableListOf<DisplayRange>() }
        val hiddenEmptyItems = BooleanArray(flow.size)
        val group = mutableListOf<Pair<Int, HiddenFlowItem>>()

        fun markEmptyItemsBetween(
            groupItems: List<Pair<Int, HiddenFlowItem>>,
            minItemIndex: Int,
            maxItemIndex: Int,
        ) {
            if (minItemIndex >= maxItemIndex) return
            groupItems.forEach { (itemIndex, item) ->
                if (itemIndex in (minItemIndex + 1) until maxItemIndex && item.display.text.isEmpty()) {
                    hiddenEmptyItems[itemIndex] = true
                }
            }
        }

        fun buildVirtual(
            trimEndPerLine: Boolean,
            sourceSelector: (HiddenFlowItem) -> String?,
        ): Pair<String, List<Owner?>> {
            val builder = StringBuilder()
            val owners = mutableListOf<Owner?>()
            group.forEachIndexed { position, (itemIndex, item) ->
                if (position > 0 && item.joinsPrevious) {
                    builder.append('\n')
                    owners += null
                }
                val rawValue = sourceSelector(item) ?: return@forEachIndexed
                val startOffset = if (position == 0 && rawValue.startsWith("\uFEFF")) 1 else 0
                var endOffset = rawValue.length
                if (trimEndPerLine) {
                    while (endOffset > startOffset && (rawValue[endOffset - 1] == ' ' || rawValue[endOffset - 1] == '\t')) {
                        endOffset--
                    }
                }
                for (offset in startOffset until endOffset) {
                    builder.append(rawValue[offset])
                    owners += Owner(itemIndex, offset)
                }
            }
            return builder.toString() to owners
        }

        fun matchDisplayVirtual(
            virtual: String,
            owners: List<Owner?>,
            candidates: List<String>,
            expandTrailingWhitespace: Boolean,
        ) {
            candidates.forEach { candidate ->
                if (candidate.isEmpty()) return@forEach
                var start = 0
                while (start <= virtual.length - candidate.length) {
                    val match = virtual.indexOf(candidate, start)
                    if (match < 0) break
                    var minItem = Int.MAX_VALUE
                    var maxItem = Int.MIN_VALUE
                    val matchedByItem = mutableMapOf<Int, IntRange>()
                    for (position in match until match + candidate.length) {
                        owners.getOrNull(position)?.let { owner ->
                            rangesByItem[owner.itemIndex] += DisplayRange(owner.offset, owner.offset + 1)
                            if (owner.itemIndex < minItem) minItem = owner.itemIndex
                            if (owner.itemIndex > maxItem) maxItem = owner.itemIndex
                            val existing = matchedByItem[owner.itemIndex]
                            matchedByItem[owner.itemIndex] = if (existing == null) {
                                owner.offset..owner.offset
                            } else {
                                minOf(existing.first, owner.offset)..maxOf(existing.last, owner.offset)
                            }
                        }
                    }
                    if (expandTrailingWhitespace) {
                        matchedByItem.forEach { (itemIndex, covered) ->
                            val text = group.firstOrNull { it.first == itemIndex }?.second?.display?.text ?: return@forEach
                            val trimmedLen = text.trimEnd(' ', '\t').length
                            val startTrim = if (text.startsWith("\uFEFF")) 1 else 0
                            if (covered.first <= startTrim && covered.last + 1 >= trimmedLen && text.length > trimmedLen) {
                                rangesByItem[itemIndex] += DisplayRange(0, text.length)
                            }
                        }
                    }
                    if (minItem <= maxItem) {
                        markEmptyItemsBetween(group, minItem, maxItem)
                    }
                    start = match + 1
                }
            }
        }

        fun matchRawVirtual(
            rawVirtual: String,
            rawOwners: List<Owner?>,
            candidates: List<String>,
        ) {
            candidates.forEach { candidate ->
                if (candidate.isEmpty()) return@forEach
                var start = 0
                while (start <= rawVirtual.length - candidate.length) {
                    val match = rawVirtual.indexOf(candidate, start)
                    if (match < 0) break
                    val matchedByItem = mutableMapOf<Int, IntRange>()
                    var minItem = Int.MAX_VALUE
                    var maxItem = Int.MIN_VALUE
                    for (position in match until match + candidate.length) {
                        rawOwners.getOrNull(position)?.let { owner ->
                            val existing = matchedByItem[owner.itemIndex]
                            matchedByItem[owner.itemIndex] = if (existing == null) {
                                owner.offset..owner.offset
                            } else {
                                minOf(existing.first, owner.offset)..maxOf(existing.last, owner.offset)
                            }
                            if (owner.itemIndex < minItem) minItem = owner.itemIndex
                            if (owner.itemIndex > maxItem) maxItem = owner.itemIndex
                        }
                    }
                    matchedByItem.forEach { (itemIndex, covered) ->
                        val item = group.firstOrNull { it.first == itemIndex }?.second ?: return@forEach
                        val raw = item.sourceText ?: return@forEach
                        val displayLength = item.display.text.length
                        val rawStartTrim = if (raw.startsWith("\uFEFF")) 1 else 0
                        val rawTrimEnd = raw.trimEnd(' ', '\t').length
                        val coveredStart = covered.first
                        val coveredEnd = covered.last + 1

                        if (rawTrimEnd <= rawStartTrim) {
                            hiddenEmptyItems[itemIndex] = true
                            return@forEach
                        }

                        val contentStart = maxOf(rawStartTrim, item.sourceInlineOffset.coerceIn(0, raw.length))
                        val leadingUncoveredIsBlank = coveredStart <= contentStart ||
                            raw.substring(contentStart, coveredStart).all { it == ' ' || it == '\t' }
                        val coversWholeLine = leadingUncoveredIsBlank && coveredEnd >= rawTrimEnd

                        if (coversWholeLine) {
                            if (displayLength > 0) {
                                rangesByItem[itemIndex] += DisplayRange(0, displayLength)
                            } else {
                                hiddenEmptyItems[itemIndex] = true
                            }
                        } else if (displayLength > 0) {
                            val mapped = item.sourceMap?.mapRawRange(coveredStart, coveredEnd)
                                ?: if (raw == item.display.text) {
                                    listOf(
                                        DisplayRange(
                                            coveredStart.coerceIn(0, displayLength),
                                            coveredEnd.coerceIn(0, displayLength),
                                        ),
                                    )
                                } else {
                                    emptyList()
                                }
                            rangesByItem[itemIndex] += mapped.filter { it.start < it.end }
                        }
                    }
                    if (minItem < maxItem) {
                        markEmptyItemsBetween(group, minItem, maxItem)
                    }
                    start = match + 1
                }
            }
        }

        fun flush() {
            if (group.isEmpty()) return
            val exactCandidates = normalizedRules.flatMap(::ruleVariants).distinct()
            val trimmedEndCandidates = exactCandidates.map(::trimEndPerLine).filter(String::isNotBlank).distinct()

            val (virtual, owners) = buildVirtual(trimEndPerLine = false) { it.display.text }
            matchDisplayVirtual(virtual, owners, exactCandidates, expandTrailingWhitespace = false)

            val (trimmedVirtual, trimmedOwners) = buildVirtual(trimEndPerLine = true) { it.display.text }
            matchDisplayVirtual(trimmedVirtual, trimmedOwners, trimmedEndCandidates, expandTrailingWhitespace = true)

            // A rule is normally matched against the final visible text. When a user
            // pastes Markdown source into the setting, however, parsing may remove
            // syntax such as a heading marker or line indentation before display.
            // Match the original source as a fallback and hide the corresponding
            // display items without ever replacing the source text.
            val (rawVirtual, rawOwners) = buildVirtual(trimEndPerLine = false) { it.sourceText }
            matchRawVirtual(rawVirtual, rawOwners, exactCandidates)

            val (trimmedRawVirtual, trimmedRawOwners) = buildVirtual(trimEndPerLine = true) { it.sourceText }
            matchRawVirtual(trimmedRawVirtual, trimmedRawOwners, trimmedEndCandidates)

            group.clear()
        }

        flow.forEachIndexed { index, item ->
            val previous = group.lastOrNull()?.second
            if (group.isNotEmpty() &&
                (!item.joinsPrevious || item.barrierBefore || previous?.barrierAfter == true)
            ) {
                flush()
            }
            group += index to item
        }
        flush()

        return HiddenApplyResult(
            rangesByItem = rangesByItem.map { mergeRanges(it) },
            hiddenEmptyItems = hiddenEmptyItems.toList(),
        )
    }

    /**
     * Keeps one blank line for a consecutive fully hidden run and removes the
     * remaining rows at the layout layer. Partial matches must keep their row.
     */
    fun collapseExtraRows(
        flow: List<HiddenFlowItem>,
        rangesByItem: List<List<DisplayRange>>,
        hiddenEmptyItems: List<Boolean> = emptyList(),
    ): List<Boolean> {
        var hiddenRun = false
        return flow.indices.map { index ->
            val item = flow[index]
            if (index > 0 &&
                (!item.joinsPrevious || item.barrierBefore || flow[index - 1].barrierAfter)
            ) {
                hiddenRun = false
            }
            val fullyHidden = isFullyHidden(item.display, rangesByItem.getOrNull(index).orEmpty()) ||
                hiddenEmptyItems.getOrElse(index) { false }
            val collapse = fullyHidden && hiddenRun
            hiddenRun = fullyHidden && !item.barrierAfter
            collapse
        }
    }

    fun isFullyHidden(display: DisplayText, ranges: List<DisplayRange>): Boolean {
        if (display.text.isEmpty()) return false
        var coveredUntil = 0
        ranges.sortedBy { it.start }.forEach { range ->
            if (range.start > coveredUntil) return false
            coveredUntil = maxOf(coveredUntil, range.end)
        }
        return coveredUntil >= display.text.length
    }

    /**
     * Strips hidden character ranges from rendered display text while remapping
     * inline style ranges cleanly. The original source document is never altered.
     */
    fun stripHiddenRanges(display: DisplayText, hiddenRanges: List<DisplayRange>): DisplayText {
        val merged = mergeRanges(hiddenRanges)
            .map { DisplayRange(it.start.coerceIn(0, display.text.length), it.end.coerceIn(0, display.text.length)) }
            .filter { it.start < it.end }
        if (merged.isEmpty() || display.text.isEmpty()) return display

        val text = display.text
        val visibleOffsetAt = buildVisibleOffsetMap(text.length, merged)
        val out = StringBuilder(text.length)
        var rangeIdx = 0
        for (i in text.indices) {
            while (rangeIdx < merged.size && i >= merged[rangeIdx].end) {
                rangeIdx++
            }
            val insideHidden = rangeIdx < merged.size && i >= merged[rangeIdx].start && i < merged[rangeIdx].end
            if (!insideHidden) {
                out.append(text[i])
            }
        }
        val remappedStyles = display.styles.mapNotNull { style ->
            val clampedStart = style.start.coerceIn(0, text.length)
            val clampedEnd = style.end.coerceIn(clampedStart, text.length)
            val newStart = visibleOffsetAt[clampedStart]
            val newEnd = visibleOffsetAt[clampedEnd]
            if (newStart < newEnd) {
                style.copy(start = newStart, end = newEnd)
            } else {
                null
            }
        }
        return DisplayText(out.toString(), remappedStyles)
    }

    fun remapTagRanges(
        tagRanges: List<TagHighlightRange>,
        originalLength: Int,
        hiddenRanges: List<DisplayRange>,
    ): List<TagHighlightRange> {
        if (tagRanges.isEmpty()) return emptyList()
        val merged = mergeRanges(hiddenRanges)
            .map { DisplayRange(it.start.coerceIn(0, originalLength), it.end.coerceIn(0, originalLength)) }
            .filter { it.start < it.end }
        if (merged.isEmpty()) return tagRanges
        val visibleOffsetAt = buildVisibleOffsetMap(originalLength, merged)
        return tagRanges.mapNotNull { range ->
            val clampedStart = range.start.coerceIn(0, originalLength)
            val clampedEnd = range.end.coerceIn(clampedStart, originalLength)
            if (clampedStart >= originalLength) return@mapNotNull null
            // Keep tag highlight only if the leading '#' survived and at least one tag char remains.
            val hashSurvived = visibleOffsetAt[clampedStart + 1] > visibleOffsetAt[clampedStart]
            val newStart = visibleOffsetAt[clampedStart]
            val newEnd = visibleOffsetAt[clampedEnd]
            if (hashSurvived && newEnd - newStart >= 2) {
                TagHighlightRange(newStart, newEnd)
            } else {
                null
            }
        }
    }

    private fun buildVisibleOffsetMap(length: Int, mergedHidden: List<DisplayRange>): IntArray {
        val map = IntArray(length + 1)
        var outLen = 0
        var rangeIdx = 0
        for (i in 0 until length) {
            map[i] = outLen
            while (rangeIdx < mergedHidden.size && i >= mergedHidden[rangeIdx].end) {
                rangeIdx++
            }
            val insideHidden = rangeIdx < mergedHidden.size &&
                i >= mergedHidden[rangeIdx].start &&
                i < mergedHidden[rangeIdx].end
            if (!insideHidden) {
                outLen++
            }
        }
        map[length] = outLen
        return map
    }

    private fun ruleVariants(rule: String): List<String> {
        val trimmed = trimOuterEmptyLines(rule)
        return if (trimmed.isNotBlank() && trimmed != rule) {
            listOf(rule, trimmed)
        } else {
            listOf(rule)
        }
    }

    private fun trimOuterEmptyLines(rule: String): String {
        if (!rule.contains('\n')) return rule
        val lines = rule.split('\n')
        var first = 0
        var last = lines.lastIndex
        while (first <= last && lines[first].isBlank()) first++
        while (last >= first && lines[last].isBlank()) last--
        if (first > last) return rule
        return lines.subList(first, last + 1).joinToString("\n")
    }

    private fun trimEndPerLine(rule: String): String =
        rule.split('\n').joinToString("\n") { it.trimEnd(' ', '\t') }

    private data class Owner(
        val itemIndex: Int,
        val offset: Int,
    )

    private fun mergeRanges(ranges: List<DisplayRange>): List<DisplayRange> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges
            .filter { it.start < it.end }
            .sortedWith(compareBy<DisplayRange> { it.start }.thenBy { it.end })
        if (sorted.isEmpty()) return emptyList()
        val merged = mutableListOf<DisplayRange>()
        sorted.forEach { current ->
            val previous = merged.lastOrNull()
            if (previous == null || current.start > previous.end) {
                merged += current
            } else if (current.end > previous.end) {
                merged[merged.lastIndex] = previous.copy(end = current.end)
            }
        }
        return merged
    }
}
