package com.quickdaily

import com.quickdaily.util.LocalVaultPathPolicy
import com.quickdaily.util.TagScanner
import com.quickdaily.util.VaultPathUtil
import com.quickdaily.util.VaultStorage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenVaultSupportTest {

    @Test
    fun dotPrefixedVaultRootIsScannedByWikilinkAndTagScannerWhileSkippingInternalHiddenDirs() {
        val parent = Files.createTempDirectory("qd-hidden-vault").toFile()
        val dotVault = File(parent, ".MyVault").apply { mkdirs() }
        try {
            File(dotVault, "RootNote.md").writeText("#rootTag\nHello from root\n", Charsets.UTF_8)
            File(dotVault, "Daily").mkdirs()
            File(dotVault, "Daily/2026-12-10.md").writeText("#dailyTag\nToday entry\n", Charsets.UTF_8)
            File(dotVault, ".obsidian").mkdirs()
            File(dotVault, ".obsidian/internal.md").writeText("#obsidianSecret\n", Charsets.UTF_8)
            File(dotVault, ".trash").mkdirs()
            File(dotVault, ".trash/deleted.md").writeText("#trashTag\n", Charsets.UTF_8)

            val scan = WikilinkIndexRepository.scanPhysicalDirectory(dotVault)
            assertTrue("Root note in .MyVault must be indexed", scan.entries.contains("RootNote"))
            assertTrue("Subfolder note in .MyVault must be indexed", scan.entries.contains("Daily/2026-12-10"))
            assertFalse(scan.entries.any { it.contains(".obsidian") || it.contains(".trash") })
            assertTrue(scan.tags.contains("rootTag"))
            assertTrue(scan.tags.contains("dailyTag"))
            assertFalse(scan.tags.contains("obsidianSecret"))
            assertFalse(scan.tags.contains("trashTag"))

            TagScanner.invalidateCache()
            val tags = TagScanner.getTags(dotVault.path)
            assertEquals(listOf("dailyTag", "rootTag"), tags)

            val resolved = VaultPathUtil.resolve(dotVault.path, "Daily/2026-12-10.md")
            assertEquals(File(dotVault, "Daily/2026-12-10.md").canonicalPath, resolved)
        } finally {
            TagScanner.invalidateCache()
            parent.deleteRecursively()
        }
    }

    @Test
    fun vaultNestedUnderDotPrefixedAncestorDirectoryWorksAcrossPathPoliciesAndScanners() {
        val parent = Files.createTempDirectory("qd-hidden-ancestor").toFile()
        val nestedVault = File(parent, ".sync/ObsidianVault").apply { mkdirs() }
        try {
            File(nestedVault, "Inbox.md").writeText("#syncTag\n", Charsets.UTF_8)
            val scan = WikilinkIndexRepository.scanPhysicalDirectory(nestedVault)
            assertEquals(listOf("Inbox"), scan.entries)
            assertEquals(listOf("syncTag"), scan.tags)

            assertEquals(
                "/storage/emulated/0/.MyVault",
                LocalVaultPathPolicy.fromTreeId("com.android.externalstorage.documents", "primary:.MyVault"),
            )
            assertEquals(
                "/storage/emulated/0/.sync/ObsidianVault",
                LocalVaultPathPolicy.fromTreeId("com.android.externalstorage.documents", "primary:.sync/ObsidianVault"),
            )
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun safDirectChildDocumentIdBuildsExpectedIdsForDotPrefixedFoldersAndConfig() {
        assertEquals("primary:.MyVault/.obsidian", VaultStorage.safDirectChildDocumentId("primary:.MyVault", ".obsidian"))
        assertEquals("primary:.MyVault", VaultStorage.safDirectChildDocumentId("primary:", ".MyVault"))
        assertEquals("primary:.sync/Vault/Daily", VaultStorage.safDirectChildDocumentId("primary:.sync/Vault", "Daily"))
        assertEquals("primary:Vault/.obsidian", VaultStorage.safDirectChildDocumentId("primary:Vault/", ".obsidian"))
    }
}
