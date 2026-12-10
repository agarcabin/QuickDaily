package com.quickdaily

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.quickdaily.ui.EditorScreen
import com.quickdaily.ui.OnboardingScreen
import com.quickdaily.ui.SettingsScreen
import com.quickdaily.ui.VaultUpgradeDialog
import com.quickdaily.ui.theme.QuickDailyTheme
import com.quickdaily.ui.theme.rememberQuickDailyMotionPolicy
import com.quickdaily.util.ImageUtil
import com.quickdaily.util.DiaryAppendUtil
import com.quickdaily.util.VaultBackend
import com.quickdaily.util.VaultPathUtil
import com.quickdaily.util.VaultStoragePrefs
import com.quickdaily.BetaLogger
import com.quickdaily.TaskWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : LocalizedComponentActivity() {

    companion object {
        const val EXTRA_REQUEST_FLOATING_PERMISSION = "request_floating_permission"
        const val EXTRA_EDITOR_RELATIVE_PATH = "editor_relative_path"
        private const val STATE_SCREEN = "main_screen"

        fun editorIntent(context: android.content.Context, targetRelativePath: String?): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_EDITOR_RELATIVE_PATH, targetRelativePath.orEmpty())
            }
    }

    private lateinit var appState: AppState
    private var mainNavigator: Navigator? = null
    var externalLaunching = false  // SAF/权限等外部 Activity 启动中
    private var awaitingFloatingPermission = false
    private var floatingPermissionPromptShown = false
    private var floatingPermissionRetried = false

    private val manageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // 从系统设置返回后刷新状态
        recreate()
    }

    private val upgradeVaultPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val path = VaultStoragePrefs.localPathForTree(uri)
            if (path != null) appState.reconnectLegacyVault(path)
            else android.widget.Toast.makeText(this, getString(R.string.qd_vault_local_unavailable), android.widget.Toast.LENGTH_LONG).show()
        }
        appState.preferLocalVault(forcePrompt = true)
    }

    private val upgradeStoragePermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        appState.preferLocalVault(forcePrompt = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        BetaLogger.init(this)

        BetaLogger.log("Lifecycle", "onCreate")
        appState = ViewModelProvider(this)[AppState::class.java]
        OnboardingStore.initialize(this)
        if (intent.hasExtra(EXTRA_EDITOR_RELATIVE_PATH)) {
            appState.loadEditorTarget(intent.getStringExtra(EXTRA_EDITOR_RELATIVE_PATH))
        }
        val firstLaunch = appState.config.value.vaultPath.isBlank()
        val showOnboarding = OnboardingStore.shouldShow(this)
        val restoredScreen = savedInstanceState?.getString(STATE_SCREEN)
            ?.let { savedName -> runCatching { Screen.valueOf(savedName) }.getOrNull() }
        awaitingFloatingPermission = intent.getBooleanExtra(EXTRA_REQUEST_FLOATING_PERMISSION, false)

        // 标准桌面/侧边栏入口默认进入速记。首次安装、仓库未配置或存储不可用时，
        // 保留完整首页作为降级入口，避免速记打开后无法保存内容。
        if (shouldOpenQuickNote(intent) && launchQuickNoteFromLauncher()) {
            return
        }

        // 处理分享意图（冷启动时走这里）
        if (showOnboarding && (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE)) {
            android.widget.Toast.makeText(this, getString(R.string.qd_main_share_setup_required), android.widget.Toast.LENGTH_LONG).show()
        } else {
            handleShareIntent(intent)
        }

        setContent {
            QuickDailyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    val navigator = remember {
                        Navigator(showOnboarding, firstLaunch, restoredScreen).also { mainNavigator = it }
                    }
                    val motionPolicy = rememberQuickDailyMotionPolicy()
                    val vaultUpgrade by appState.vaultUpgrade.collectAsStateWithLifecycle()
                    if (!showOnboarding && navigator.screen != Screen.SETTINGS) {
                        vaultUpgrade?.let { state ->
                            VaultUpgradeDialog(state,
                                onGrantAccess = {
                                    appState.pauseVaultUpgradePrompt()
                                    externalLaunching = true
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) requestManageStorage()
                                    else upgradeStoragePermission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                                },
                                onReselect = {
                                    appState.pauseVaultUpgradePrompt()
                                    externalLaunching = true
                                    upgradeVaultPicker.launch(null)
                                },
                                onDismiss = appState::dismissVaultUpgrade,
                            )
                        }
                    }
                    val reducedMotion = motionPolicy.reducedMotion
                    val firstLaunchEntrance = remember(firstLaunch) {
                        MutableTransitionState(!firstLaunch).apply { targetState = true }
                    }
                    AnimatedVisibility(
                        modifier = Modifier.fillMaxSize(),
                        visibleState = firstLaunchEntrance,
                        enter = if (reducedMotion) EnterTransition.None else {
                            slideInHorizontally(
                                animationSpec = motionPolicy.spatialSpec(),
                                initialOffsetX = { it },
                            ) + fadeIn(animationSpec = motionPolicy.effectSpec())
                        },
                        label = "settingsInitialEntrance",
                    ) {
                        AnimatedContent(
                            modifier = Modifier.fillMaxSize(),
                        targetState = navigator.screen,
                        contentKey = { it },
                        transitionSpec = {
                            if (reducedMotion) {
                                ContentTransform(EnterTransition.None, ExitTransition.None)
                            } else if (targetState == Screen.SETTINGS) {
                                (slideIntoContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.Left,
                                    animationSpec = motionPolicy.spatialSpec(),
                                ) + fadeIn(animationSpec = motionPolicy.effectSpec())) togetherWith
                                    (slideOutOfContainer(
                                        towards = AnimatedContentTransitionScope.SlideDirection.Left,
                                        animationSpec = motionPolicy.spatialSpec(),
                                    ) + fadeOut(animationSpec = motionPolicy.effectSpec()))
                            } else {
                                (slideIntoContainer(
                                    towards = AnimatedContentTransitionScope.SlideDirection.Right,
                                    animationSpec = motionPolicy.spatialSpec(),
                                ) + fadeIn(animationSpec = motionPolicy.effectSpec())) togetherWith
                                    (slideOutOfContainer(
                                        towards = AnimatedContentTransitionScope.SlideDirection.Right,
                                        animationSpec = motionPolicy.spatialSpec(),
                                    ) + fadeOut(animationSpec = motionPolicy.effectSpec()))
                            }.using(SizeTransform(clip = false))
                        },
                        label = "settingsNavigation",
                        ) { screen ->
                            when (screen) {
                                Screen.ONBOARDING -> OnboardingScreen(
                                    appState = appState,
                                    onFinished = {
                                        // The onboarding flow can be the first
                                        // place that writes the Vault config.
                                        // Start today's load explicitly so the
                                        // editor is never left on its initial
                                        // empty StateFlow after the transition.
                                        appState.loadToday()
                                        navigator.screen = Screen.EDITOR
                                    },
                                    onExternalLaunch = { externalLaunching = true },
                                )
                                Screen.EDITOR -> EditorScreen(
                                    appState = appState,
                                    onSettingsClick = { navigator.screen = Screen.SETTINGS },
                                    onExternalLaunch = { externalLaunching = true }
                                )
                                Screen.SETTINGS -> SettingsScreen(
                                    appState = appState,
                                    onBack = { navigator.screen = Screen.EDITOR },
                                    onExternalLaunch = { externalLaunching = true },
                                    onRestartOnboarding = {
                                        SponsorReadState.resetAll(this@MainActivity)
                                        OnboardingStore.restart(this@MainActivity)
                                        navigator.screen = Screen.ONBOARDING
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        // 权限检查延迟到 UI 首帧之后，不阻塞冷启动
        window.decorView.post {
            if (!showOnboarding) {
                checkPermissions()
                maybeShowFloatingPermissionPrompt()
            }
        }

        // 启动时自动检查更新
        if (appState.config.value.autoCheckUpdate) {
            lifecycleScope.launch {
                val result = com.quickdaily.util.UpdateChecker.checkUpdate(currentVersion = BuildConfig.VERSION_NAME, context = this@MainActivity)
                when (result) {
                    is com.quickdaily.util.UpdateResult.UpdateAvailable -> {
                        runOnUiThread {
                            android.widget.Toast.makeText(
                                this@MainActivity,
                                getString(R.string.qd_main_new_version, result.info.version),
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    com.quickdaily.util.UpdateResult.UpToDate -> {
                        // 静默，不打扰用户
                    }
                    is com.quickdaily.util.UpdateResult.Failed -> {
                        // 静默失败，不打扰用户（仅在用户主动检查时才显示错误）
                    }
                    else -> {}
                }
            }
        }
    }

    /**
     * singleTask 启动模式下，app 已在后台运行时再次被分享 Intent 拉起，
     * 系统会复用现有 Activity 实例并走 onNewIntent()，而不会走 onCreate()。
     * 必须在此处处理分享，否则有后台时分享内容会丢失。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        BetaLogger.log("Lifecycle", "onNewIntent: ${intent.action}")
        if (intent.hasExtra(EXTRA_EDITOR_RELATIVE_PATH)) {
            appState.loadEditorTarget(intent.getStringExtra(EXTRA_EDITOR_RELATIVE_PATH))
            mainNavigator?.screen = Screen.EDITOR
        }
        if (intent.getBooleanExtra(EXTRA_REQUEST_FLOATING_PERMISSION, false)) {
            awaitingFloatingPermission = true
            floatingPermissionPromptShown = false
            floatingPermissionRetried = false
        }
        if (shouldOpenQuickNote(intent) && launchQuickNoteFromLauncher()) {
            return
        }
        if (OnboardingStore.shouldShow(this) && (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE)) {
            android.widget.Toast.makeText(this, getString(R.string.qd_main_share_setup_required), android.widget.Toast.LENGTH_LONG).show()
        } else {
            handleShareIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        mainNavigator?.screen?.name?.let { outState.putString(STATE_SCREEN, it) }
        super.onSaveInstanceState(outState)
    }

    private fun handleShareIntent(intent: Intent) {
        val payload = SharedPayloadParser.parse(this, intent) ?: return
        when {
            payload.documents.isNotEmpty() -> saveSharedDocumentsToDiary(payload.text, payload.documents)
            payload.images.isNotEmpty() -> {
                payload.text?.let(::saveSharedTextToDiary)
                saveSharedImagesToDiary(payload.images)
            }
            payload.text != null -> saveSharedTextToDiary(payload.text)
        }
    }

    private fun saveSharedDocumentsToDiary(text: String?, uris: List<Uri>) {
        val vaultPath = VaultStoragePrefs.current(this).rootPath
        if (vaultPath.isBlank() || !hasStorageAccess()) {
            android.widget.Toast.makeText(this, getString(R.string.qd_main_share_setup_required), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val shareRules = ObsidianConfigSync.rules(this, vaultPath)
        lifecycleScope.launch(Dispatchers.IO) {
            val result = SharedDocumentImporter.import(
                context = this@MainActivity,
                uris = uris,
                vaultPath = vaultPath,
                storagePath = shareRules.attachmentFolder,
                rules = shareRules,
            )
            if (result.links.isEmpty()) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_shared_file_save_failed), android.widget.Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val saved = appendSharedBlockToDiary(text, result.links, vaultPath, shareRules)
            withContext(Dispatchers.Main) {
                if (saved) {
                    android.widget.Toast.makeText(
                        this@MainActivity,
                        getString(R.string.qd_main_shared_files_saved, result.links.size, result.total),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                } else {
                    android.widget.Toast.makeText(
                        this@MainActivity,
                        getString(R.string.qd_main_shared_file_save_failed),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun appendSharedBlockToDiary(
        text: String?,
        links: List<String>,
        vaultPath: String = VaultStoragePrefs.current(this).rootPath,
        shareRules: ObsidianRules = ObsidianConfigSync.rules(this, vaultPath),
    ): Boolean {
        val prefs = getSharedPreferences("QuickDaily", 0)
        val diaryFolder = shareRules.diaryFolder
        val dateFormat = shareRules.dateFormat
        val timestampFormat = prefs.getString("timestamp_format", "list_time").orEmpty()
        val anchor = prefs.getString("anchor_text", "").orEmpty().trim()
        val addAnchorIfMissing = prefs.getBoolean("add_anchor_if_missing", true)
        val timestampOrder = prefs.getString("timestamp_order", "above").orEmpty()
        val path = VaultPathUtil.resolve(vaultPath, VaultPathUtil.dailyRelativePath(diaryFolder, com.quickdaily.util.DateUtil.todayStr(dateFormat)))
            ?: return false
        val lines = buildList {
            text?.takeIf(String::isNotBlank)?.let { value ->
                add(SharedDiaryAppendPolicy.formatSharedTextLine(value, timestampFormat))
            }
            addAll(links)
        }
        if (lines.isEmpty()) return false
        val mutationGuard = com.quickdaily.util.FileUtil.acquirePathMutation(path)
        val saved = try {
            val initialFingerprint = com.quickdaily.util.FileUtil.fingerprint(path)
                ?: return false
            val existing = when (val read = com.quickdaily.util.FileUtil.readResult(path)) {
                is com.quickdaily.util.ReadResult.Success -> read.content
                com.quickdaily.util.ReadResult.NotFound -> ""
                is com.quickdaily.util.ReadResult.Error -> return false
            }
            val parsedExisting = com.quickdaily.util.ContentUtil.parseFrontmatter(existing)
            val templateContent = if (existing.isEmpty() || (parsedExisting.hasFrontmatter && parsedExisting.body.isBlank())) {
                val template = shareRules.templatePath
                if (template.isNotBlank()) {
                    val templatePath = VaultPathUtil.resolveTarget(vaultPath, template) ?: template
                    com.quickdaily.util.FileUtil.readOrNull(templatePath)
                } else null
            } else null
            val saveContent = SharedDiaryAppendPolicy.buildAppendedContent(
                existing = existing,
                templateContent = templateContent,
                lines = lines,
                anchor = anchor,
                addAnchorIfMissing = addAnchorIfMissing,
                timestampOrder = timestampOrder,
            )
            com.quickdaily.util.FileUtil.saveTextResult(
                path,
                saveContent,
                expectedFingerprint = initialFingerprint,
            ).succeeded
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            BetaLogger.logException("Share", "append_shared_block_failed path=$path", e)
            false
        } finally {
            mutationGuard.close()
        }
        if (saved) {
            WidgetRefreshHelper.refreshAll(this)
            if (::appState.isInitialized) appState.reloadIfNewerOnDisk()
        }
        return saved
    }

    private fun saveSharedTextToDiary(text: String) {
        val vaultPath = VaultStoragePrefs.current(this).rootPath
        if (vaultPath.isBlank()) {
            android.widget.Toast.makeText(this, getString(R.string.qd_main_vault_required), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val shareRules = ObsidianConfigSync.rules(this, vaultPath)
        lifecycleScope.launch(Dispatchers.IO) {
            val saved = appendSharedBlockToDiary(text, emptyList(), vaultPath, shareRules)
            withContext(Dispatchers.Main) {
                if (saved) {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_shared_saved), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_shared_file_save_failed), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * 保存分享的图片到日记。
     * 将图片复制到 vault，然后在日记中插入 Markdown 图片引用。
     */
    private fun saveSharedImagesToDiary(uris: List<Uri>) {
        val prefs = getSharedPreferences("QuickDaily", 0)
        val vaultPath = VaultStoragePrefs.current(this).rootPath
        if (vaultPath.isBlank()) {
            android.widget.Toast.makeText(this, getString(R.string.qd_main_vault_required), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val storagePath = prefs.getString("image_storage_path", "") ?: ""
        val namingFormat = prefs.getString("image_naming_format", "timestamp_original") ?: "timestamp_original"
        val linkFormat = prefs.getString("image_link_format", "described") ?: "described"
        val customNamingFormat = prefs.getString("image_custom_naming_format", "") ?: ""
        val shareRules = ObsidianConfigSync.rules(this, vaultPath)
        val diaryFolder = shareRules.diaryFolder
        val dateFormat = shareRules.dateFormat
        lifecycleScope.launch(Dispatchers.IO) {
            val d = com.quickdaily.util.DateUtil.todayStr(dateFormat)
            val path = VaultPathUtil.resolve(vaultPath, VaultPathUtil.dailyRelativePath(diaryFolder, d))
            if (path == null) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_copy_image_failed), android.widget.Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val links = ImageUtil.processImages(
                this@MainActivity,
                uris,
                vaultPath,
                storagePath,
                namingFormat,
                linkFormat,
                customNamingFormat,
                sourceNote = ObsidianConfigSync.sourceNote(this@MainActivity, vaultPath, path, shareRules),
                rules = shareRules,
            )
            if (links.isEmpty()) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_copy_image_failed), android.widget.Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val saved = appendSharedBlockToDiary(null, links, vaultPath, shareRules)
            withContext(Dispatchers.Main) {
                if (saved) {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_images_saved, links.size), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.qd_main_shared_file_save_failed), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun shouldOpenQuickNote(intent: Intent?): Boolean {
        if (VaultStoragePrefs.needsLegacyUpgrade(this)) return false
        return QuickLaunchPolicy.shouldOpenQuickNote(
            action = intent?.action,
            categories = intent?.categories,
            vaultPath = appState.config.value.vaultPath,
            hasStorageAccess = hasStorageAccess(),
            homeEntryMode = appState.config.value.homeEntryMode,
        )
    }

    private fun hasStorageAccess(): Boolean {
        if (VaultStoragePrefs.current(this).backend == VaultBackend.SAF) {
            return VaultStoragePrefs.hasPersistedSafGrant(this)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun launchQuickNoteFromLauncher(): Boolean {
        return try {
            val systemSidebarSupport = FloatingNoteEntryPolicy.isSystemSidebarSupportEnabled(this)
            if (!systemSidebarSupport) {
                BetaLogger.log("FloatingNote/Launch", "main launcher legacy activity path")
                FloatingNoteEntryPolicy.launchLegacyEditor(this, FloatingNoteSource.DESKTOP_LAUNCHER)
                finishAndRemoveTask()
                return true
            }

            val overlayAllowed = Settings.canDrawOverlays(this)
            val request = FloatingNoteRequest(
                source = FloatingNoteSource.DESKTOP_LAUNCHER,
                returnToHomeAfterClose = false
            )
            if (!QuickLaunchPolicy.shouldUseSystemOverlay(systemSidebarSupport, overlayAllowed) ||
                !FloatingNoteControllerProvider.forContext(this).showOrFocus(request)
            ) {
                awaitingFloatingPermission = true
                maybeShowFloatingPermissionPrompt()
                return false
            }
            BetaLogger.log("FloatingNote/Launch", "main launcher overlay requested")
            // 直接从桌面/侧边栏速录后，关闭速录应回到原来的系统界面，
            // 而不是回到一个被动留在后台的首页任务。
            finishAndRemoveTask()
            true
        } catch (e: Exception) {
            BetaLogger.log("Launch", "launcher -> NoteEditActivity failed=${e.javaClass.simpleName}")
            false
        }
    }

    private fun checkPermissions() {
        val storage = VaultStoragePrefs.current(this)
        if (storage.backend == VaultBackend.SAF) {
            if (!VaultStoragePrefs.hasPersistedSafGrant(this)) {
                android.widget.Toast.makeText(
                    this,
                    getString(
                        R.string.qd_main_validation_reselect,
                        getString(R.string.qd_vault_saf_not_readable),
                    ),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            return
        }
        if (VaultStoragePrefs.isLegacyHomePath(storage.rootPath)) {
            android.widget.Toast.makeText(
                this,
                getString(R.string.qd_main_legacy_path),
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!hasStorageAccess()) {
                requestManageStorage()
                return
            }
        } else {
            // Android 10 及以下仍需运行时申请存储权限
            if (!hasStorageAccess()) {
                requestPermissions(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ), 0
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::appState.isInitialized) appState.refreshObsidianConfig()
        appState.preferLocalVault()
        BetaLogger.log("Lifecycle", "onResume")
        com.quickdaily.QuickDailyReadWidget.scheduleMidnightRefresh(this)
        com.quickdaily.TaskWidget.scheduleMidnightRefresh(this)
        externalLaunching = false
       if (::appState.isInitialized) {
           // 仅当文件比内存新时才重读，避免覆盖用户未保存的编辑
           // （saveNow 异步执行，可能尚未完成；盲目 loadToday 会丢失编辑）
           appState.reloadIfNewerOnDisk()
            // 刷新所有小部件确保最新内容
            WidgetRefreshHelper.refreshAll(this)
       }
        if (awaitingFloatingPermission) {
            if (android.provider.Settings.canDrawOverlays(this) && !floatingPermissionRetried) {
                floatingPermissionRetried = true
                awaitingFloatingPermission = false
                FloatingNoteControllerProvider.forContext(this).showOrFocus(
                    FloatingNoteRequest(
                        source = FloatingNoteSource.DESKTOP_LAUNCHER,
                        returnToHomeAfterClose = true
                    )
                )
            } else {
                maybeShowFloatingPermissionPrompt()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        BetaLogger.log("Lifecycle", "onPause")
    }

    override fun onStop() {
        super.onStop()
        if (EditorLifecycleRefreshPolicy.shouldRefreshOn(Lifecycle.Event.ON_STOP) && ::appState.isInitialized) {
            BetaLogger.log("Lifecycle", "onStop editor_refresh_wait_for_save")
            appState.saveNow {
                BetaLogger.log("Lifecycle", "onStop editor_refresh_after_save")
                WidgetRefreshHelper.refreshAll(applicationContext)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // OEM launchers also call this when an in-app Activity (such as the cropper)
        // starts. Ending the task here makes a successful crop look like a crash.
        BetaLogger.log("Lifecycle", "onUserLeaveHint externalLaunching=$externalLaunching; saving without finishing task")
        if (::appState.isInitialized) appState.saveNow()
    }

    private fun requestManageStorage() {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName")
        )
        manageStorageLauncher.launch(intent)
    }

    private fun maybeShowFloatingPermissionPrompt() {
        if (!awaitingFloatingPermission || floatingPermissionPromptShown) return
        if (!hasStorageAccess()) return
        if (android.provider.Settings.canDrawOverlays(this)) {
            return
        }
        floatingPermissionPromptShown = true
        android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.qd_main_overlay_permission_title))
            .setMessage(getString(R.string.qd_main_overlay_permission_message))
            .setPositiveButton(getString(R.string.qd_main_overlay_permission_grant)) { _, _ ->
                externalLaunching = true
                startActivity(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ))
            }
            .setNegativeButton(getString(R.string.qd_main_overlay_permission_later)) { _, _ -> awaitingFloatingPermission = false }
            .setOnDismissListener { BetaLogger.log("FloatingNote/Permission", "prompt dismissed") }
            .show()
    }
}

// ── Simple Navigator ──────────────────────────────────────

enum class Screen { ONBOARDING, EDITOR, SETTINGS }

class Navigator(
    showOnboarding: Boolean,
    firstLaunch: Boolean,
    restoredScreen: Screen? = null,
) {
    var screen by androidx.compose.runtime.mutableStateOf(
        restoredScreen ?: when {
            showOnboarding -> Screen.ONBOARDING
            firstLaunch -> Screen.SETTINGS
            else -> Screen.EDITOR
        },
    )
}
