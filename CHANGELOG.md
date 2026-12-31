# 更新日志

本文件记录 **Ohide** 自 `v1.3.0` 至正式版 **`v1.3.15`** 的主要变更。

## [v1.3.16-beta.1] — 2026-12-30（测试版 / versionCode 26）
- **隐藏 ColorOS / OnePlus 手机管家与安全中心 USB 调试检测（`UsbDebugHide`）**：针对 `com.coloros.phonemanager`、`com.coloros.securityguard`、`com.oplus.securitypermission` 与 `com.oplus.safecenter`，Hook `Settings$Global`/`Settings$Secure`（`adb_enabled`、`adb_wifi_enabled`、`development_settings_enabled` 返回 `0`）、`SystemProperties`（`init.svc.adbd`、`sys.usb.state`、`sys.usb.config`、`persist.sys.usb.config`），并抑制「建议关闭 USB 调试模式 / 建議關閉 USB 偵錯模式」相关提示通知。
- **作用域隔离**：刻意排除 `system_server` 与 `com.android.settings`，避免影响系统正常 USB 调试连接与开发者选项显示。
- **基于稳定版 `v1.3.15`**：完整保留 `libxposed` API 101 迁移、无锁远程配置快照、Watchdog AB-BA 死锁修复与新扫描线小猫图标。

## [v1.3.15] — 2026-12-30（正式版 / versionCode 25）
- **迁移至现代 libxposed API 101**：移除旧版 XposedBridge / `New XSharedPreferences` / `assets/xposed_init` / Manifest `xposed*` meta-data，改为 `META-INF/xposed/{module.prop,java_init.list,scope.list}`（`minApiVersion=101` / `targetApiVersion=101`），消除 LSPosed `legacy` 警告。
- **远程配置同步与无锁热路径**：接入 `io.github.libxposed:service:101.0.0`（`XposedServiceHelper`），Hook 侧保留 `AtomicReference<Snapshot>` 无锁快照读取与后台单线程执行器，通过变更监听热更新，`system_server` 热路径零同步 IPC。
- **修复 Watchdog AB-BA 死锁**：避免 Hook 持锁调用 `ContentResolver` 引发 `system_server` 软重启，补充 `Binder.clearCallingIdentity()`、熔断与指数退避重试。
- **全新启动图标**：更换为纯黑 `#060808` 背景的居中单色扫描线小猫图标。
- **精准 28 项作用域与精简封装**：`scope.list` 使用 `system` + 27 个系统包，新增 `XposedCompat` 适配层并清理无用旧入口。

## [v1.3.15-beta.2] — 2026-12-30（测试版 / versionCode 24）
- **迁移至现代 libxposed API 101**：移除旧版 XposedBridge / `New XSharedPreferences` / `assets/xposed_init` / Manifest `xposed*` meta-data，改为 `META-INF/xposed/{module.prop,java_init.list,scope.list}`（`minApiVersion=101` / `targetApiVersion=101`），不再触发 LSPosed `legacy` 标记警告。
- **远程配置同步与无锁热路径**：接入 `io.github.libxposed:service:101.0.0`（`XposedServiceHelper`），面板写入开关/黑名单时自动同步至 `getRemotePreferences("normsg")`（并首次绑定时迁移本地旧配置）；Hook 侧保留 `AtomicReference<Snapshot>` 无锁快照读取与后台单线程执行器，通过变更监听热更新，`system_server` 热路径零同步 `ContentResolver.call()` IPC。
- **精准 28 项作用域**：`META-INF/xposed/scope.list` 使用虚拟包名 `system`（对应 `system_server`）+ 原 27 个系统包，`ProbeHook` 继承 `XposedModule` 并在 `onSystemServerStarting` 注册 `system_server` 钩子。
- **精简封装**：新增 `XposedCompat` 轻量适配层统一封装 `hook().intercept()`、`getInvoker()` 与日志接口，清理未使用的 `FamilyGuardEntry` 与 `res/values/arrays.xml`。

## [v1.3.15-beta.1] — 2026-12-30（测试版 / versionCode 23）
- **修复 Watchdog AB-BA 死锁**：将热路径配置读取改为 AtomicReference<Snapshot> 无锁快照读取，IPC 同步移至后台单线程执行器并加 single-flight 合并门控，避免 getApplicationInfo() 等 Hook 持锁调用 ContentResolver 引发 system_server 软重启。
- **跨进程身份清理**：在 system_server 侧调用外部 Provider 时使用 Binder.clearCallingIdentity() / estoreCallingIdentity() 保护调用身份。
- **熔断与早期启动退避**：针对 Unknown authority / SecurityException 增加熔断并回退至 XSharedPreferences，并为系统早期启动阶段增加指数退避重试。
- **全新启动图标**：更换为纯黑 #060808 背景的居中单色扫描线小猫图标（ic_launcher_fg.png / ic_launcher.png）。

## [v1.3.14] — 2026-12-30（正式版 / versionCode 22）
- **配置同步与回退增强**：为 `ConfigProvider` 增加重试退避并补充 `XSharedPreferences` 回退机制，提升进程启动初期读取配置稳定性。
- **风控列表过滤与提示抑制**：支持 `GrayProductProvider/riskApps` 风控列表过滤，并新增可选内存/存储提示抑制（含 `android` `id=23`/`ALERTS` 与 `battery` `StorageMonitorDialogService`）。
- **捕获存储与权限串修复**：修复 `CapturedRiskStore` 权限字符串匹配问题，并精简默认作用域列表至 `28` 项。
- **遥测静默与界面整理**：静默 `4` 个遥测 `JobService`，将设置开关整理为可折叠分组，并精简 `README.md`。
- **正式版产物**：R8 精简发布包 `Ohide-v1.3.14.apk`（`4,215,655` B，约 `4.02 MB`，SHA-256 `f1a2bb01c55c406dd7ce0b2e66bfa6813bf5e05167163a7f95ab32d54777660e`）。

