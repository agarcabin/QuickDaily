package com.quickdaily

import com.quickdaily.util.ContentUtil
import com.quickdaily.util.DateUtil
import com.quickdaily.util.DiaryAppendUtil

internal object SharedDiaryAppendPolicy {
    fun formatSharedTextLine(
        text: String,
        timestampFormat: String,
        nowTime: () -> String = DateUtil::nowTimeStr,
        nowTimeSeconds: () -> String = DateUtil::nowTimeSecondsStr,
        nowDateTime: () -> String = DateUtil::nowDateTimeChineseStr,
    ): String = when (timestampFormat) {
        "none" -> text
        "time_only" -> "${nowTime()} $text"
        "time_only_seconds" -> "${nowTimeSeconds()} $text"
        "list" -> "- $text"
        "ordered" -> "1. $text"
        "list_time" -> "- ${nowTime()} $text"
        "list_time_seconds" -> "- ${nowTimeSeconds()} $text"
        "date_time" -> "${nowDateTime()} $text"
        "list_date_time" -> "- ${nowDateTime()} $text"
        else -> text
    }

    fun buildAppendedContent(
        existing: String,
        templateContent: String?,
        lines: List<String>,
        anchor: String,
        addAnchorIfMissing: Boolean,
        timestampOrder: String,
    ): String {
        val initialParsed = ContentUtil.parseFrontmatter(existing)
        val effectiveExisting = if (
            (existing.isEmpty() || (initialParsed.hasFrontmatter && initialParsed.body.isBlank())) &&
            !templateContent.isNullOrEmpty()
        ) {
            templateContent
        } else {
            existing
        }
        val parsed = ContentUtil.parseFrontmatter(effectiveExisting)
        var body = if (parsed.hasFrontmatter) parsed.body else effectiveExisting
        val trimmedAnchor = anchor.trim()
        if (trimmedAnchor.isNotEmpty() && !body.contains(trimmedAnchor) && addAnchorIfMissing) {
            body = if (body.isEmpty() || body.endsWith('\n')) {
                "$body$trimmedAnchor\n"
            } else {
                "$body\n$trimmedAnchor\n"
            }
        }
        val newBody = if (timestampOrder == "below") {
            DiaryAppendUtil.appendAtAnchorSectionEnd(body, trimmedAnchor, lines)
        } else if (trimmedAnchor.isNotEmpty() && body.contains(trimmedAnchor)) {
            val index = body.indexOf(trimmedAnchor) + trimmedAnchor.length
            body.substring(0, index) + "\n" + lines.joinToString("\n") + body.substring(index)
        } else if (body.isEmpty()) {
            lines.joinToString("\n") + "\n"
        } else if (body.endsWith('\n')) {
            body + lines.joinToString("\n") + "\n"
        } else {
            body + "\n" + lines.joinToString("\n") + "\n"
        }
        return if (parsed.hasFrontmatter) {
            ContentUtil.reconstructWithFrontmatter(parsed.frontmatter, newBody)
        } else {
            newBody
        }
    }
}
