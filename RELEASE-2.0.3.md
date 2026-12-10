# QuickDaily 2.0.3

基于 `2.0.2 / 89`（保留设置页 SAF 分组、读取配置按钮位置与更新日志圆点样式），本版集中修复数据安全、SAF 兼容性、附件/分享链路、应用内预览渲染、隐藏目录支持、Obsidian 附件目录同步、桌面小部件与生命周期稳定性问题：

1. **编辑与数据安全**：修复主编辑器撤销/重做未标记脏状态且未递增版本导致改动静默丢失的问题；将空文件检测与冲突副本保存移出主线程，消除主线程磁盘 IO。
2. **SAF 兼容与隐藏目录支持**：修复显式 SAF 本地目录进入设置页直接返回后被降级覆写为普通文件路径的问题；修复 SAF 授权失效或 Provider 异常时的未捕获崩溃；自定义 Obsidian 配置目录草稿纳入设置页保存/返回落盘，新手引导选择 SAF 后同步开启兼容模式并正确显示云盘目录名与权限提示；修复 `.` 开头隐藏目录作为仓库根目录或祖先目录时双链/标签索引失效，优化 SAF `findChild` 为 O(1) 直查并补充 `.obsidian` 隐藏项回退查找。
3. **媒体附件、Obsidian 附件目录与分享链路**：批量选图、重名附件与同秒图片自动递增 `_1`..`_99` 后缀避免冲突，统一图片命名默认值为 `timestamp_original`；清洗文件名中的 `#|[]^` 并为双链生成提供安全兜底；修复 Obsidian `app.json` UTF-8 BOM 解析失败、反斜杠与 `./` / `./附件` 路径规范化及设置页展示问题，主编辑器/悬浮窗/分享插图前自动按修改时间按需刷新 Obsidian 附件规则并支持由自定义 `daily-notes.json` 推导同级 `app.json`；三条系统分享链路全部迁入后台 IO 线程，统一模板 frontmatter 重解析、锚点插入、保存后编辑器刷新与失败不报成功 Toast。
4. **应用内预览与连续多图加载**：应用内预览恢复有序列表序号显示；图片解码改用协程有界并发（仅在进入解码槽后计超时，消除 `BoundedLoader` 排队超时与 `known` 刷新触发 `widget_previous_read_pending` 丢图），新拍照片即时进入预览查找索引而不受 30 秒全量扫描 TTL 阻塞，并增加长边 ≤ 1920px 降采样。
5. **悬浮窗、小部件与稳定性**：修复全屏速录标题模板字符外露及硬编码后缀；修复悬浮窗选图/拍照未传目标页面导致自定义页面链接损坏；修复双链索引取消误报 `"Job was cancelled"` 与陈旧扫描覆盖新仓库问题；避免调节悬浮窗外观触发 Android 12+ 前台服务超时崩溃；补齐 `NoteEditActivity` 退出清理与拍照临时文件回收；任务小部件补齐空态点击刷新、`FLAG_IMMUTABLE` 与午夜/切换广播 `goAsync()`，统一小部件仓库规则与 `filter_frontmatter` 默认值，修复检查更新进度主线程回调与预发布版本比较，替换 `BetaLogger` 为线程安全 `DateTimeFormatter`。
6. **代码质量门禁**：修复既有的 2 项 Android Lint Error（`FloatingNoteService` 广播接收器注册标志与 `UpdateChecker` 缩进），实现 `:app:lintDebug` **0 Error**。

发布候选包：`2.0.3` / versionCode `91`（`applicationId = com.quickdaily`，无 `debuggable` 标记）。全量 362 项 JVM 单元测试（较 2.0.2 新增 42 项）、`:app:lintDebug`（0 Error / 97 Warning）、严格中英文与受保护源码本地化校验及 Release 构建均已通过；签名证书与 2.0 / 2.0.1 / 2.0.2 正式包一致。

- APK 文件：`app/build/outputs/apk/release/QuickDaily-2.0.3.apk`（配套 `.apk.sha256`）
- APK SHA-256：`d32f3fedb2d647fe265e73f8293d6af94275bde6b05b374306567c5091b95cbb`
- 签名证书 SHA-256：`14952748ea7a4a7c60b2689cb1f952b0ee827cc90818bd8498bc9a2303cf9bd3`

当前未连接真机执行实机交互与真机 OB 互操作验收，详细验证结果与待真机验收清单见 `FIX-VALIDATION-2.0.3.md`。
