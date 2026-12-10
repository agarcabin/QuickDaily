# QuickDaily 2.0.3 修复与验证记录

- **日期**：2026-12-10
- **分支**：`release/2.0.3`
- **基线**：`origin/codex/saf-settings-changelog`（`53d629670eb5a3a8134f97e816f06e6d96d9fbaf`，`2.0.2 / 89`）
- **目标版本**：`2.0.3` / `versionCode = 90`

## 修复落地清单（P0 10 项 + P1 7 项）

| 编号 | 范围 | 落地摘要 |
|---|---|---|
| P0-1 | `AppState.kt` | 引入 `EditorUndoController`；`undo()`/`redo()` 校验加载状态与错误并在 `loadLock` 内递增 `contentVersion`、置 `_isDirty = true` |
| P0-2 | `SettingsScreen.kt` | 引入 `SettingsVaultPathPolicy` 区分持久化权威 `vaultPath` 与展示路径，SAF 本地目录直接返回不再被降级覆写为 `FILE` |
| P0-3 | `FileUtil.kt` / `VaultStorage.kt` / `AppState.kt` / `SaveFailureMessage.kt` | `readResult` SAF 分支捕获异常返回 `ReadResult.Error`；元数据与指纹 SAF 调用安全兜底；`reloadIfNewerOnDisk` / `saveNow` 补异常处理与 `_lastSaveFailure` 映射；`saveNow` 空文件检测下沉至 `Dispatchers.IO` |
| P0-4 | `NoteEditActivity.kt` | 提取 `NoteEditTitlePolicy`，去除全屏标题多余反斜杠并统一使用 `R.string.qd_editor_quick_capture_suffix` |
| P0-5 | `FloatingNoteService.kt` / `UpdateChecker.kt` | 改用 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` 并修正缩进，`:app:lintDebug` 达 0 Error |
| P0-6 | `ImageUtil.kt` / `SharedDocumentSupport.kt` / `ObsidianRules.kt` / `FloatingNoteSaveUseCase.kt` / `EditorMediaUtil.kt` / `EditorScreen.kt` | 非同源冲突自动探测 `_1`..`_99` 后缀；统一默认命名 `timestamp_original`；清洗 `#|[]^` 并新增 `ObsidianLinkPolicy.safeLink` 兜底 |
| P0-7 | `MainActivity.kt` / `SharedDiaryAppendPolicy.kt` | 三条分享链路迁入 `Dispatchers.IO`；`appendSharedBlockToDiary` 返回 `Boolean` 消除双 Toast；统一模板 frontmatter 重解析、锚点处理、默认偏好值与 `reloadIfNewerOnDisk()` |
| P0-8 | `WikilinkIndexRepository.kt` | 引入 `WikilinkIndexCoordinator`，重抛 `CancellationException` 并以递增 `generation` 防止旧扫描覆盖新仓库 |
| P0-9 | `FloatingNotePickerActivity.kt` / `EditorMediaUtil.kt` | 选图与拍照补传 `activeTargetPath`；拍照失败提示修正为 `R.string.qd_editor_image_save_failed` |
| P0-10 | `MdRenderer.kt` / `BoundedWidgetLoader.kt` | 新增 `MdLine.Ordered` 保留有序列表序号（兼容空格与 Tab）；改用有界队列防多图并发拒绝；避免 `known` 刷新清图闪烁；两段式 `inJustDecodeBounds` + `inSampleSize` 降采样（长边 ≤ 1920px） |
| P1-1 | `UpdateChecker.kt` | `onProgress` 切回主线程，重抛 `CancellationException`，强化 `isNewerVersion`（空白、`v`/`V`、预发布后缀比较） |
| P1-2 | `FloatingNoteModels.kt` / `FloatingNoteService.kt` | `FloatingNoteAppearance.refresh()` 改用 `runCatching { startService(...) }`；无悬浮窗时 `ACTION_REFRESH_APPEARANCE` 调用 `stopSelf()` |
| P1-3 | `BetaLogger.kt` | 替换 `SimpleDateFormat` 为线程安全 `java.time.format.DateTimeFormatter` |
| P1-4 | `ObsidianConfigSync.kt` / `WidgetContentLoader.kt` / `ReadWidgetConfig.kt` | `!appLoaded` 时保留原 `image_link_format`（含 `"bare"`）；小部件统一经 `ObsidianConfigSync.rules` 获取仓库隔离规则；`filter_frontmatter` 默认值统一为 `true` |
| P1-5 | `TaskWidget.kt` / `QuickDailyReadWidget.kt` / `WidgetRefreshCoordinator.kt` / `BoundedWidgetLoader.kt` | 补齐 `TaskWidget` `empty_view` 刷新点击、静态按钮改 `FLAG_IMMUTABLE`、午夜/渲染切换补 `goAsync()`、`WidgetRefreshDelayPolicy` 修复空 `lastRun`、`BoundedLoader` 改用 `LinkedBlockingQueue` |
| P1-6 | `SettingsScreen.kt` / `VaultStorage.kt` / `OnboardingScreen.kt` | 提升 `obsidianConfigFolder` 至 `SettingsScreen` 并纳入 `buildConfig()`；`saveSaf()` 同步开启 `fas_compatibility_mode` 且设置页按 `fasCompatibilityMode || isSafPath` 显隐；新手引导云盘回退 `displayName` 且按 `onboardingStoragePermissionGranted` 判定权限；外链跳转加 `runCatching` |
| P1-7 | `EditorScreen.kt` / `AppState.kt` / `NoteEditActivity.kt` | 冲突副本保存移至 IO 协程；标题避免组合期主线程 ContentResolver IO；`NoteEditActivity` 补 `onDestroy` 释放 `recorder`/恢复弹窗、`removeAtSafe` 越界保护、`invalidAttachments` 透传、增量草稿持久化与拍照临时文件清理 |

