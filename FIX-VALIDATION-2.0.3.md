# QuickDaily 2.0.3 修复与验证记录

- **日期**：2026-12-10
- **分支**：`release/2.0.3`
- **基线**：`origin/codex/saf-settings-changelog`（`53d629670eb5a3a8134f97e816f06e6d96d9fbaf`，`2.0.2 / 89`）
- **目标版本**：`2.0.3` / `versionCode = 93`（原位重发，较 92 修复行内部分屏蔽误删整行并通过一加真机 ADB 复测）

## 一、阶段二核心修复清单（P0 10 项 + P1 7 项）

| 编号 | 范围 | 落地摘要 |
|---|---|---|
| P0-1 | `AppState.kt` | 引入 `EditorUndoController`；`undo()`/`redo()` 校验加载状态与错误并在 `loadLock` 内递增 `contentVersion`、置 `_isDirty = true` |
| P0-2 | `SettingsScreen.kt` | 引入 `SettingsVaultPathPolicy` 区分持久化权威 `vaultPath` 与展示路径，SAF 本地目录直接返回/点击右上角保存均不再被降级覆写为 `FILE` |
| P0-3 | `FileUtil.kt` / `VaultStorage.kt` / `AppState.kt` / `SaveFailureMessage.kt` | `readResult` SAF 分支捕获异常返回 `ReadResult.Error`；元数据与指纹 SAF 调用安全兜底；`reloadIfNewerOnDisk` / `saveNow` 补异常处理与 `_lastSaveFailure` 映射；`saveNow` 空文件检测下沉至 `Dispatchers.IO` |
| P0-4 | `NoteEditActivity.kt` | 提取 `NoteEditTitlePolicy`，去除全屏标题多余反斜杠并统一使用 `R.string.qd_editor_quick_capture_suffix` |
| P0-5 | `FloatingNoteService.kt` / `UpdateChecker.kt` | 改用 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` 并修正缩进，`:app:lintDebug` 达 0 Error |
| P0-6 | `ImageUtil.kt` / `SharedDocumentSupport.kt` / `ObsidianRules.kt` / `FloatingNoteSaveUseCase.kt` / `EditorMediaUtil.kt` / `EditorScreen.kt` | 非同源冲突自动探测 `_1`..`_99` 后缀；统一默认命名 `timestamp_original`；清洗 `#|[]^` 并新增 `ObsidianLinkPolicy.safeLink` 兜底 |
| P0-7 | `MainActivity.kt` / `SharedDiaryAppendPolicy.kt` | 三条分享链路迁入 `Dispatchers.IO`；`appendSharedBlockToDiary` 返回 `Boolean` 消除双 Toast；统一模板 frontmatter 重解析、锚点处理、默认偏好值与 `reloadIfNewerOnDisk()` |
| P0-8 | `WikilinkIndexRepository.kt` | 引入 `WikilinkIndexCoordinator`，重抛 `CancellationException` 并以递增 `generation` 防止旧扫描覆盖新仓库 |
| P0-9 | `FloatingNotePickerActivity.kt` / `EditorMediaUtil.kt` | 选图与拍照补传 `activeTargetPath`；拍照失败提示修正为 `R.string.qd_editor_image_save_failed` |
| P0-10 | `MdRenderer.kt` / `BoundedWidgetLoader.kt` | 新增 `MdLine.Ordered` 保留有序列表序号（兼容空格与 Tab）；改用协程有界并发解码（见下方问题 A 追加修复）；避免 `known` 刷新清图闪烁；两段式 `inJustDecodeBounds` + `inSampleSize` 降采样（长边 ≤ 1920px） |
| P1-1 | `UpdateChecker.kt` | `onProgress` 切回主线程，重抛 `CancellationException`，强化 `isNewerVersion`（空白、`v`/`V`、预发布后缀比较） |
| P1-2 | `FloatingNoteModels.kt` / `FloatingNoteService.kt` | `FloatingNoteAppearance.refresh()` 改用 `runCatching { startService(...) }`；无悬浮窗时 `ACTION_REFRESH_APPEARANCE` 调用 `stopSelf()` |
| P1-3 | `BetaLogger.kt` | 替换 `SimpleDateFormat` 为线程安全 `java.time.format.DateTimeFormatter` |
| P1-4 | `ObsidianConfigSync.kt` / `WidgetContentLoader.kt` / `ReadWidgetConfig.kt` | `!appLoaded` 时保留原 `image_link_format`（含 `"bare"`）；小部件统一经 `ObsidianConfigSync.rules` 获取仓库隔离规则；`filter_frontmatter` 默认值统一为 `true` |
| P1-5 | `TaskWidget.kt` / `QuickDailyReadWidget.kt` / `WidgetRefreshCoordinator.kt` / `BoundedWidgetLoader.kt` | 补齐 `TaskWidget` `empty_view` 刷新点击、静态按钮改 `FLAG_IMMUTABLE`、午夜/渲染切换补 `goAsync()`、`WidgetRefreshDelayPolicy` 修复空 `lastRun`、`BoundedLoader` 改用 `LinkedBlockingQueue` |
| P1-6 | `SettingsScreen.kt` / `VaultStorage.kt` / `OnboardingScreen.kt` | 提升 `obsidianConfigFolder` 至 `SettingsScreen` 并纳入 `buildConfig()`；`saveSaf()` 同步开启 `fas_compatibility_mode` 且设置页按 `fasCompatibilityMode || isSafPath` 显隐；新手引导云盘回退 `displayName` 且按 `onboardingStoragePermissionGranted` 判定权限；外链跳转加 `runCatching` |
| P1-7 | `EditorScreen.kt` / `AppState.kt` / `NoteEditActivity.kt` | 冲突副本保存移至 IO 协程；标题避免组合期主线程 ContentResolver IO；`NoteEditActivity` 补 `onDestroy` 释放 `recorder`/恢复弹窗、`removeAtSafe` 越界保护、`invalidAttachments` 透传、增量草稿持久化与拍照临时文件清理 |

