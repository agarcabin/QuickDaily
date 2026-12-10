package com.quickdaily

import android.app.Application
import android.content.SharedPreferences
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.quickdaily.util.DateUtil
import com.quickdaily.util.Debounce
import com.quickdaily.util.FileUtil
import com.quickdaily.util.FileFingerprint
import com.quickdaily.util.ContentUtil
import com.quickdaily.util.ReadResult
import com.quickdaily.util.VaultPathUtil
import com.quickdaily.util.VaultBackend
import com.quickdaily.util.VaultStoragePrefs
import com.quickdaily.util.SafVirtualPath
import com.quickdaily.util.QuickDailyConfigMutationLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class DiaryConfig(
    val vaultPath: String = "",
    val obsidianConfigUri: String = "",
    val useCustomObsidianConfigPath: Boolean = false,
    val obsidianConfigFolder: String = ".obsidian",
    val fasCompatibilityMode: Boolean = false,
    val linkPathFormat: String = "absolute",
    val diaryFolder: String = "Daily",
    val dateFormat: String = "YYYY-MM-DD",
    val templatePath: String = "",
    val anchorText: String = "## 今日速记",
    val timestampFormat: String = "list_time",
    val addAnchorIfMissing: Boolean = true,
    val timestampOrder: String = "above",
    val enterToSave: Boolean = true,
    val openObsidianAfterFloatingSave: Boolean = FloatingNoteObsidianLaunchPolicy.DEFAULT_ENABLED,
    val saveDraftOnFloatingClose: Boolean = FloatingNoteEntryPolicy.DEFAULT_SAVE_ON_CLOSE,
    val widgetImageUri: String = "",
    val autoCheckUpdate: Boolean = true,
    val filterFrontmatter: Boolean = true,
    val imageStoragePath: String = "",
    val imageNamingFormat: String = "timestamp_original",
    val imageLinkFormat: String = "described",
    val imageCustomNamingFormat: String = "yyyy-MM-dd_HHmmss_{filename}{ext}",
    val tagAutocomplete: Boolean = true,
    val wikilinkAutocomplete: Boolean = true,
    val systemSidebarSupport: Boolean = FloatingNoteEntryPolicy.DEFAULT_SYSTEM_SIDEBAR_SUPPORT,
    val homeEntryMode: String = HomeEntryMode.OVERLAY.key,
    val toolbarOrder: List<String> = EditorToolbarPolicy.defaultOrder.map { it.id },
    val toolbarVisible: Set<String> = EditorToolbarPolicy.defaultVisible,
    val hiddenDisplayTexts: List<String> = emptyList(),
    val loggingEnabled: Boolean = false,
    val taskPeriod: String = "today",
    val taskCompletionSoundMode: String = TaskCompletionSoundPolicy.DEFAULT_MODE.key,
    val taskCompletionTimestamp: Boolean = false,
    val taskCompletionTimestampFormat: String = TaskCompletionTimestampPolicy.DEFAULT_FORMAT,
    val taskShowCompleted: Boolean = TaskWidgetDisplayPolicy.DEFAULT_SHOW_COMPLETED,
    val taskShowFullContent: Boolean = TaskWidgetDisplayPolicy.DEFAULT_SHOW_FULL_CONTENT,
    val taskGroupByDate: Boolean = TaskWidgetDisplayPolicy.DEFAULT_GROUP_BY_DATE,
    val widgetStyle: String = WidgetAppearance.DEFAULT_STYLE,
    val widgetBackgroundColor: Long = SettingsSliderDefaults.DEFAULT_WIDGET_BACKGROUND_COLOR,
    val widgetOpacity: Int = WidgetAppearance.DEFAULT_OPACITY_PERCENT,
    val floatingOpacity: Int = FloatingNoteAppearance.DEFAULT_OPACITY_PERCENT,
)

enum class ObsidianConfigReadStatus {
    SUCCESS,
    UNAVAILABLE,
    INVALID_JSON,
}

data class ObsidianConfigReadResult(
    val status: ObsidianConfigReadStatus,
    val config: DiaryConfig? = null,
)

data class EditorReloadSnapshot(
    val generation: Long,
    val target: String,
    val absolutePath: String,
    val lastLoadedMtime: Long,
    val lastLoadedFingerprint: FileFingerprint? = null,
)

object EditorReloadPolicy {
    fun shouldStart(request: EditorReloadSnapshot, observedMtime: Long, observedFingerprint: FileFingerprint? = null): Boolean =
        fileChanged(request.lastLoadedMtime, observedMtime, request.lastLoadedFingerprint, observedFingerprint)

    fun canApply(
        request: EditorReloadSnapshot,
        current: EditorReloadSnapshot,
        observedMtime: Long,
        observedFingerprint: FileFingerprint? = null,
    ): Boolean =
        request.generation == current.generation &&
            request.target == current.target &&
            request.absolutePath == current.absolutePath &&
            fileChanged(current.lastLoadedMtime, observedMtime, current.lastLoadedFingerprint, observedFingerprint)
}

private fun fileChanged(
    lastLoadedMtime: Long,
    observedMtime: Long,
    lastLoadedFingerprint: FileFingerprint?,
    observedFingerprint: FileFingerprint?,
): Boolean = if (lastLoadedFingerprint != null && observedFingerprint != null) {
    !lastLoadedFingerprint.hasSameContentAs(observedFingerprint)
} else {
    observedMtime != lastLoadedMtime
}

internal data class EditorConflict(
    val absolutePath: String,
    val externalContent: String,
    val externalMtime: Long,
    val externalFingerprint: FileFingerprint? = null,
)

internal object EditorConflictPolicy {
    fun shouldPrompt(
        isDirty: Boolean,
        observedMtime: Long,
        lastLoadedMtime: Long,
        ignoredExternalMtime: Long,
        observedFingerprint: FileFingerprint? = null,
        lastLoadedFingerprint: FileFingerprint? = null,
        ignoredExternalFingerprint: FileFingerprint? = null,
    ): Boolean =
        isDirty &&
            fileChanged(lastLoadedMtime, observedMtime, lastLoadedFingerprint, observedFingerprint) &&
            if (ignoredExternalFingerprint != null && observedFingerprint != null) {
                !ignoredExternalFingerprint.hasSameContentAs(observedFingerprint)
            } else {
                observedMtime != ignoredExternalMtime
            }

    fun canClearDirty(writeSucceeded: Boolean, savedVersion: Long, currentVersion: Long): Boolean =
        writeSucceeded && savedVersion == currentVersion
}

internal data class EditorUndoTransition(
    val content: String,
    val nextVersion: Long,
    val isDirty: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val remainingCount: Int,
)

internal class EditorUndoController(private val maxHistory: Int = 50) {
    private val undoStack = mutableListOf<String>()
    private val redoStack = mutableListOf<String>()
    private var lastPushTime = 0L

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun recordUndoPoint(
        currentContent: String,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!force && nowMs - lastPushTime < 1500) {
            redoStack.clear()
            return
        }
        lastPushTime = if (force) 0L else nowMs
        undoStack.add(currentContent)
        if (undoStack.size > maxHistory) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun undo(
        isLoaded: Boolean,
        hasLoadError: Boolean,
        currentContent: String,
        currentVersion: Long,
    ): EditorUndoTransition? {
        if (!isLoaded || hasLoadError || undoStack.isEmpty()) return null
        redoStack.add(currentContent)
        if (redoStack.size > maxHistory) redoStack.removeAt(0)
        val restored = undoStack.removeAt(undoStack.lastIndex)
        lastPushTime = 0L
        return EditorUndoTransition(
            content = restored,
            nextVersion = currentVersion + 1L,
            isDirty = true,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            remainingCount = undoStack.size,
        )
    }