## 自动化门禁实测结果

```powershell
$env:ANDROID_HOME='C:\Users\Ivan\Android\Sdk'
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:verifyLocalizationStrict :app:verifyLocalizationSource :app:assembleRelease --console=plain
git diff --check
```

- **单元测试（`:app:testDebugUnitTest`）**：**355 项通过**（83 个测试套件，较 2.0.2 基线 320 项新增 **35 项**；0 失败、0 错误、0 跳过）。
- **Android Lint（`:app:lintDebug`）**：`app/build/reports/lint-results-debug.xml` 实测 **0 Error、97 Warning**（既有 2 项 Error 已清零）。
- **本地化门禁**：`:app:verifyLocalizationStrict` 与 `:app:verifyLocalizationSource` 均通过（缺失可选翻译 0 项，受保护源码硬编码 CJK 0 项）。
- **版本与更新元数据**：`app/build.gradle.kts` 已升至 `2.0.3 / 90`；`version.json` 无 BOM UTF-8 合法 JSON 校验通过；`SettingsScreen.kt` 已新增 `CHANGELOG_2_0_3` 并默认展示、展开置顶。
- **格式校验**：`git diff --check` 通过（无尾随空格或冲突标记）。

## Release APK 核查

- **文件**：`app/build/outputs/apk/release/QuickDaily-2.0.3.apk`（由 `app-release.apk` 复制并生成配套 `.apk.sha256`）
- **包信息**：`com.quickdaily`，`versionName = 2.0.3`，`versionCode = 90`，大小 `6,473,932` 字节，无 `debuggable` 标记
- **APK SHA-256**：`ab267532b9c9e8e69559daaf74d0f30f4d9e1da01884874f20ce8a9faf4e9385`
- **签名证书 SHA-256**：`14952748ea7a4a7c60b2689cb1f952b0ee827cc90818bd8498bc9a2303cf9bd3`（与 2.0 / 2.0.1 / 2.0.2 正式包一致）

## 待真机验收清单

本次交付阶段未连接物理 Android 设备或模拟器，发布前建议在真机完成以下抽检：
1. 从 `2.0.2` 覆盖安装 `2.0.3 / 90`，验证主编辑器撤销/重做后退出重进不丢修改。
2. 显式 SAF 本地目录与云盘 SAF 目录：进入设置页直接返回不降级为 `FILE`，撤销 SAF 权限后编辑/刷新不崩溃且提示权限错误。
3. 从系统相册/文件管理器一次分享多张图片与含 `#`/`[1]`/`^` 名称的文档，验证无卡顿、无重名失败、无双 Toast，且主编辑器即时刷新显示。
4. 应用内预览验证有序列表（含空格与 Tab）及 ≥4 张高分辨率照片同时展示流畅无丢图闪烁。
5. 悬浮窗自定义页面选图/拍照后在 Obsidian 中验证图片正常渲染；全屏速录切换中英文验证标题无 `${` 字面量；桌面任务/便签小部件验证空态点击刷新与配置跟随当前仓库。
