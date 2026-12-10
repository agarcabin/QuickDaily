package com.quickdaily

import com.quickdaily.ui.SettingsVaultPathPolicy
import com.quickdaily.ui.onboardingVaultDisplayText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsVaultPathPolicyTest {

    private val safVault = "saf://content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FVault"
    private val visibleLocal = "/storage/emulated/0/Documents/Vault"

    @Test
    fun explicitSafLocalVaultIsPreservedWhenSavingWithoutManualEdit() {
        val draft = SettingsVaultPathPolicy.initial(
            persistedVaultPath = safVault,
            visiblePath = visibleLocal,
        )

        assertEquals(safVault, draft.effectiveVaultPath)
        assertEquals(visibleLocal, draft.displayVaultPath)
        assertFalse(draft.manuallyEdited)
        assertEquals(safVault, SettingsVaultPathPolicy.resolveForSave(draft, safVault))

        // No-op text callback with identical display text must not downgrade SAF to FILE.
        val unchanged = SettingsVaultPathPolicy.onManualInput(draft, visibleLocal)
        assertFalse(unchanged.manuallyEdited)
        assertEquals(safVault, SettingsVaultPathPolicy.resolveForSave(unchanged, safVault))
    }

    @Test
    fun manualEditSwitchesEffectiveVaultPathToTypedPath() {
        val draft = SettingsVaultPathPolicy.initial(safVault, visibleLocal)
        val edited = SettingsVaultPathPolicy.onManualInput(draft, "/storage/emulated/0/Notes")

        assertTrue(edited.manuallyEdited)
        assertEquals("/storage/emulated/0/Notes", edited.effectiveVaultPath)
        assertEquals("/storage/emulated/0/Notes", SettingsVaultPathPolicy.resolveForSave(edited, safVault))
    }

    @Test
    fun pickedSafVaultResetsManualEditFlagAndPreservesSafUri() {
        val edited = SettingsVaultPathPolicy.onManualInput(
            SettingsVaultPathPolicy.initial("/storage/emulated/0/Old", "/storage/emulated/0/Old"),
            "/storage/emulated/0/Typed",
        )
        val picked = SettingsVaultPathPolicy.onPickedVault(safVault, visibleLocal)

        assertTrue(edited.manuallyEdited)
        assertFalse(picked.manuallyEdited)
        assertEquals(safVault, picked.effectiveVaultPath)
        assertEquals(visibleLocal, picked.displayVaultPath)
        assertEquals(safVault, SettingsVaultPathPolicy.resolveForSave(picked, "/storage/emulated/0/Old"))
    }

    @Test
    fun showSafControlsVisibleWhenSafVaultEvenIfToggleFalse() {
        assertTrue(SettingsVaultPathPolicy.showSafControls(fasCompatibilityMode = false, vaultPath = safVault))
        assertTrue(SettingsVaultPathPolicy.showSafControls(fasCompatibilityMode = true, vaultPath = "/storage/emulated/0/Vault"))
        assertFalse(SettingsVaultPathPolicy.showSafControls(fasCompatibilityMode = false, vaultPath = "/storage/emulated/0/Vault"))
    }

    @Test
    fun onboardingVaultDisplayTextFallsBackToSafDisplayNameForCloudVault() {
        assertEquals("", onboardingVaultDisplayText("", "", "CloudVault"))
        assertEquals(visibleLocal, onboardingVaultDisplayText(safVault, visibleLocal, "Vault"))
        assertEquals("OneDrive Vault", onboardingVaultDisplayText("saf://content://cloud/tree/123", "", "OneDrive Vault"))
        assertEquals("saf://content://cloud/tree/123", onboardingVaultDisplayText("saf://content://cloud/tree/123", "", ""))
    }
}