    fun redo(
        isLoaded: Boolean,
        hasLoadError: Boolean,
        currentContent: String,
        currentVersion: Long,
    ): EditorUndoTransition? {
        if (!isLoaded || hasLoadError || redoStack.isEmpty()) return null
        undoStack.add(currentContent)
        if (undoStack.size > maxHistory) undoStack.removeAt(0)
        val restored = redoStack.removeAt(redoStack.lastIndex)
        lastPushTime = 0L
        return EditorUndoTransition(
            content = restored,
            nextVersion = currentVersion + 1L,
            isDirty = true,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            remainingCount = redoStack.size,
        )
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        lastPushTime = 0L
    }
}

private data class EditorSaveSnapshot(
    val path: String,
    val saveContent: String,
    val isEmptyBody: Boolean,
    val contentVersion: Long,
    val lastLoadedMtime: Long,
    val lastLoadedFingerprint: FileFingerprint?,
    val ignoredExternalMtime: Long,
    val ignoredExternalFingerprint: FileFingerprint?,
)

const val TASK_PERIOD_TODAY = "today"
const val TASK_PERIOD_WEEK = "week"
const val TASK_PERIOD_MONTH = "month"


/** Obsidian 应用配置（来自 .obsidian/app.json） */
data class ObsidianAppConfig(
    val attachmentFolderPath: String = "/",
    val useMarkdownLinks: Boolean = false,
    val newLinkFormat: String = "shortest",
)

data class ConfigUpdateResult(
    val previous: DiaryConfig,
    val current: DiaryConfig,
    val hiddenDisplayTextsChanged: Boolean,
)

class AppState(application: Application) : AndroidViewModel(application) {

    private val app: Application = application

    private val appScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val prefs: SharedPreferences =
        application.getSharedPreferences("QuickDaily", 0)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<DiaryConfig> = _config.asStateFlow()
    private val _obsidianSync = MutableStateFlow(ObsidianConfigSync.state(app))
    val obsidianSync: StateFlow<ObsidianSyncState> = _obsidianSync.asStateFlow()
    private var configRefreshJob: kotlinx.coroutines.Job? = null
    private var configRefreshIdentity: List<Any>? = null
    private var deferredConfigReload = false

    fun refreshObsidianConfig() {
        val cfg = _config.value
        val identity = listOf(cfg.vaultPath, cfg.obsidianConfigFolder, cfg.obsidianConfigUri, cfg.useCustomObsidianConfigPath)
        if (configRefreshJob?.isActive == true && identity == configRefreshIdentity) return
        configRefreshJob?.cancel()
        configRefreshIdentity = identity
        configRefreshJob = viewModelScope.launch { syncObsidianConfig() }
    }