## 二、用户群 3 组实机反馈追加排查与修复（`versionCode = 91`）

### 问题 A：连续拍 8+ 张照片后仅第 1 张显示，后面全部退化成 `[图片: ...]`
- **排查结论**：在 `release/2.0.3 (90)` 上仍存在 3 处残余诱因：
  1. `MdRenderer.kt` 复用 `BoundedLoader` 时，(a) `entry.result.get(timeoutMs)` 从**入队**起计 5 秒超时，8+ 张大图排队等待即可超时；(b) 更关键的是当 `known` 索引在图片 #2..#8 解码途中更新并重触发 `LaunchedEffect` 时，`BoundedLoader.kt:20` 因同 key 不同 `input` 抛出 `IllegalStateException("widget_previous_read_pending")` 被吞掉导致永久退化成占位符。
  2. `ObsidianFileIndex.kt:20-22` 的 `added()` 在 `_entries[vault] == null`（首次扫描未完/超时）时静默丢弃新写入照片，且受 30 秒 TTL 制约。
  3. `MdRenderer.kt` `resolveImagePaths` 在 `imageStoragePath` 为空时未回退 `ObsidianConfigSync.rules(context, vault).attachmentFolder`。
- **修复与单测**：改用 `previewImageDispatcher = Dispatchers.IO.limitedParallelism(3)` 与入槽后计时的 `decodePreviewImageBounded(timeoutMs = 15_000L)`；`ObsidianFileIndex` 新增 `lookupEntries`/`lookupPaths`（保持 `paths()` 唯一性语义不变，但所有新拍照片即时可见于预览查找）；`MdRenderer` 补 `ObsidianConfigSync.rules` 附件目录回退。单测覆盖 12 张并发慢解码不超时及 8 张新拍照片在全量索引完成前立即可解析（`MdRendererTest.kt`）。

