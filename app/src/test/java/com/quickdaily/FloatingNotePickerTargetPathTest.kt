package com.quickdaily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class FloatingNotePickerTargetPathTest {

    @Test
    fun customTargetPathResolvesSubfolderAttachmentAndRelativeLinkAgainstTargetNote() {
        val rules = ObsidianRules(
            diaryFolder = "Daily",
            dateFormat = "YYYY-MM-DD",
            attachmentFolder = "./assets",
            markdownLinks = true,
            linkPathFormat = "relative",
        )

        val result = EditorMediaUtil.buildTargetMediaLink(
            vaultPath = "/vault",
            targetPath = "/vault/Projects/Roadmap.md",
            rules = rules,
            todayDate = "2026-12-10",
            fileName = "shot.jpg",
        )

        assertNotNull(result)
        assertEquals("Projects/assets/shot.jpg", result!!.first)
        assertEquals("![shot](assets/shot.jpg)", result.second)
    }

    @Test
    fun defaultTargetPathUsesTodaysDiaryDirectory() {
        val rules = ObsidianRules(
            diaryFolder = "Daily",
            dateFormat = "YYYY-MM-DD",
            attachmentFolder = "./assets",
            markdownLinks = true,
            linkPathFormat = "relative",
        )

        val result = EditorMediaUtil.buildTargetMediaLink(
            vaultPath = "/vault",
            targetPath = null,
            rules = rules,
            todayDate = "2026-12-10",
            fileName = "shot.jpg",
        )

        assertNotNull(result)
        assertEquals("Daily/assets/shot.jpg", result!!.first)
        assertEquals("![shot](assets/shot.jpg)", result.second)
    }
}
