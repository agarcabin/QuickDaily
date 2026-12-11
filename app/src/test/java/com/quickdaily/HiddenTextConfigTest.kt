package com.quickdaily

import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenTextConfigTest {
    @Test
    fun encodingNormalizesLineEndingsDropsBlankRulesAndKeepsOrderAndDuplicates() {
        assertEquals(
            "[\"a\\nb\",\"a\\nb\"]",
            HiddenTextConfig.encode(listOf("a\r\nb", " \t", "a\rb")),
        )
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesMultilineSpecialCharsAndEmoji() {
        val original = listOf(
            "## 每日复盘\r\n- [ ] 待办 (1)\r\n",
            "regex: [a-z]+.*^$|\\?\"quote\"",
            "📌 模板提示\n第二行",
        )
        val encoded = HiddenTextConfig.encode(original)
        assertEquals(
            listOf(
                "## 每日复盘\n- [ ] 待办 (1)\n",
                "regex: [a-z]+.*^$|\\?\"quote\"",
                "📌 模板提示\n第二行",
            ),
            HiddenTextConfig.decode(encoded),
        )
    }

    @Test
    fun decodeSkipsCorruptElementsAndStripsBomWithoutLosingValidRules() {
        val raw = "\uFEFF[\"valid one\", 42, null, {\"bad\":true}, \"valid\\ntwo\", \"   \"]"
        assertEquals(
            listOf("valid one", "valid\ntwo"),
            HiddenTextConfig.decode(raw),
        )
        assertEquals(emptyList<String>(), HiddenTextConfig.decode("{not-an-array}"))
    }
}
