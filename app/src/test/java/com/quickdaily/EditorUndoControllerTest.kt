package com.quickdaily

import com.quickdaily.util.FileUtil
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorUndoControllerTest {

    @Test
    fun undoAndRedoRequireLoadedStateWithoutError() {
        val controller = EditorUndoController()
        controller.recordUndoPoint("v0", force = true)

        assertNull(controller.undo(isLoaded = false, hasLoadError = false, currentContent = "v1", currentVersion = 1L))
        assertNull(controller.undo(isLoaded = true, hasLoadError = true, currentContent = "v1", currentVersion = 1L))

        val undone = controller.undo(isLoaded = true, hasLoadError = false, currentContent = "v1", currentVersion = 1L)
        assertNotNull(undone)
        assertNull(controller.redo(isLoaded = false, hasLoadError = false, currentContent = "v0", currentVersion = 2L))
        assertNull(controller.redo(isLoaded = true, hasLoadError = true, currentContent = "v0", currentVersion = 2L))
    }

    @Test
    fun undoAndRedoAfterCleanSaveMarkDirtyIncrementVersionAndPersistToDisk() {
        val dir = Files.createTempDirectory("qd-undo-test").toFile()
        try {
            val file = File(dir, "2026-12-10.md")
            val controller = EditorUndoController()
            var content = "initial"
            var version = 1L
            var isDirty = false

            // Edit 1 -> save becomes clean
            controller.recordUndoPoint(content, force = true)
            content = "edited"
            version += 1L
            isDirty = true
            assertTrue(FileUtil.saveTextResult(file.path, content).succeeded)
            assertTrue(EditorConflictPolicy.canClearDirty(true, savedVersion = version, currentVersion = version))
            isDirty = false

            // Undo after clean save must mark dirty & bump version so save writes disk
            val undo = controller.undo(isLoaded = true, hasLoadError = false, currentContent = content, currentVersion = version)
            assertNotNull(undo)
            content = undo!!.content
            version = undo.nextVersion
            isDirty = undo.isDirty
            assertEquals("initial", content)
            assertEquals(3L, version)
            assertTrue(isDirty)
            assertTrue(FileUtil.saveTextResult(file.path, content).succeeded)
            assertEquals("initial", file.readText(Charsets.UTF_8))
            isDirty = false

            // Redo after clean save must also mark dirty & bump version
            val redo = controller.redo(isLoaded = true, hasLoadError = false, currentContent = content, currentVersion = version)
            assertNotNull(redo)
            content = redo!!.content
            version = redo.nextVersion
            isDirty = redo.isDirty
            assertEquals("edited", content)
            assertEquals(4L, version)
            assertTrue(isDirty)
            assertTrue(FileUtil.saveTextResult(file.path, content).succeeded)
            assertEquals("edited", file.readText(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun inFlightSaveDoesNotClearDirtyAfterUndoOrRedo() {
        val controller = EditorUndoController()
        controller.recordUndoPoint("before", force = true)
        val savedVersion = 2L
        var currentVersion = savedVersion

        val undone = controller.undo(isLoaded = true, hasLoadError = false, currentContent = "after", currentVersion = currentVersion)!!
        currentVersion = undone.nextVersion
        assertTrue(undone.isDirty)
        assertFalse(EditorConflictPolicy.canClearDirty(writeSucceeded = true, savedVersion = savedVersion, currentVersion = currentVersion))

        val redone = controller.redo(isLoaded = true, hasLoadError = false, currentContent = undone.content, currentVersion = currentVersion)!!
        currentVersion = redone.nextVersion
        assertTrue(redone.isDirty)
        assertFalse(EditorConflictPolicy.canClearDirty(writeSucceeded = true, savedVersion = undone.nextVersion, currentVersion = currentVersion))
    }
}