### 问题 B：`.` 开头隐藏目录（如 `/storage/emulated/0/.MyVault` 或 `.sync/Vault`）无法读取
- **排查结论**：代码侧存在 3 处真实缺陷 + 1 项 Android SAF 平台限制：
  1. `WikilinkIndexRepository.kt:158` `.onEnter { !it.isHidden }` 会把 `.MyVault` 根目录本身判为隐藏而直接跳过整个仓库（扫描结果 0 条）。
  2. `TagScanner.kt:85` `File(file.parent).isHidden` 会过滤 `.MyVault` 根目录下全部笔记。
  3. `VaultStorage.kt:648-677` `findChild` 通过 `parent.listFiles()` 二次全量枚举大仓库易超时，且部分厂商 SAF Provider 在 `queryChildDocuments` 隐藏 `.obsidian` 时无法查到。
  4. **Android 平台限制**：Android 11+ 系统 `DocumentsUI` / 厂商 `ExternalStorageProvider` 对 `.` 开头隐藏目录在 SAF 选择器或树权限下可能隐藏或拒绝遍历；具备所有文件访问权限的本地 FILE 模式（手动输入 `/storage/emulated/0/.MyVault` 或 `.sync/Vault`）不受 SAF 限制。另已确认 `release/2.0.3` 中设置页右上角保存、底部保存与侧滑返回均统一走 `SettingsVaultPathPolicy.resolveForSave`，不再破坏 SAF 路径。
- **修复与单测**：修复 `WikilinkIndexRepository`、`TagScanner` 与 `VaultStorage.walkPhysical` 仅跳过仓库内部隐藏子目录而不跳过仓库根本身；`VaultStorage.findChild` 改为基于 `DocumentsContract.buildDocumentUriUsingTree` + `DocumentFile.fromTreeUri` 的 O(1) 构造，并对 `.` 开头子项增加直查文档 ID 兜底。新增 `HiddenVaultSupportTest.kt`。

### 问题 C：Obsidian 已设附件目录（含「当前文件所在文件夹下指定的子文件夹中」+「附件」），QuickDaily 仍存仓库根目录
- **排查结论**：
  1. **版本差异**：`2.0.1` 尚未实现自动同步 `.obsidian/app.json`，图片默认落仓库根目录；`2.0.2/2.0.3` 已读取 `app.json`。
  2. **Obsidian 占位符陷阱**：在 Obsidian 中文界面选「当前文件所在文件夹下指定的子文件夹中」时，输入框内灰字 `附件` 若未真实键入，Obsidian 会把 `app.json` 写为 `"attachmentFolderPath": "./"`，当今日日记本身在仓库根目录时，`"./"` 就会落盘在仓库根目录；若真实填入 `附件`（`app.json` 写 `"./附件"`），日记在根目录会落 `<vault>/附件/`，日记在 `Daily/` 会落 `<vault>/Daily/附件/`（不存在时物理与 SAF 均会自动创建子目录）。
  3. **代码侧 4 处真实缺陷**：(a) `EditorMediaUtil`、`EditorScreen` 附件选图、`FloatingNoteSaveUseCase`、`MainActivity` 分享入口及复用的 `NoteEditActivity.onNewIntent` / `FloatingNoteService` `ACTION_SHOW` 均读旧缓存未在 `app.json` 变更后及时刷新；(b) `ObsidianRulesParser.parse` 未剥离 UTF-8 BOM `\uFEFF`，且未规范化反斜杠 `.\附件` / 空白；(c) 自定义选择 `daily-notes.json`（如 `.obsidian-mobile/daily-notes.json`）时未推导同目录 `app.json`；(d) `SettingsScreen` 将 `"./"` 误渲染为 `"当前笔记下的子目录："`（空后缀），示例路径未展开 `./附件`。
- **修复与单测**：`ObsidianRulesParser` 剥离 BOM 并规范化 `attachmentFolderPath` 与 `attachmentDirectory`；`ObsidianConfigSync` 新增 `freshRules()`（基于文件 `lastModified` 与 `appLoaded` 状态在 IO 线程按需刷新）、5 秒读超时及同级 `app.json` 推导；全部插图/拍照/附件/分享入口改用 `freshRules()` 并补全 `refreshAsync`；修正 `SettingsScreen` `./` 展示与示例路径。新增 `ObsidianAttachmentFolderRegressionTest.kt`。