## [v1.3.13] — 2026-12-28（正式版 / versionCode 21）
- **新增「卡片跟手微动」开关**：位于 `设置 → 交互`（`UiPrefs.KEY_CARD_DRAG = "ui_card_drag"`，默认开启），可随时切换卡片按住拖拽微动效果。
- **360° 柔和径向微位移**：将原 X/Y 独立方框钳制（`±18px`）改为径向 `tanh` 柔阻尼曲线（`maxOffsetPx = 4dp`，`curveK = 120dp`），各方向拖动均匀顺滑。
- **移除按压突兀放大**：取消触摸瞬间的 `scaleX / scaleY` 缩放跳变，仅保留柔和微位移。
- **更柔和的跟手与回弹**：拖动与松手阶段采用更柔和的弹簧阻尼参数，继续跟随共享「玻璃弹性」。
- **正式版产物**：R8 精简发布包 `Ohide-v1.3.13.apk`（`4,165,659` B，约 `3.97 MB`，SHA-256 `22a15888d5621c7428b5a5e56b27e5a28dcfbc0fca0d8c535e0d4165e04b0ad9`）。

## [v1.3.12] — 2026-12-28（versionCode 20）
- 移除应用内「主题」手动切换项，完全跟随系统深浅色模式（`UI_MODE_NIGHT_MASK == UI_MODE_NIGHT_YES`）。
- 强化玻璃卡片按压与拖拽弹性跟手微动（非消费 `PointerEventPass.Initial` 监听，不阻塞滚动与控件点击）。

## [v1.3.11] — 2026-12-28（versionCode 19）
- 启用 R8 代码混淆与资源压缩（保留 Xposed / DexKit / Comma 入口），APK 体积由 `37.4 MB` 降至 `4.17 MB`（`-88.9%`）。
- 修复模糊曲线 `50% > 100%` 的非线性问题，改为严格单调平滑曲线并限制采样上限。
- 所有百分比滑块数值支持点击弹窗直接输入，自动钳制到有效范围。
- 无界高斯外泛光覆盖全部开启态开关、按钮与滑块，原生 Miuix `Switch` 圆钮保持纯白实心。
- 弹性与响应速度彻底解耦并统一更名为「玻璃弹性」。
- 顶栏收起改为常开；统一底栏 4 图标视觉比例与线宽；修复深色模式壁纸与玻璃适配，扩展顶栏渐进模糊覆盖折叠标题区。

## [v1.3.10] — 2026-12-28（versionCode 18）
- 色散与折射强度回退至 `v1.3.8` 参数，消除高对比度边缘过强彩边。
- 修复纵向越位回弹时卡片背景卡帧（`onGloballyPositioned` + `positionInWindow()` 实时传递窗口坐标）。
- 修复从底部回到顶部时的页面抖动（锁定展开态顶栏预留高度，折叠动画改为纯 GPU `graphicsLayer` 变换）。
- 修复底栏上滑收起/恢复时的胶囊与图标错位，每帧同步浮动玻璃组坐标与透明度。

## [v1.3.9] — 2026-12-27（versionCode 17）
- 探索强化卡片折射/色散参数与越位快照缓存，优化底栏稳定性（色散增强已于 `v1.3.10` 回退）。

## [v1.3.8] — 2026-12-27
- 统一 `GlassLayers` `blurScale`，完善越位与切页实时折射、折叠玻璃标题与无闪烁初始化。

## [v1.3.7] — 2026-12-27
- 恢复正常滚动行为，避免顶栏内容重叠，引入 4 层渐进模糊与实时玻璃滑块联动。

## [v1.3.6] — 2026-12-27
- 修复 `v1.3.5` HWUI 嵌套 `beginRecording()` 崩溃：将 `TopAppBar` 移至同级 `GlassTopBarOverlay`，并由 `BackdropBlurLayout.setTopBand()`（`drawTopTint = false`）输出纯渐进模糊。

## [v1.3.5] — 2026-12-26
- 将总开关、自动拉黑隐藏（默认关）、6 个目标组件开关与黑名单管理迁回「首页」；修复「关于」页横竖排换行。
- 新增 `TopBarBlurView` 纯渐变模糊，强化 `GlassCardView` 实时折射与无界高斯外泛光覆盖。

## [v1.3.4] — 2026-12-26
- 修复底栏隐藏/显示错位与矩形残影（`capsulePath` 严格裁剪），切换为实心激活图标与深色炭黑底栏。
- 修复磨砂卡片平灰问题，强化顶栏渐变模糊与无界高斯外泛光。

## [v1.3.3] — 2026-12-26
- 修复 `GlassCardView` 层级顺序与模糊滑块联动；新增底栏胶囊按压缩放、阻尼弹性解耦、自适应圆角桌面图标与统一背景图大小/位置调节。

## [v1.3.2] — 2026-12-25
- 接入真实 `AFK-surf/Comma` `GlassCardView` 折射管线、按钮外部径向泛光、切页动效，并精简运行状态与关于页布局。

## [v1.3.1] — 2026-12-25
- 切换为纯图标悬浮底栏（`26dp` 图标 + `HomeHouseIcon` + `8dp` 透镜限位），新增弹性/卡片玻璃/泛光设置项与连续切页动画。

## [v1.3.0] — 2026-12-25
- 重构为 Miuix 优先原生界面 + 可选 `AFK-surf/Comma` 液态玻璃架构，提供四页底部导航、沉浸式边到边与自定义背景图。
