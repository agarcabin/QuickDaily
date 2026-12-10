package com.quickdaily

import com.quickdaily.util.ImageUtil
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianAttachmentFolderRegressionTest {

    @Test
    fun chineseRelativeSubfolderAttachmentPathWorksForRootAndSubfolderNotesAndCreatesDirs() {
        val appJsonWithBom = "\uFEFF{\"attachmentFolderPath\":\"./附件\",\"useMarkdownLinks\":false,\"newLinkFormat\":\"shortest\"}"
        val parsed = ObsidianRulesParser.app(appJsonWithBom, ObsidianRules())
        assertTrue(parsed.invalidFields.isEmpty())
        assertEquals("./附件", parsed.rules.attachmentFolder)

        // Trailing slash and Windows backslash variants normalize identically.
        assertEquals("./附件", ObsidianRulesParser.app("""{"attachmentFolderPath":"./附件/"}""", ObsidianRules()).rules.attachmentFolder)
        assertEquals("./附件", ObsidianRulesParser.app("""{"attachmentFolderPath":".\\附件"}""", ObsidianRules()).rules.attachmentFolder)

        // Root diary -> <vault>/附件 ; Subfolder diary -> <vault>/Daily/附件
        val rootDir = ObsidianLinkPolicy.attachmentDirectory(parsed.rules.attachmentFolder, "2026-12-10.md")
        val dailyDir = ObsidianLinkPolicy.attachmentDirectory(parsed.rules.attachmentFolder, "Daily/2026-12-10.md")
        assertEquals("附件", rootDir)
        assertEquals("Daily/附件", dailyDir)

        // Verify actual file creation automatically creates missing Chinese subfolder directories.
        val vault = Files.createTempDirectory("qd-cn-attach").toFile()
        try {
            val savedRoot = ImageUtil.saveUniqueBytesToVault(vault.path, rootDir!!, "photo.jpg", byteArrayOf(1, 2, 3))
            val savedDaily = ImageUtil.saveUniqueBytesToVault(vault.path, dailyDir!!, "photo.jpg", byteArrayOf(4, 5, 6))
            assertEquals("附件/photo.jpg", savedRoot)
            assertEquals("Daily/附件/photo.jpg", savedDaily)
            assertTrue(File(vault, "附件/photo.jpg").isFile)
            assertTrue(File(vault, "Daily/附件/photo.jpg").isFile)

            // Both Wikilink and Markdown links resolve back to the Chinese subfolder file.
            val mdRules = parsed.rules.copy(markdownLinks = true, linkPathFormat = "relative")
            val mdLink = ObsidianLinkPolicy.safeLink("Daily/2026-12-10.md", savedDaily!!, mdRules)
            assertTrue(mdLink.contains("%E9%99%84%E4%BB%B6/photo.jpg"))
            val mdCandidates = ObsidianLinkPolicy.candidates("%E9%99%84%E4%BB%B6/photo.jpg", "Daily/2026-12-10.md", wiki = false)
            assertTrue(mdCandidates.contains("Daily/附件/photo.jpg"))
        } finally {
            vault.deleteRecursively()
        }
    }

    @Test
    fun dotSlashBlankSubfolderPlaceholderResolvesToSameFolderAsCurrentNote() {
        // When user selects "In subfolder under current folder" in Obsidian but leaves
        // the gray placeholder empty, Obsidian writes "./" into app.json.
        val parsed = ObsidianRulesParser.app("""{"attachmentFolderPath":"./"}""", ObsidianRules())
        assertTrue(parsed.invalidFields.isEmpty())
        assertEquals("./", parsed.rules.attachmentFolder)
        assertEquals("", ObsidianLinkPolicy.attachmentDirectory(parsed.rules.attachmentFolder, "2026-12-10.md"))
        assertEquals("Daily", ObsidianLinkPolicy.attachmentDirectory(parsed.rules.attachmentFolder, "Daily/2026-12-10.md"))
    }

    @Test
    fun missingOrNamedAttachmentFolderAndSiblingAppJsonDeriveCorrectly() {
        assertEquals("/", ObsidianRulesParser.app("{}", ObsidianRules()).rules.attachmentFolder)
        assertEquals("附件", ObsidianRulesParser.app("""{"attachmentFolderPath":" /附件/ "}""", ObsidianRules()).rules.attachmentFolder)
        assertEquals("./attachments", ObsidianRulesParser.app("""{"attachmentFolderPath":" ./attachments/ "}""", ObsidianRules()).rules.attachmentFolder)
        assertEquals(
            "/storage/emulated/0/Vault/.obsidian-mobile/app.json",
            ObsidianConfigSync.deriveSiblingAppJsonPath("/storage/emulated/0/Vault/.obsidian-mobile/daily-notes.json"),
        )
    }
}