## 三、自动化门禁实测结果

```powershell
$env:ANDROID_HOME='C:\Users\Ivan\Android\Sdk'
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:verifyLocalizationStrict :app:verifyLocalizationSource :app:assembleRelease --console=plain
git diff --check
```

- **单元测试（`:app:testDebugUnitTest`）**：**362 项通过**（85 个测试套件，较 2.0.2 基线 320 项新增 **42 项**，较 2.0.3/90 新增 **7 项**；0 失败、0 错误、0 跳过）。
- **Android Lint（`:app:lintDebug`）**：`app/build/reports/lint-results-debug.xml` 实测 **0 Error、97 Warning**。
- **本地化门禁**：`:app:verifyLocalizationStrict` 与 `:app:verifyLocalizationSource` 均通过（缺失可选翻译 0 项，受保护源码硬编码 CJK 0 项）。
- **版本与更新元数据**：`app/build.gradle.kts` 已升至 `2.0.3 / 91`；`version.json` 无 BOM UTF-8 合法 JSON 校验通过；`SettingsScreen.kt` `CHANGELOG_2_0_3` 已同步更新。
- **格式校验**：`git diff --check` 通过。

## 四、Release APK 核查（`2.0.3 / 91`）

- **文件**：`app/build/outputs/apk/release/QuickDaily-2.0.3.apk`（由 `app-release.apk` 复制并生成配套 `.apk.sha256`）
- **包信息**：`com.quickdaily`，`versionName = 2.0.3`，`versionCode = 91`，大小 `6,473,932` 字节，无 `debuggable` 标记
- **APK SHA-256**：`d32f3fedb2d647fe265e73f8293d6af94275bde6b05b374306567c5091b95cbb`
- **签名证书 SHA-256**：`14952748ea7a4a7c60b2689cb1f952b0ee827cc90818bd8498bc9a2303cf9bd3`（与 2.0 / 2.0.1 / 2.0.2 正式包一致）

## 五、待真机验收清单

本次交付阶段未连接物理 Android 设备或模拟器，发布前建议在真机完成以下抽检：
1. 从 `2.0.2` 或 `2.0.3 / 90` 覆盖安装 `2.0.3 / 91`，验证主编辑器撤销/重做后退出重进不丢修改。
2. 连续拍摄 8+ 张照片后进入预览，验证所有照片均完整显示且无 `[图片: ...]` 退化。
3. 在 `.MyVault` / `.sync/Vault` 隐藏目录下验证本地 FILE 模式（手动填路径）读写、双链/标签索引正常，并按厂商机型实测 SAF `.obsidian` 读取表现。
4. 在 Obsidian 修改附件路径为 `./附件`（确认真实键入非灰字占位符）后直接从主编辑器、悬浮窗与系统分享插入图片，验证落盘到 `<笔记目录>/附件/` 且设置页摘要显示正确。
5. 显式 SAF 本地/云盘目录进入设置点击右上角勾选或侧滑返回不降级为 `FILE`，撤销 SAF 权限不崩溃；多图与含 `#`/`[1]`/`^` 文件名分享无失败与双 Toast；全屏速录中英文标题正常；任务/便签小部件空态点击刷新正常。

## 六、原位重发追加修复与验收记录（`2.0.3 / versionCode = 92`，2026-12-11）

