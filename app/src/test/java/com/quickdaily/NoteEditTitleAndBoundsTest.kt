package com.quickdaily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class NoteEditTitleAndBoundsTest {

    @Test
    fun fullScreenTitleUsesLocalizedSuffixWithoutTemplateLiteralLeak() {
        val zh = NoteEditTitlePolicy.formatTitle(
            baseTitle = "今日日记",
            fullScreen = true,
            quickCaptureSuffix = "速录",
            fallbackTitle = "速记",
        )
        assertEquals("今日日记 速录", zh)
        assertFalse(zh.contains("\${"))

        val en = NoteEditTitlePolicy.formatTitle(
            baseTitle = "Today's Note",
            fullScreen = true,
            quickCaptureSuffix = "Quick Capture",
            fallbackTitle = "Quick Note",
        )
        assertEquals("Today's Note Quick Capture", en)
        assertFalse(en.contains("\${"))

        val deduped = NoteEditTitlePolicy.formatTitle(
            baseTitle = "Today's Note Quick Capture",
            fullScreen = true,
            quickCaptureSuffix = "Quick Capture",
            fallbackTitle = "Quick Note",
        )
        assertEquals("Today's Note Quick Capture", deduped)

        val floating = NoteEditTitlePolicy.formatTitle(
            baseTitle = "Today's Note Quick Capture",
            fullScreen = false,
            quickCaptureSuffix = "Quick Capture",
            fallbackTitle = "Quick Note",
        )
        assertEquals("Today's Note", floating)
    }

    @Test
    fun removeAtSafeHandlesOutOfBoundsWithoutThrowing() {
        val items = mutableListOf("a", "b")
        assertNull(items.removeAtSafe(-1))
        assertNull(items.removeAtSafe(2))
        assertEquals("b", items.removeAtSafe(1))
        assertEquals(listOf("a"), items)
    }
}