    suspend fun syncObsidianConfig(): ObsidianSyncState {
        val source = _config.value
        val root = source.vaultPath
        val state = ObsidianConfigSync.refresh(app)
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            val current = _config.value
            if (current.vaultPath == root && current.obsidianConfigFolder == source.obsidianConfigFolder &&
                current.obsidianConfigUri == source.obsidianConfigUri && current.useCustomObsidianConfigPath == source.useCustomObsidianConfigPath) {
                val previous = _config.value
                val next = loadConfig()
                _config.value = next
                _obsidianSync.value = state
                ObsidianFileIndex.request(app, root)
                if (previous.requiresEditorReloadComparedTo(next)) {
                    if (_isDirty.value) deferredConfigReload = true else loadEditorTarget(_editorTargetRelativePath.value)
                    WidgetRefreshHelper.refreshAll(app)
                }
            }
        }
        return state
    }

    private val _diaryContent = MutableStateFlow("")
    val diaryContent: StateFlow<String> = _diaryContent.asStateFlow()

    private val _tags = MutableStateFlow<List<String>>(emptyList())
    val tags: StateFlow<List<String>> = _tags.asStateFlow()

    private val _frontmatter = MutableStateFlow("")
    val frontmatter: StateFlow<String> = _frontmatter.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()
    private val _editorLoadError = MutableStateFlow<UiText?>(null)
    val editorLoadError: StateFlow<UiText?> = _editorLoadError.asStateFlow()
    private val editorReadLoader = EditorDocumentLoader.readWorker
    private var editorDeadlineJob: kotlinx.coroutines.Job? = null
    private var localMigrationJob: kotlinx.coroutines.Job? = null

    private val _isDirty = MutableStateFlow(false)
    val isDirty: StateFlow<Boolean> = _isDirty.asStateFlow()
    private val _lastSaveFailure = MutableStateFlow<UiText?>(null)
    val lastSaveFailure: StateFlow<UiText?> = _lastSaveFailure.asStateFlow()

    private val _editorConflict = MutableStateFlow<EditorConflict?>(null)
    internal val editorConflict: StateFlow<EditorConflict?> = _editorConflict.asStateFlow()

    private val _todayPath = MutableStateFlow("")
    val todayPath: StateFlow<String> = _todayPath.asStateFlow()

    private val _editorTargetRelativePath = MutableStateFlow("")
    val editorTargetRelativePath: StateFlow<String> = _editorTargetRelativePath.asStateFlow()

    private var autoSave: Debounce? = null

    private var _lastLoadedMtime: Long = 0L
    private var _lastLoadedFingerprint: FileFingerprint? = null
    private var ignoredExternalMtime: Long = 0L
    private var ignoredExternalFingerprint: FileFingerprint? = null
    private var contentVersion: Long = 0L
    private val loadLock = Any()
    private var loadGeneration = 0L

    // ── Undo/Redo ────────────────────────────────────────
    private val undoController = EditorUndoController()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    // ── Config ──────────────────────────────────────────

    private val _vaultUpgrade = MutableStateFlow<VaultUpgradeResult?>(null)
    internal val vaultUpgrade: StateFlow<VaultUpgradeResult?> = _vaultUpgrade.asStateFlow()
    private var upgradeDismissed = false
    private var upgradeCandidate: String? = null

    fun dismissVaultUpgrade() {
        upgradeDismissed = true
        _vaultUpgrade.value = null
    }

    fun pauseVaultUpgradePrompt() {
        _vaultUpgrade.value = null
    }

    fun reconnectLegacyVault(path: String) {
        upgradeCandidate = path
        localMigrationJob?.cancel()
        localMigrationJob = null
        preferLocalVault(forcePrompt = true)
    }

    /** Preserve the old config until a local directory passes an actual read/write probe. */
    fun preferLocalVault(forcePrompt: Boolean = false) {
        if (forcePrompt) upgradeDismissed = false
        val source = _config.value.vaultPath
        if ((!SafVirtualPath.isSafPath(source) && !VaultStoragePrefs.needsLegacyUpgrade(app)) || VaultStoragePrefs.isExplicitSaf(app)) {
            _vaultUpgrade.value = null
            upgradeCandidate = null
            return
        }
        if (_isDirty.value || upgradeDismissed || localMigrationJob?.isActive == true) return
        val candidate = upgradeCandidate ?: VaultStoragePrefs.visibleLocalPath(source).takeIf(String::isNotBlank)
        localMigrationJob = viewModelScope.launch {
            val checked = kotlinx.coroutines.withContext(Dispatchers.IO) {
                VaultUpgradePolicy.check(candidate, VaultStoragePrefs.hasLocalFileAccess(app),
                    com.quickdaily.util.LocalVaultAccess::verify)
            }
            if (_config.value.vaultPath == source && !_isDirty.value && !VaultStoragePrefs.isExplicitSaf(app)) {
                if (checked is VaultUpgradeResult.Ready) {
                    val local = checked.path
                    val updated = updateConfig { current -> if (current.vaultPath == source || current.vaultPath == local) current.copy(vaultPath = local) else current }
                    if (updated.current.vaultPath == local) {
                        _vaultUpgrade.value = null
                        upgradeCandidate = null
                        if (updated.previous.vaultPath == updated.current.vaultPath) loadEditorTarget(_editorTargetRelativePath.value)
                        WidgetRefreshHelper.refreshAll(app)
                    }
                } else if (!upgradeDismissed) {
                    _vaultUpgrade.value = checked
                }
            }
        }
    }

    private fun loadConfig(): DiaryConfig {
        // These effects were removed in 1.8.5. Drop their legacy flags without
        // disturbing any other persisted QuickDaily settings.
        prefs.edit()
            .remove("widget_background_blur")
            .remove("floating_background_blur")
            .apply()
        val obsidianConfigUri = prefs.getString("obsidian_config_uri", "") ?: ""
        val vaultStorage = VaultStoragePrefs.current(app)
        return DiaryConfig(
            vaultPath = vaultStorage.rootPath,
            obsidianConfigUri = obsidianConfigUri,
            obsidianConfigFolder = prefs.getString("obsidian_config_folder", ".obsidian").orEmpty()
                .takeIf(ObsidianConfigFolderPolicy::isValidName) ?: ".obsidian",
            fasCompatibilityMode = prefs.getBoolean("fas_compatibility_mode", false),
            linkPathFormat = prefs.getString("link_path_format", "absolute").orEmpty(),
            useCustomObsidianConfigPath = if (prefs.contains("use_custom_obsidian_config_path")) {
                prefs.getBoolean("use_custom_obsidian_config_path", false)
            } else {
                // Migrate the 1.7.4 URI-only setting without disabling an existing choice.
                obsidianConfigUri.isNotBlank()
            },
            diaryFolder = prefs.getString("diary_folder", "Daily") ?: "Daily",
            dateFormat = prefs.getString("date_format", "YYYY-MM-DD") ?: "YYYY-MM-DD",
            templatePath = prefs.getString("template_path", "") ?: "",
            anchorText = prefs.getString("anchor_text", "## 今日速记") ?: "## 今日速记",
            timestampFormat = prefs.getString("timestamp_format", "list_time") ?: "list_time",
            addAnchorIfMissing = prefs.getBoolean("add_anchor_if_missing", true),
            timestampOrder = prefs.getString("timestamp_order", "above") ?: "above",
            enterToSave = prefs.getBoolean("enter_to_save", true),
            openObsidianAfterFloatingSave = prefs.getBoolean(
                FloatingNoteObsidianLaunchPolicy.PREF_KEY,
                FloatingNoteObsidianLaunchPolicy.DEFAULT_ENABLED,
            ),
            saveDraftOnFloatingClose = FloatingNoteEntryPolicy.shouldSaveOnClose(app),
            widgetImageUri = prefs.getString("widget_image_uri", "") ?: "",
            autoCheckUpdate = prefs.getBoolean("auto_check_update", true),
            filterFrontmatter = prefs.getBoolean("filter_frontmatter", true),
            imageStoragePath = prefs.getString("image_storage_path", "") ?: "",
            imageNamingFormat = prefs.getString("image_naming_format", "timestamp_original") ?: "timestamp_original",
            imageLinkFormat = prefs.getString("image_link_format", "described") ?: "described",
            imageCustomNamingFormat = prefs.getString("image_custom_naming_format", "yyyy-MM-dd_HHmmss_{filename}{ext}") ?: "yyyy-MM-dd_HHmmss_{filename}{ext}",
            // Autocomplete remains a built-in feature; the settings switches were removed.
            tagAutocomplete = true,
            wikilinkAutocomplete = true,
            systemSidebarSupport = prefs.getBoolean(
                FloatingNoteEntryPolicy.PREF_SYSTEM_SIDEBAR_SUPPORT,
                FloatingNoteEntryPolicy.DEFAULT_SYSTEM_SIDEBAR_SUPPORT,
            ),
            homeEntryMode = HomeEntryMode.fromKey(prefs.getString("home_entry_mode", HomeEntryMode.OVERLAY.key)).key,
            toolbarOrder = if (prefs.contains(EditorToolbarPolicy.PREF_ORDER)) {
                EditorToolbarPolicy.migrateOrder(
                    prefs.getString(EditorToolbarPolicy.PREF_ORDER, null),
                    prefs.getInt(EditorToolbarPolicy.PREF_SCHEMA_VERSION, 0) < EditorToolbarPolicy.CURRENT_SCHEMA_VERSION,
                )
            } else {
                EditorToolbarPolicy.defaultOrder.map { it.id }
            },
            toolbarVisible = if (prefs.contains(EditorToolbarPolicy.PREF_VISIBLE)) {
                EditorToolbarPolicy.readVisible(
                    prefs.getString(EditorToolbarPolicy.PREF_VISIBLE, null),
                    prefs.getInt(EditorToolbarPolicy.PREF_SCHEMA_VERSION, 0),
                )
            } else {
                EditorToolbarPolicy.defaultVisible
            },
            hiddenDisplayTexts = HiddenTextConfig.read(prefs),
            loggingEnabled = prefs.getBoolean("logging_enabled", false),
            taskPeriod = prefs.getString("task_period", "today") ?: "today",
            taskCompletionSoundMode = TaskCompletionSoundPolicy.migrateMode(
                storedMode = prefs.getString(TaskCompletionSoundPolicy.PREF_MODE_KEY, null),
                legacyEnabled = if (prefs.contains(TaskCompletionSoundPolicy.LEGACY_PREF_KEY)) {
                    prefs.getBoolean(TaskCompletionSoundPolicy.LEGACY_PREF_KEY, true)
                } else {
                    null
                },
            ).key,
            taskCompletionTimestamp = prefs.getBoolean(TaskCompletionTimestampPolicy.PREF_KEY, TaskCompletionTimestampPolicy.DEFAULT_ENABLED),
            taskCompletionTimestampFormat = TaskCompletionTimestampPolicy.normalizeFormat(
                prefs.getString(
                    TaskCompletionTimestampPolicy.PREF_FORMAT_KEY,
                    TaskCompletionTimestampPolicy.DEFAULT_FORMAT,
                ),
            ),
            taskShowCompleted = prefs.getBoolean(
                TaskWidgetDisplayPolicy.SHOW_COMPLETED_PREF_KEY,
                TaskWidgetDisplayPolicy.DEFAULT_SHOW_COMPLETED,
            ),
            taskShowFullContent = prefs.getBoolean(
                TaskWidgetDisplayPolicy.SHOW_FULL_CONTENT_PREF_KEY,
                TaskWidgetDisplayPolicy.DEFAULT_SHOW_FULL_CONTENT,
            ),
            taskGroupByDate = prefs.getBoolean(
                TaskWidgetDisplayPolicy.GROUP_BY_DATE_PREF_KEY,
                TaskWidgetDisplayPolicy.DEFAULT_GROUP_BY_DATE,
            ),
            widgetStyle = WidgetAppearance.resolveStyle(prefs.getString("widget_style", null)),
            widgetBackgroundColor = prefs.getLong(
                "widget_background_color",
                SettingsSliderDefaults.DEFAULT_WIDGET_BACKGROUND_COLOR,
            ),
            widgetOpacity = prefs.getInt("widget_opacity", WidgetAppearance.DEFAULT_OPACITY_PERCENT).coerceIn(0, 100),
            floatingOpacity = prefs.getInt(FloatingNoteAppearance.PREF_OPACITY, FloatingNoteAppearance.DEFAULT_OPACITY_PERCENT).coerceIn(0, 100),
        ).let { ObsidianConfigSync.applyCached(app, it) }
    }

    private fun normalizeConfig(raw: DiaryConfig): DiaryConfig = DiaryConfig(
        vaultPath = raw.vaultPath.trim(),
        obsidianConfigUri = raw.obsidianConfigUri.trim(),
        useCustomObsidianConfigPath = raw.useCustomObsidianConfigPath,
        obsidianConfigFolder = raw.obsidianConfigFolder.trim().takeIf(ObsidianConfigFolderPolicy::isValidName) ?: ".obsidian",
        fasCompatibilityMode = raw.fasCompatibilityMode,
        linkPathFormat = raw.linkPathFormat,
        diaryFolder = raw.diaryFolder.trim(),
        dateFormat = raw.dateFormat.trim().ifBlank { "YYYY-MM-DD" },
        templatePath = raw.templatePath.trim(),
        anchorText = raw.anchorText,
        timestampFormat = raw.timestampFormat,
        addAnchorIfMissing = raw.addAnchorIfMissing,
        timestampOrder = raw.timestampOrder,
        enterToSave = raw.enterToSave,
        openObsidianAfterFloatingSave = raw.openObsidianAfterFloatingSave,
        saveDraftOnFloatingClose = raw.saveDraftOnFloatingClose,
        widgetImageUri = raw.widgetImageUri,
        autoCheckUpdate = raw.autoCheckUpdate,
        filterFrontmatter = raw.filterFrontmatter,
        imageStoragePath = raw.imageStoragePath,
        imageNamingFormat = raw.imageNamingFormat,
        imageLinkFormat = raw.imageLinkFormat,
        imageCustomNamingFormat = raw.imageCustomNamingFormat,
        tagAutocomplete = true,
        wikilinkAutocomplete = true,
        systemSidebarSupport = raw.systemSidebarSupport,
        homeEntryMode = HomeEntryMode.fromKey(raw.homeEntryMode).key,
        toolbarOrder = EditorToolbarPolicy.normalizeOrder(raw.toolbarOrder),
        toolbarVisible = EditorToolbarPolicy.normalizeVisible(raw.toolbarVisible),
        hiddenDisplayTexts = HiddenTextPolicy.normalizeRules(raw.hiddenDisplayTexts),
        loggingEnabled = raw.loggingEnabled,
        taskPeriod = raw.taskPeriod,
        taskCompletionSoundMode = TaskCompletionSoundMode.fromKey(raw.taskCompletionSoundMode).key,
        taskCompletionTimestamp = raw.taskCompletionTimestamp,
        taskCompletionTimestampFormat = TaskCompletionTimestampPolicy.normalizeFormat(
            raw.taskCompletionTimestampFormat,
        ),
        taskShowCompleted = raw.taskShowCompleted,
        taskShowFullContent = raw.taskShowFullContent,
        taskGroupByDate = raw.taskGroupByDate,
        widgetStyle = raw.widgetStyle,
        widgetBackgroundColor = raw.widgetBackgroundColor,
        floatingOpacity = raw.floatingOpacity.coerceIn(0, 100),
        widgetOpacity = raw.widgetOpacity.coerceIn(0, 100),
    ).let { ObsidianConfigSync.applyCached(app, it) }

    private fun persistConfig(config: DiaryConfig) {
        val vaultEditor = prefs.edit()
            .putString("vault_path", config.vaultPath)
        val safVault = SafVirtualPath.parse(config.vaultPath)
        if (safVault != null) {
            vaultEditor
                .putString(VaultStoragePrefs.BACKEND_KEY, VaultBackend.SAF.name.lowercase())
                .putString(VaultStoragePrefs.TREE_URI_KEY, safVault.rootUri.toString())
                .putString(
                    VaultStoragePrefs.DISPLAY_NAME_KEY,
                    prefs.getString(VaultStoragePrefs.DISPLAY_NAME_KEY, "").orEmpty(),
                )
        } else if (config.vaultPath.isNotBlank()) {
            vaultEditor
                .putString(VaultStoragePrefs.BACKEND_KEY, VaultBackend.FILE.name.lowercase())
                .remove("vault_explicit_saf")
                .remove(VaultStoragePrefs.TREE_URI_KEY)
        } else {
            vaultEditor
                .putString(VaultStoragePrefs.BACKEND_KEY, VaultBackend.FILE.name.lowercase())
                .remove(VaultStoragePrefs.TREE_URI_KEY)
                .remove(VaultStoragePrefs.DISPLAY_NAME_KEY)
        }
        vaultEditor
            .putString("obsidian_config_uri", config.obsidianConfigUri)
            .putBoolean("use_custom_obsidian_config_path", config.useCustomObsidianConfigPath)
            .putString("obsidian_config_folder", config.obsidianConfigFolder)
            .putBoolean("fas_compatibility_mode", config.fasCompatibilityMode)
            .putString("link_path_format", config.linkPathFormat)
            .putString("diary_folder", config.diaryFolder)
            .putString("date_format", config.dateFormat)
            .putString("template_path", config.templatePath)
            .putString("anchor_text", config.anchorText)
            .putString("timestamp_format", config.timestampFormat)
            .putBoolean("add_anchor_if_missing", config.addAnchorIfMissing)
            .putString("timestamp_order", config.timestampOrder)
            .putBoolean(FloatingNoteEntryPolicy.PREF_SAVE_ON_CLOSE, config.saveDraftOnFloatingClose)
            .putBoolean("enter_to_save", config.enterToSave)
            .putBoolean(
                FloatingNoteObsidianLaunchPolicy.PREF_KEY,
                config.openObsidianAfterFloatingSave,
            )
            .putBoolean(FloatingNoteEntryPolicy.PREF_KEEP_DRAFT_ON_CLOSE, !config.saveDraftOnFloatingClose)
            .putInt(
                FloatingNoteEntryPolicy.PREF_SAVE_ON_CLOSE_SCHEMA_VERSION,
                FloatingNoteEntryPolicy.SAVE_ON_CLOSE_SCHEMA_VERSION,
            )
            .putString("widget_image_uri", config.widgetImageUri)
            .putBoolean("auto_check_update", config.autoCheckUpdate)
            .putBoolean("filter_frontmatter", config.filterFrontmatter)
            .putString("image_storage_path", config.imageStoragePath)
            .putString("image_naming_format", config.imageNamingFormat)
            .putString("image_link_format", config.imageLinkFormat)
            .putString("image_custom_naming_format", config.imageCustomNamingFormat)
            .putBoolean("tag_autocomplete", true)
            .putBoolean("wikilink_autocomplete", true)
            .putBoolean(FloatingNoteEntryPolicy.PREF_SYSTEM_SIDEBAR_SUPPORT, config.systemSidebarSupport)
            .putString("home_entry_mode", config.homeEntryMode)
            .putString(EditorToolbarPolicy.PREF_ORDER, EditorToolbarPolicy.serializeOrder(config.toolbarOrder))
            .putString(EditorToolbarPolicy.PREF_VISIBLE, EditorToolbarPolicy.serializeVisible(config.toolbarVisible))
            .putInt(EditorToolbarPolicy.PREF_SCHEMA_VERSION, EditorToolbarPolicy.CURRENT_SCHEMA_VERSION)
            .putString(HiddenTextConfig.PREF_KEY, HiddenTextConfig.encode(config.hiddenDisplayTexts))
            .putBoolean("logging_enabled", config.loggingEnabled)
            .putString("task_period", config.taskPeriod)
            .putString(TaskCompletionSoundPolicy.PREF_MODE_KEY, config.taskCompletionSoundMode)
            .putBoolean(TaskCompletionTimestampPolicy.PREF_KEY, config.taskCompletionTimestamp)
            .putString(TaskCompletionTimestampPolicy.PREF_FORMAT_KEY, config.taskCompletionTimestampFormat)
            .putBoolean(TaskWidgetDisplayPolicy.SHOW_COMPLETED_PREF_KEY, config.taskShowCompleted)
            .putBoolean(TaskWidgetDisplayPolicy.SHOW_FULL_CONTENT_PREF_KEY, config.taskShowFullContent)
            .putBoolean(TaskWidgetDisplayPolicy.GROUP_BY_DATE_PREF_KEY, config.taskGroupByDate)
            .putInt(FloatingNoteAppearance.PREF_OPACITY, config.floatingOpacity.coerceIn(0, 100))
            .putString("widget_style", config.widgetStyle)
            .putLong("widget_background_color", config.widgetBackgroundColor)
            .putInt("widget_opacity", config.widgetOpacity.coerceIn(0, 100))
            .remove("widget_background_blur")
            .remove("floating_background_blur")
            // Config changes are initiated from Compose click handlers. `commit()` blocks
            // the main thread and was especially visible in Settings because every switch
            // also used to reload the current Markdown file below.
            .apply()
    }

    fun updateConfig(change: (DiaryConfig) -> DiaryConfig): ConfigUpdateResult {
        val result = QuickDailyConfigMutationLock.withLock {
            val previous = loadConfig()
            val current = normalizeConfig(change(previous))
            persistConfig(current)
            ObsidianConfigSync.rememberSettings(app, current)
            _config.value = current
            _obsidianSync.value = ObsidianConfigSync.state(app, current.vaultPath)
            ConfigUpdateResult(
                previous = previous,
                current = current,
                hiddenDisplayTextsChanged = previous.hiddenDisplayTexts != current.hiddenDisplayTexts,
            )
        }
        BetaLogger.log(
            "Config/Save",
            "vaultPath=${result.current.vaultPath} diaryFolder=${result.current.diaryFolder} dateFormat=${result.current.dateFormat} " +
                "filterFrontmatter=${result.current.filterFrontmatter} loggingEnabled=${result.current.loggingEnabled} " +
                "taskCompletionSoundMode=${result.current.taskCompletionSoundMode} taskCompletionTimestamp=${result.current.taskCompletionTimestamp} " +
                "taskCompletionTimestampFormat=${result.current.taskCompletionTimestampFormat} " +
                "taskShowCompleted=${result.current.taskShowCompleted} taskShowFullContent=${result.current.taskShowFullContent} " +
                "systemSidebarSupport=${result.current.systemSidebarSupport} hiddenDisplayTexts=${result.current.hiddenDisplayTexts.size}",
        )
        if (result.previous.requiresEditorReloadComparedTo(result.current)) {
            if (_isDirty.value) deferredConfigReload = true else loadEditorTarget(_editorTargetRelativePath.value)
        }
        if (result.previous.vaultPath != result.current.vaultPath ||
            result.previous.obsidianConfigUri != result.current.obsidianConfigUri ||
            result.previous.useCustomObsidianConfigPath != result.current.useCustomObsidianConfigPath ||
            result.previous.obsidianConfigFolder != result.current.obsidianConfigFolder) refreshObsidianConfig()
        if (!VaultStoragePrefs.needsLegacyUpgrade(app)) {
            _vaultUpgrade.value = null
            upgradeCandidate = null
        }
        return result
    }

    fun setLoggingEnabled(enabled: Boolean) {
        updateConfig { current -> current.copy(loggingEnabled = enabled) }
    }

    private fun DiaryConfig.requiresEditorReloadComparedTo(other: DiaryConfig): Boolean =
        vaultPath != other.vaultPath ||
            diaryFolder != other.diaryFolder ||
            dateFormat != other.dateFormat ||
            templatePath != other.templatePath ||
            filterFrontmatter != other.filterFrontmatter

    suspend fun loadObsidianConfig(vaultPath: String): DiaryConfig? {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val cleanPath = vaultPath.trimEnd('/')
            val jsonPath = "$cleanPath/.obsidian/daily-notes.json"
            val raw = FileUtil.readOrNull(jsonPath) ?: return@withContext null
            parseObsidianConfig(raw, vaultPath, "vault-default")
        }
    }

    suspend fun loadObsidianConfig(uri: Uri, vaultPath: String): DiaryConfig? {
        return inspectObsidianConfig(uri, vaultPath).config
    }

    suspend fun inspectObsidianConfig(uri: Uri, vaultPath: String): ObsidianConfigReadResult {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val raw = try {
                app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            } catch (error: Exception) {
                BetaLogger.logException("ObsidianConfig", "read_uri_failed uri=$uri", error)
                null
            } ?: return@withContext ObsidianConfigReadResult(ObsidianConfigReadStatus.UNAVAILABLE)
            val parsed = parseObsidianConfig(raw, vaultPath, "custom-uri")
            if (parsed == null) {
                ObsidianConfigReadResult(ObsidianConfigReadStatus.INVALID_JSON)
            } else {
                ObsidianConfigReadResult(ObsidianConfigReadStatus.SUCCESS, parsed)
            }
        }
    }

    private fun parseObsidianConfig(raw: String, vaultPath: String, source: String): DiaryConfig? {
        return try {
            val json = kotlinx.serialization.json.Json {
                ignoreUnknownKeys = true
                isLenient = true
            }
            val obj = json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject
                ?: return null

            fun field(key: String): String? =
                (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNullBlank()

            val folder = field("folder") ?: "Daily"
            // Keep the exact Moment/Obsidian format in persisted config. The
            // conversion to Java's DateTimeFormatter happens only when a
            // filename is generated, so casing from daily-notes.json remains
            // visible and round-trippable in settings.
            val format = field("format") ?: "YYYY-MM-DD"
            var template = field("template") ?: ""
            if (template.isNotBlank() && !template.endsWith(".md", ignoreCase = true)) {
                template += ".md"
            }
            BetaLogger.log("ObsidianConfig", "parsed source=$source path=$vaultPath bytes=${raw.length}")
            DiaryConfig(vaultPath = vaultPath, diaryFolder = folder, dateFormat = format, templatePath = template)
        } catch (error: Exception) {
            BetaLogger.logException("ObsidianConfig", "parse_failed source=$source bytes=${raw.length}", error)
            null
        }
    }

    suspend fun loadObsidianAppConfig(vaultPath: String): ObsidianAppConfig? {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val cleanPath = vaultPath.trimEnd('/')
            val jsonPath = "$cleanPath/.obsidian/app.json"
            val raw = FileUtil.readOrNull(jsonPath) ?: return@withContext null
            try {
                val json = kotlinx.serialization.json.Json {
                    ignoreUnknownKeys = true
                    isLenient = true
                }
               val obj = json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject ?: return@withContext null
                val folder = (obj["attachmentFolderPath"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "/"
                val useMarkdown = (obj["useMarkdownLinks"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
                ObsidianAppConfig(attachmentFolderPath = folder, useMarkdownLinks = useMarkdown)
            } catch (_: Exception) {
                null
            }
        }
    }

// ── Diary ───────────────────────────────────────────

    fun todayFilePath(): String {
        val cfg = _config.value
        val date = DateUtil.todayStr(cfg.dateFormat)
        return VaultPathUtil.resolve(cfg.vaultPath, VaultPathUtil.dailyRelativePath(cfg.diaryFolder, date)).orEmpty()
    }

    fun loadToday() = loadEditorTarget("")

    /** Load either today's diary or an absolute/vault-relative Markdown file. */
    fun loadEditorTarget(relativePath: String?) {
        val normalized = relativePath.orEmpty().trim()
        val generation = synchronized(loadLock) {
            loadGeneration += 1L
            contentVersion += 1L
            _editorTargetRelativePath.value = normalized
            _isLoaded.value = false
            _editorLoadError.value = null
            _isDirty.value = false
            _editorConflict.value = null
            ignoredExternalMtime = 0L
            ignoredExternalFingerprint = null
            loadGeneration
        }
        if (_config.value.vaultPath.isBlank() && normalized.isBlank()) {
            synchronized(loadLock) {
                if (generation == loadGeneration) {
                    _todayPath.value = ""
                    _lastLoadedMtime = 0L
                    _lastLoadedFingerprint = null
                    _diaryContent.value = ""
                    _frontmatter.value = ""
                    _isDirty.value = false
                    _isLoaded.value = true
                }
            }
            return
        }

        val cfg = _config.value
        editorDeadlineJob?.cancel()
        val deadline = viewModelScope.launch {
            kotlinx.coroutines.delay(8_000)
            synchronized(loadLock) {
                if (generation == loadGeneration && !_isLoaded.value) {
                    // This watchdog is independent of IO admission and provider cancellation.
                    loadGeneration += 1
                    _editorLoadError.value = UiText.Resource(R.string.qd_editor_load_failed)
                    _isLoaded.value = true
                    autoSave?.cancel()
                }
            }
        }
        editorDeadlineJob = deadline
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val relative = if (normalized.isBlank()) VaultPathUtil.dailyRelativePath(cfg.diaryFolder, DateUtil.todayStr(cfg.dateFormat)) else normalized
                val path = VaultPathUtil.resolveTarget(cfg.vaultPath, relative)
                    ?: throw java.io.IOException("editor_target_invalid")
                val loaded = editorReadLoader.load("editor/$path", cfg) {
                    if (!SafVirtualPath.isSafPath(cfg.vaultPath)) {
                        val root = File(cfg.vaultPath)
                        if (!root.isDirectory || !root.canRead()) throw SecurityException("vault_directory_unreadable")
                    }
                    EditorDocumentLoader.load(normalized.isBlank(),
                        read = { FileUtil.readStableSnapshot(path) }, template = { loadTemplate(cfg) })
                }
                val parsed = ContentUtil.parseFrontmatter(loaded.rawContent)
                synchronized(loadLock) {
                    if (generation == loadGeneration) {
                        _todayPath.value = path
                        _lastLoadedMtime = loaded.snapshot.fingerprint?.lastModified ?: 0L
                        _lastLoadedFingerprint = loaded.snapshot.fingerprint
                        ignoredExternalMtime = 0L
                        ignoredExternalFingerprint = null
                        _isDirty.value = false
                        _editorConflict.value = null
                        _frontmatter.value = parsed.frontmatter
                        _diaryContent.value = if (parsed.hasFrontmatter && cfg.filterFrontmatter) parsed.body else loaded.rawContent
                        undoController.clear()
                        _canUndo.value = false
                        _canRedo.value = false
                        _editorLoadError.value = null
                        _isLoaded.value = true
                        autoSave?.cancel()
                        autoSave = Debounce(scope = viewModelScope, onFire = { saveNow() })
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                synchronized(loadLock) {
                    if (generation == loadGeneration) {
                        _editorLoadError.value = UiText.Resource(R.string.qd_editor_load_failed)
                        _isLoaded.value = true
                        autoSave?.cancel()
                    }
                }
                runCatching { BetaLogger.logException("EditorLoad", "load_failed generation=$generation", error) }
            } finally {
                deadline.cancel()
            }
        }
    }

    fun currentEditorRelativePath(): String {
        val target = _editorTargetRelativePath.value
        if (target.isNotBlank()) return target
        val cfg = _config.value
        return VaultPathUtil.dailyRelativePath(cfg.diaryFolder, DateUtil.todayStr(cfg.dateFormat))
    }

    fun reloadIfNewerOnDisk() {
        if (_config.value.vaultPath.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
            val request = synchronized(loadLock) {
                _todayPath.value.takeIf { it.isNotEmpty() }?.let { path ->
                    EditorReloadSnapshot(
                        generation = loadGeneration,
                        target = _editorTargetRelativePath.value,
                        absolutePath = path,
                        lastLoadedMtime = _lastLoadedMtime,
                        lastLoadedFingerprint = _lastLoadedFingerprint,
                    )
                }
            }
            if (request == null) {
                val currentTarget = synchronized(loadLock) { _editorTargetRelativePath.value }
                val targetToReload = EditorReloadTargetPolicy.targetToReload(currentTarget)
                if (targetToReload.isBlank()) loadToday() else loadEditorTarget(targetToReload)
                return@launch
            }
            val observedSnapshot = FileUtil.readStableSnapshot(request.absolutePath)
            val observedFingerprint = observedSnapshot.fingerprint
            val mtime = observedFingerprint?.lastModified ?: FileUtil.lastModified(request.absolutePath)
            BetaLogger.log("ReloadIfNewer", "old_mtime=${request.lastLoadedMtime} new_mtime=$mtime")
            if (!EditorReloadPolicy.shouldStart(request, mtime, observedFingerprint)) return@launch

            val observedContent = when (val result = observedSnapshot.result) {
                is ReadResult.Success -> result.content
                else -> {
                    BetaLogger.log("ReloadIfNewer", "read_failed path=${request.absolutePath}")
                    return@launch
                }
            }

            val existingConflict = synchronized(loadLock) { _editorConflict.value }
            if (existingConflict?.absolutePath == request.absolutePath &&
                if (existingConflict.externalFingerprint != null && observedFingerprint != null) {
                    existingConflict.externalFingerprint.hasSameContentAs(observedFingerprint)
                } else {
                    mtime <= existingConflict.externalMtime
                }
            ) {
                return@launch
            }

            val dirty = synchronized(loadLock) { _isDirty.value }
            val ignoredMtime = synchronized(loadLock) { ignoredExternalMtime }
            val ignoredFingerprint = synchronized(loadLock) { ignoredExternalFingerprint }
            if (EditorConflictPolicy.shouldPrompt(
                    isDirty = dirty,
                    observedMtime = mtime,
                    lastLoadedMtime = request.lastLoadedMtime,
                    ignoredExternalMtime = ignoredMtime,
                    observedFingerprint = observedFingerprint,
                    lastLoadedFingerprint = request.lastLoadedFingerprint,
                    ignoredExternalFingerprint = ignoredFingerprint,
                )
            ) {
                val conflict = EditorConflict(
                    absolutePath = request.absolutePath,
                    externalContent = observedContent,
                    externalMtime = mtime,
                    externalFingerprint = observedFingerprint,
                )
                val shown = synchronized(loadLock) {
                    val current = EditorReloadSnapshot(
                        generation = loadGeneration,
                        target = _editorTargetRelativePath.value,
                        absolutePath = _todayPath.value,
                        lastLoadedMtime = _lastLoadedMtime,
                        lastLoadedFingerprint = _lastLoadedFingerprint,
                    )
                    if (EditorReloadPolicy.canApply(request, current, mtime, observedFingerprint) &&
                        EditorConflictPolicy.shouldPrompt(
                            isDirty = _isDirty.value,
                            observedMtime = mtime,
                            lastLoadedMtime = _lastLoadedMtime,
                            ignoredExternalMtime = ignoredExternalMtime,
                            observedFingerprint = observedFingerprint,
                            lastLoadedFingerprint = _lastLoadedFingerprint,
                            ignoredExternalFingerprint = ignoredExternalFingerprint,
                        )
                    ) {
                        _editorConflict.value = conflict
                        true
                    } else {
                        false
                    }
                }
                if (shown) {
                    BetaLogger.log("ReloadIfNewer", "conflict_pending path=${request.absolutePath} mtime=$mtime")
                }
                return@launch
            }

            if (existingConflict != null) return@launch
            if (dirty && ignoredFingerprint != null && observedFingerprint != null &&
                ignoredFingerprint.hasSameContentAs(observedFingerprint)
            ) {
                BetaLogger.log("ReloadIfNewer", "skip_acknowledged_external path=${request.absolutePath}")
                return@launch
            }
            val content = observedContent
            val reloadedFingerprint = observedFingerprint
            val parsed = ContentUtil.parseFrontmatter(content)
            // If file has only frontmatter (empty body), try loading template.
            val effectiveContent = if (parsed.hasFrontmatter && parsed.body.isBlank()) {
                val tpl = loadTemplate()
                if (tpl.isNotEmpty()) tpl else content
            } else {
                content
            }
            val effectiveParsed = ContentUtil.parseFrontmatter(effectiveContent)
            val applied = synchronized(loadLock) {
                val current = EditorReloadSnapshot(
                    generation = loadGeneration,
                    target = _editorTargetRelativePath.value,
                    absolutePath = _todayPath.value,
                    lastLoadedMtime = _lastLoadedMtime,
                    lastLoadedFingerprint = _lastLoadedFingerprint,
                )
                if (!EditorReloadPolicy.canApply(request, current, mtime, reloadedFingerprint)) {
                    false
                } else {
                    _frontmatter.value = effectiveParsed.frontmatter
                    if (effectiveParsed.hasFrontmatter && _config.value.filterFrontmatter) {
                        _diaryContent.value = effectiveParsed.body
                    } else {
                        _diaryContent.value = effectiveContent
                    }
                    _lastLoadedMtime = mtime
                    _lastLoadedFingerprint = reloadedFingerprint
                    _isDirty.value = false
                    _editorConflict.value = null
                    ignoredExternalMtime = 0L
                    ignoredExternalFingerprint = null
                    true
                }
            }
            if (applied) {
                BetaLogger.log("ReloadIfNewer", "RELOADED | frontmatter_len=${effectiveParsed.frontmatter.length} body_len=${effectiveParsed.body.length} filtered=${_config.value.filterFrontmatter && effectiveParsed.hasFrontmatter}")
            } else {
                BetaLogger.log("ReloadIfNewer", "discarded_stale_reload generation=${request.generation} path=${request.absolutePath}")
            }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                runCatching { BetaLogger.logException("ReloadIfNewer", "reload_exception", error) }
            }
        }
    }

    private fun loadTemplate(cfg: DiaryConfig = _config.value): String {
        if (cfg.templatePath.isBlank()) {
            BetaLogger.log("LoadTemplate", "templatePath empty in config")
            return ""
        }
        val tplPath = VaultPathUtil.resolveTarget(cfg.vaultPath, cfg.templatePath)
            ?: cfg.templatePath
        val tplContent = when (val result = FileUtil.readResult(tplPath)) {
            is ReadResult.Success -> result.content
            else -> throw java.io.IOException("editor_template_unreadable")
        }
        if (tplContent.isEmpty()) {
            BetaLogger.log("LoadTemplate", "template file empty or not found path=" + tplPath)
        } else {
            BetaLogger.log("LoadTemplate", "loaded len=" + tplContent.length + " path=" + tplPath)
        }
        return tplContent
    }

    fun onContentChanged(newContent: String, forceUndoPoint: Boolean = false) {
        if (!_isLoaded.value || _editorLoadError.value != null) return
        if (newContent == _diaryContent.value) return
        saveUndoPoint(forceUndoPoint)
        _diaryContent.value = newContent
        synchronized(loadLock) {
            contentVersion += 1L
            _isDirty.value = true
        }
        autoSave?.trigger()
        BetaLogger.log("Edit", "content_changed length=${newContent.length}")
    }

    fun useDiskConflict() {
        val conflict = synchronized(loadLock) { _editorConflict.value } ?: return
        val parsed = ContentUtil.parseFrontmatter(conflict.externalContent)
        synchronized(loadLock) {
            if (_editorConflict.value != conflict) return
            _frontmatter.value = parsed.frontmatter
            _diaryContent.value = if (parsed.hasFrontmatter && _config.value.filterFrontmatter) {
                parsed.body
            } else {
                conflict.externalContent
            }
            _lastLoadedMtime = conflict.externalMtime
            _lastLoadedFingerprint = conflict.externalFingerprint ?: FileUtil.fingerprint(conflict.absolutePath)
            _isDirty.value = false
            _editorConflict.value = null
            ignoredExternalMtime = 0L
            ignoredExternalFingerprint = null
            contentVersion += 1L
            undoController.clear()
            _canUndo.value = false
            _canRedo.value = false
            autoSave?.cancel()
        }
        BetaLogger.log("ReloadIfNewer", "conflict_resolved resolution=external path=${conflict.absolutePath}")
    }

    fun keepLocalConflict() {
        val conflict = synchronized(loadLock) {
            val current = _editorConflict.value ?: return@synchronized null
            ignoredExternalMtime = maxOf(ignoredExternalMtime, current.externalMtime)
            ignoredExternalFingerprint = current.externalFingerprint
            _editorConflict.value = null
            current
        } ?: return
        BetaLogger.log("ReloadIfNewer", "conflict_resolved resolution=local path=${conflict.absolutePath}")
        saveNow()
    }

    /** Save the dirty editor buffer beside the externally changed file, then reload the disk copy. */
    suspend fun saveLocalConflictCopyAsync(): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        saveLocalConflictCopy()
    }

    fun saveLocalConflictCopy(): String? {
        val snapshot = synchronized(loadLock) {
            val conflict = _editorConflict.value ?: return@synchronized null
            val hasFm = _frontmatter.value.isNotEmpty() && config.value.filterFrontmatter
            val content = if (hasFm) {
                ContentUtil.reconstructWithFrontmatter(_frontmatter.value, _diaryContent.value)
            } else {
                _diaryContent.value
            }
            conflict.absolutePath to content
        } ?: return null
        val copyPath = conflictCopyPath(snapshot.first) ?: return null
        if (!FileUtil.write(copyPath, snapshot.second)) {
            BetaLogger.log("ReloadIfNewer", "conflict_copy_failed original=${snapshot.first} copy=$copyPath")
            return null
        }
        BetaLogger.log("ReloadIfNewer", "conflict_copy_saved original=${snapshot.first} copy=$copyPath")
        useDiskConflict()
        return copyPath
    }

    private fun conflictCopyPath(path: String): String? {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        if (SafVirtualPath.isSafPath(path)) {
            val parsed = SafVirtualPath.parse(path) ?: return null
            val leaf = parsed.relativePath.substringAfterLast('/').ifBlank { return null }
            val parent = parsed.relativePath.substringBeforeLast('/', "")
            val base = leaf.substringBeforeLast('.', leaf)
            repeat(100) { index ->
                val suffix = if (index == 0) "" else "-$index"
                val relative = listOf(parent, "$base.quickdaily-conflict-$stamp$suffix.md")
                    .filter(String::isNotBlank)
                    .joinToString("/")
                val candidate = SafVirtualPath.join(parsed.rootPath, relative) ?: return null
                if (!FileUtil.exists(candidate)) return candidate
            }
            return null
        }
        val file = File(path)
        val base = file.nameWithoutExtension
        repeat(100) { index ->
            val suffix = if (index == 0) "" else "-$index"
            val candidate = File(file.parentFile, "$base.quickdaily-conflict-$stamp$suffix.${file.extension.ifBlank { "md" }}")
            if (!candidate.exists()) return candidate.path
        }
        return null
    }

    private fun readEditorConflict(path: String, mtime: Long, fingerprint: FileFingerprint?): EditorConflict? {
        val snapshot = FileUtil.readStableSnapshot(path)
        return when (val result = snapshot.result) {
            is ReadResult.Success -> EditorConflict(
                absolutePath = path,
                externalContent = result.content,
                externalMtime = snapshot.fingerprint?.lastModified ?: mtime,
                externalFingerprint = snapshot.fingerprint ?: fingerprint,
            )
            ReadResult.NotFound -> EditorConflict(
                absolutePath = path,
                externalContent = "",
                externalMtime = 0L,
                externalFingerprint = snapshot.fingerprint ?: fingerprint ?: FileFingerprint(false, 0L, "", 0L),
            ).also {
                BetaLogger.log("ReloadIfNewer", "conflict_detected external_file_missing path=$path")
            }
            else -> {
                BetaLogger.log("ReloadIfNewer", "conflict_read_failed path=$path")
                null
            }
        }
    }

    // ── Undo/Redo helpers ──────────────────────────────────

    fun saveUndoPoint(force: Boolean = false) {
        synchronized(loadLock) {
            undoController.recordUndoPoint(_diaryContent.value, force)
            _canUndo.value = undoController.canUndo
            _canRedo.value = undoController.canRedo
        }
    }

    fun undo() {
        val transition = synchronized(loadLock) {
            undoController.undo(
                isLoaded = _isLoaded.value,
                hasLoadError = _editorLoadError.value != null,
                currentContent = _diaryContent.value,
                currentVersion = contentVersion,
            )?.also { result ->
                _diaryContent.value = result.content
                contentVersion = result.nextVersion
                _isDirty.value = result.isDirty
                _canUndo.value = result.canUndo
                _canRedo.value = result.canRedo
            }
        } ?: return
        autoSave?.trigger()
        BetaLogger.log("Undo", "restored_len=${transition.content.length} remaining=${transition.remainingCount}")
    }

    fun redo() {
        val transition = synchronized(loadLock) {
            undoController.redo(
                isLoaded = _isLoaded.value,
                hasLoadError = _editorLoadError.value != null,
                currentContent = _diaryContent.value,
                currentVersion = contentVersion,
            )?.also { result ->
                _diaryContent.value = result.content
                contentVersion = result.nextVersion
                _isDirty.value = result.isDirty
                _canUndo.value = result.canUndo
                _canRedo.value = result.canRedo
            }
        } ?: return
        autoSave?.trigger()
        BetaLogger.log("Redo", "restored_len=${transition.content.length} remaining=${transition.remainingCount}")
    }

    fun scanTags() {
        val path = _config.value.vaultPath
        if (path.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.quickdaily.util.TagScanner.getTags(path)
            _tags.value = result
            BetaLogger.log("ScanTags", "found ${result.size} tags")
        }
    }

    fun refreshTags() {
        com.quickdaily.util.TagScanner.invalidateCache()
        scanTags()
    }

    fun saveNow(force: Boolean = false, onComplete: ((Boolean) -> Unit)? = null) {
        if (!_isLoaded.value || _editorLoadError.value != null) {
            _lastSaveFailure.value = _editorLoadError.value
            onComplete?.invoke(false)
            return
        }
        var immediateResult: Boolean? = null
        val snapshot = synchronized(loadLock) {
            val path = _todayPath.value
            val content = _diaryContent.value
            if (!_isDirty.value && !force) {
                BetaLogger.log("SaveNow", "skip saving clean content path=$path")
                immediateResult = true
                return@synchronized null
            }
            if (!_isDirty.value) {
                BetaLogger.log("SaveNow", "force requested but content is already clean path=$path")
                immediateResult = true
                return@synchronized null
            }
            if (path.isBlank() || _editorConflict.value != null) {
                if (_editorConflict.value != null) {
                    BetaLogger.log("SaveNow", "blocked_by_pending_conflict path=$path")
                }
                immediateResult = false
                return@synchronized null
            }
            val hasFm = _frontmatter.value.isNotEmpty() && config.value.filterFrontmatter
            val saveContent = if (hasFm) {
                ContentUtil.reconstructWithFrontmatter(_frontmatter.value, content)
            } else {
                content
            }
            EditorSaveSnapshot(
                path = path,
                saveContent = saveContent,
                isEmptyBody = content.isEmpty(),
                contentVersion = contentVersion,
                lastLoadedMtime = _lastLoadedMtime,
                lastLoadedFingerprint = _lastLoadedFingerprint,
                ignoredExternalMtime = ignoredExternalMtime,
                ignoredExternalFingerprint = ignoredExternalFingerprint,
            )
        } ?: run {
            immediateResult?.let { result -> onComplete?.invoke(result) }
            return
        }

        BetaLogger.log(
            "SaveNow",
            "body_len=${snapshot.saveContent.length} path=${snapshot.path} " +
                "last_loaded_mtime=${snapshot.lastLoadedMtime} saving_len=${snapshot.saveContent.length}",
        )
        appScope.launch(Dispatchers.IO) {
            val mutationGuard = FileUtil.acquirePathMutation(snapshot.path)
            var completionResult = false
            try {
            val snapshotStillCurrent = synchronized(loadLock) {
                _todayPath.value == snapshot.path &&
                    _isDirty.value &&
                    contentVersion == snapshot.contentVersion
            }
            if (!snapshotStillCurrent) {
                BetaLogger.log("SaveNow", "skip stale snapshot path=${snapshot.path}")
                return@launch
            }
            if (snapshot.isEmptyBody && !FileUtil.exists(snapshot.path)) {
                BetaLogger.log("SaveNow", "skip saving empty content for new file")
                return@launch
            }
            val observedMtime = FileUtil.lastModified(snapshot.path)
            val observedFingerprint = FileUtil.fingerprint(snapshot.path)
            if (observedFingerprint == null) {
                _lastSaveFailure.value = UiText.Resource(R.string.qd_editor_save_failed_generic)
                BetaLogger.log("SaveNow", "blocked_by_unavailable_fingerprint path=${snapshot.path}")
                return@launch
            }
            val conflictNeeded = synchronized(loadLock) {
                EditorConflictPolicy.shouldPrompt(
                    isDirty = _isDirty.value,
                    observedMtime = observedMtime,
                    lastLoadedMtime = snapshot.lastLoadedMtime,
                    ignoredExternalMtime = snapshot.ignoredExternalMtime,
                    observedFingerprint = observedFingerprint,
                    lastLoadedFingerprint = snapshot.lastLoadedFingerprint,
                    ignoredExternalFingerprint = snapshot.ignoredExternalFingerprint,
                )
            }
            if (conflictNeeded) {
                readEditorConflict(snapshot.path, observedMtime, observedFingerprint)?.let { conflict ->
                    synchronized(loadLock) {
                        if (_todayPath.value == snapshot.path && _isDirty.value) {
                            _editorConflict.value = conflict
                        }
                    }
                    BetaLogger.log("SaveNow", "blocked_by_external_update path=${snapshot.path}")
                }
                return@launch
            }

            val saveResult = FileUtil.saveTextResult(
                path = snapshot.path,
                content = snapshot.saveContent,
                expectedFingerprint = snapshot.ignoredExternalFingerprint
                    ?: snapshot.lastLoadedFingerprint
                    ?: observedFingerprint,
            )
            val writeSucceeded = saveResult.succeeded
            _lastSaveFailure.value = if (writeSucceeded) null else saveResult.failureMessage()
            val writtenFingerprint = saveResult.after ?: if (writeSucceeded) FileUtil.fingerprint(snapshot.path) else null
            val writtenMtime = writtenFingerprint?.lastModified ?: if (writeSucceeded) FileUtil.lastModified(snapshot.path) else 0L
            BetaLogger.log(
                "SaveNow",
                "coordinated_save status=${saveResult.status} stage=${saveResult.stage} " +
                    "backend=${VaultStoragePrefs.current(app).backend} targetKey=${saveResult.targetKey} " +
                    "observedSha256=${observedFingerprint.sha256} writtenSha256=${writtenFingerprint?.sha256.orEmpty()}",
            )
            if (saveResult.status == com.quickdaily.util.FileSaveStatus.CONFLICT) {
                readEditorConflict(snapshot.path, observedMtime, observedFingerprint)?.let { conflict ->
                    synchronized(loadLock) {
                        if (_todayPath.value == snapshot.path && _isDirty.value) {
                            _editorConflict.value = conflict
                        }
                    }
                }
            }
            synchronized(loadLock) {
                if (writeSucceeded && _todayPath.value == snapshot.path) {
                    _lastLoadedMtime = writtenMtime
                    _lastLoadedFingerprint = writtenFingerprint
                    ignoredExternalMtime = 0L
                    ignoredExternalFingerprint = null
                    if (EditorConflictPolicy.canClearDirty(
                            writeSucceeded = true,
                            savedVersion = snapshot.contentVersion,
                            currentVersion = contentVersion,
                        )
                    ) {
                        _isDirty.value = false
                    }
                    completionResult = contentVersion == snapshot.contentVersion
                }
            }
            if (writeSucceeded) {
                viewModelScope.launch {
                    if (deferredConfigReload && !_isDirty.value) {
                        deferredConfigReload = false
                        loadEditorTarget(_editorTargetRelativePath.value)
                    }
                }
                WidgetRefreshHelper.refreshAll(app)
                BetaLogger.log("SaveNow", "written_ok targetKey=${saveResult.targetKey}")
            } else {
                BetaLogger.log(
                    "SaveNow",
                    "write_failed status=${saveResult.status} stage=${saveResult.stage} targetKey=${saveResult.targetKey}",
                )
            }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                _lastSaveFailure.value = error.saveFailureMessage()
                runCatching { BetaLogger.logException("SaveNow", "save_exception path=${snapshot.path}", error) }
            } finally {
                mutationGuard.close()
                onComplete?.let { callback -> viewModelScope.launch { callback(completionResult) } }
            }
        }
    }
}

private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullBlank(): String? =
    if (this.isString) {
        content.takeIf { it.isNotBlank() }
    } else {
        content.takeIf { it.isNotBlank() }
    }