### 追加修复项
1. **屏蔽指定文本偶发失效彻底修复**：
   - `DisplayTextPolicy.kt`：兼容规则首尾多余换行（文首/文末/图片 barrier 处均生效）、每行行尾空白/Markdown 硬换行空格与 UTF-8 BOM；`ranges()` 兼容 CRLF 文本并映射回原 UTF-16 偏移；`applyDetailed()` 追踪跨行匹配覆盖到的内部空行，确保多行屏蔽块稳定折叠；新增 `stripHiddenRanges()` 与 `remapTagRanges()` 在渲染层真实剔除隐藏文本并重映射样式与标签（不改动源文件）。
   - `MdRenderer.kt`：全隐藏任务/无序列表/有序列表/图片统一渲染为空白 `Spacer(8.dp)`，消除残留勾选框、`•`、`1.` 与已加载图片；预览改用渲染层裁剪隐藏区间，消除彩色 Emoji 透明失效与链接下划线残留。
   - `WidgetDisplayPreparer.kt` / `WidgetContentLoader.kt` / `QuickDailyReadWidget.kt` / `TaskWidget.kt`：任务小部件补齐 `InlineDisplayPolicy.render(..., InlineSurface.WIDGET)` 使三端屏蔽规则一致；便签小部件过滤折叠行且全隐藏首行渲染为纯空白行；任务小部件过滤全隐藏任务与孤立分组头；`create()` 显式设置 `View.VISIBLE` / `View.GONE` 消除 `ListView` 复用污染。
   - `HiddenTextConfig.kt` / `SettingsScreen.kt`：`decode()` 剥离 BOM 并跳过脏元素保留有效规则；弹窗草稿 `hiddenDraft` / `nextHiddenRowId` 改用 `rememberSaveable` 避免配置变更丢草稿。
2. **添加多段屏蔽文本 UI 遮挡修复**：
   - `SettingsScreen.kt`：`HiddenTextDialog` 将 `.imePadding()` 移至外层 `BoxWithConstraints` 并按可用高度动态约束 `maxDialogHeight`（上限 `640.dp`），内部滚动列表改用 `weight(1f, fill = false)` 且在 `<320.dp` 紧凑视口下自动切入紧凑滚动模式，新增条目在 `withFrameNanos` 后自动滚到底部，消除添加 3+ 段或弹出软键盘时裁切/遮挡按钮的问题。
3. **面向普通用户的 2.0.3 更新日志改写**：
   - 同步改写 `SettingsScreen.kt`（`CHANGELOG_2_0_3`）、`version.json`（无 BOM UTF-8）与 `RELEASE-2.0.3.md`，去除内部实现与开发术语。

### `2.0.3 / 92` 门禁与 Release APK 核查
- **单元测试（`:app:testDebugUnitTest`）**：**374/374 通过**（较 91 基线 362 项新增 **12 项**，0 失败、0 错误、0 跳过）。
- **Android Lint（`:app:lintDebug`）**：**0 Error、97 Warning**。
- **本地化与格式门禁**：`:app:verifyLocalizationStrict`、`:app:verifyLocalizationSource`（0 findings）与 `git diff --check` 均通过。
- **包信息**：`com.quickdaily`，`versionName = 2.0.3`，`versionCode = 92`，大小 `6,490,316` 字节，无 `debuggable` 标记。
- **APK SHA-256**：`3e9167f9f6c3bf0f55837548a02ab3d765d714ba528b28b7b6daef2075b8b939`
- **签名证书 SHA-256**：`14952748ea7a4a7c60b2689cb1f952b0ee827cc90818bd8498bc9a2303cf9bd3`

## 七、原位重发真机回归修复与验收记录（`2.0.3 / versionCode = 93`，2026-12-11）

### 修复项：行内部分屏蔽误删整行回归修复
- **问题根因**：`2.0.3 / 92` 真机复测发现 `HiddenTextPolicy.applyDetailed()` 在执行 `matchDisplayVirtual()` 后会无条件对全部规则运行 `matchRawVirtual()`，且 `matchRawVirtual()` 对任意命中的行均追加整行 `DisplayRange(0, displayLength)`，导致单行纯文本（`PlainLeft SecretLink🎉 PlainRight`）或 Markdown 链接（`KeepLeft [SecretLink🎉](https://example.com) KeepRight`）在配置局部规则时整行正文被误抹除。
- **修复落地**：
  - `DisplayTextPolicy.kt`：新增 `SourceDisplaySegment` / `SourceDisplayMap` / `MappedDisplayText` 及 `InlineDisplayPolicy.renderMapped()`、`findInlineSourceOffset()`，构建行内 Markdown 原文到展示文本的精确字符偏移映射；`HiddenTextPolicy.applyDetailed()` 的 `matchRawVirtual()` 仅在原文匹配完整覆盖整行内容（含可选 BOM、前导缩进/Markdown 行前缀与行尾空白）时隐藏整行，局部匹配则通过 `SourceDisplayMap.mapRawRange()` 精确映射回对应展示区间，严禁将行内局部匹配升级为整行抹除。
  - `MdRenderer.kt` / `WidgetDisplayPreparer.kt`：应用内预览、便签小部件（含 `  •  ` / ` ▍ ` 前缀偏移）与任务小部件统一透传 `sourceInlineOffset` 与 `sourceMap`，确保三端对显示文本规则（如 `SecretLink🎉`）及原文 Markdown 链接规则（如 `[SecretLink🎉](https://example.com)`）行为完全一致。
- **新增与更新单测**：新增 **7 项** JVM 单元测试（`HiddenTextPolicyTest` +3、`MdRendererTest` +2、`WidgetDisplayPreparerTest` +2），并更新 `WidgetContentLoaderTest.orderedReadItemsRespectHiddenTextAndPlainMode` 同时验证局部屏蔽与整行屏蔽语义。

### `2.0.3 / 93` 门禁与 Release APK 核查
- **单元测试（`:app:testDebugUnitTest`）**：**381/381 通过**（较 92 基线 374 项新增 **7 项**，0 失败、0 错误、0 跳过）。
- **Android Lint（`:app:lintDebug`）**：**0 Error、97 Warning**。
- **本地化与格式门禁**：`:app:verifyLocalizationStrict`、`:app:verifyLocalizationSource`（0 findings）与 `git diff --check` 均通过。
- **包信息**：`com.quickdaily`，`versionName = 2.0.3`，`versionCode = 93`，大小 `6,490,316` 字节，无 `debuggable` 标记。
- **APK SHA-256**：`ad5d01cac1da6ba50fd24cd8886580e8d558d97b3de229fc52ed40d869a6c333`
- **签名证书 SHA-256**：`14952748ea7a4a7c60b2689cb1f952b0ee827cc90818bd8498bc9a2303cf9bd3`

### 一加 `PLZ110` 真机 ADB 复测结论（`92 -> 93`，全部 PASS）
- **升级与冷启动**：`adb install -r` 覆盖安装成功，`dumpsys package com.quickdaily` 确认 `versionName=2.0.3` / `versionCode=93`，启动正常，`logcat` 无 `FATAL EXCEPTION` / ANR。
- **隔离测试库实机预览（`/storage/emulated/0/Download/qd_qa_93_hidden_tmp`）**：
  - 整行/整块屏蔽（任务 `- [ ] SecretTaskHidden 🔥` 含首尾多余换行、无序列表 `- SecretBulletHidden`、有序列表 `1. SecretOrderedHidden`、CRLF + 行尾双空格 + 内部空行块 `BlockHead  \r\n\r\nBlockTail`）全部彻底隐藏，无勾选框、`•`、`1.` 或 Emoji 残留；
  - 行内部分屏蔽（规则 `SecretLink🎉`）：`PlainLeft  PlainRight` 与 `KeepLeft  KeepRight` 前后正文完整可见，中间 `SecretLink🎉` 及链接/Emoji 彻底隐藏；
  - 行内原文链接屏蔽（规则 `[SecretLink🎉](https://example.com)`）：仅隐藏链接部分，保留 `KeepLeft  KeepRight` 且不影响纯文本行；
  - 强停重启（`am force-stop com.quickdaily`）后 6 条规则持久保留且预览结果一致，`logcat` 无崩溃/ANR。
- **现场恢复与清理**：精确恢复原有 1 条屏蔽规则与正式仓库路径 `/storage/emulated/0/Documents/obsidian库/.obsidian库`（含 Obsidian 配置同步）并二次进设置确认；正式今日日记 `2026-12-11.md` 字符数（`392`）、字节数（`467`）及 SHA-256 前后完全一致；手机端临时测试目录已删净。
