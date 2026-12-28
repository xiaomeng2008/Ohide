# Ohide
# O真加手机管家修改

## 当前版本

| 组件 | 版本/标识 | 说明 |
|---|---|---|
| LSPosed APK | `dev.probe.normsg`，v1.3.13 (21) | Miuix 优先 + 可选 `AFK-surf/Comma` 液态玻璃，纯图标 4 Tab |
| Zygisk 模块 | `normsg_guard_zygisk`（纯脚本） | 仅把面板开关转发为 `debug.normsg.*`，无原生 Hook / WebUI |

发布页：<https://github.com/xiaomeng2008/Ohide/releases/tag/v1.3.13>

## v1.3.12 闪退修复

- **修复 `v1.3.5` 滚动/切页闪退**：`TopBarBlurView` 此前作为 `BackdropBlurLayout` 子视图调用 `commaHost.draw(rec)`，触发 `content.beginRecording()` 嵌套调用并损坏 HWUI `DisplayListCanvas`。现已：
  - 在液态玻璃模式下将 `TopAppBar` 移至独立的同级 `GlassTopBarOverlay`，并由 `BackdropBlurLayout.setTopBand()`（`drawTopTint = false`）输出纯渐进模糊，**零叠色、零嵌套录制、零闪退**；
  - 在纯 Miuix 模式下 `TopBarBlurView` 仅采样 `BackgroundView`；
  - 在 `TopBarBlurView` 内增加祖先视图保护，杜绝任何情况下回采父容器。

## v1.3.5 界面与交互更新

- **隐藏开关与黑名单迁回「首页」**：将总开关、默认关闭的「自动拉黑隐藏」、6 个目标组件开关与黑名单管理移至「首页」，「诊断」专注运行状态（10 项指标）与已捕获风险包记录。
- **修复「关于」页横竖排换行**：功能概览 改为两行堆叠 StackedInfoRow；InfoRow / StatusRow 左侧标签固定单行不挤压，杜绝中文单字竖排。
- **顶栏纯渐变模糊（去叠色）**：新增 TopBarBlurView，移除深/灰着色遮罩，直接对底层内容做 GPU 高斯模糊并叠加垂直 DST_IN 透明度遮罩（1.0 -> 0.0），自带重入保护。
- **卡片实时折射与通透**：GlassCardView 直接复用与 GlassTabBar 同源的 GlassLayers + GlassSheet AGSL 折射与明暗曲线，仅采样 BackgroundView 避免递归，绑定 scrollOffset 与 gVersion 实时更新。
- **底栏收起/展开消除闪帧**：GlassTabBar 隐藏时先取消冲突动画、位移至 height + margin + 40dp、动画结束置 INVISIBLE 并在不可见帧跳过绘制；滚动迟滞阈值提高至 12px。
- **全控件无界高斯外泛光覆盖**：为全部 6 个 GlowSlider、全部 ActionButton（含 subtle 次要按钮：添加/移除/刷新状态/刷新/清空记录/拉黑/选择图片/移除图片/重置）以及选中态 ChoiceChip 覆盖无界高斯外泛光；原生 Miuix Switch 圆钮保持纯白实心。

## v1.3.4 界面与交互更新

- **修复底栏隐藏/显示错位与矩形残影**：`GlassTabBar` 改用 `capsulePath` 严格圆角裁剪（消除圆角外矩形残影），隐藏/显示期间保持几何注册并对整个容器同步驱动 `translationY` + `alpha` 动画，胶囊、激活胶囊、图标与透镜锁步移动。
- **实心激活图标与深色炭黑底栏**：双模式激活图标从细线切换为实心填充（浅色黑 / 深色白）；深色底栏采用 `0.125f` 哑光炭黑底色配更深内凹激活胶囊，保留 `BAR_PRESS_GROWTH = 0.0486f`、阻尼弹性解耦与 `8dp` 透镜限位。
- **通透磨砂卡片（修复平灰问题）**：`GlassCardView` 改为直接双层采样背景图（`1.035x` 轻微缩放 + `16dp` 基准 `RenderEffect` 模糊，`frostMix = 0.78f`），浅色叠加暖白 `#FAFCF5` 通透层（杜绝 `v1.3.3` 黑底被抬成平灰的 bug），深色叠加炭黑哑光层，配上下高光与细边描边；卡片统一改为 `24dp` 圆角与微阴影。
- **顶栏防撞字渐变模糊**：`GuardApp` 顶栏改为 `Modifier.blur(..., BlurredEdgeTreatment.Unbounded)` + 更高可读度的上强下弱渐变遮罩（默认 `topBarBlur = 0.65f`），保留 `顶栏模糊` 与 `玻璃模糊程度` 实时联动。
- **无界高斯外泛光（Glow/Bloom）**：`GlowSlider` 与 `ActionButton` 移除被椭圆截断的 `drawOval` + `Brush.radialGradient`，改用同形状胶囊 + `Modifier.blur(14.dp, BlurredEdgeTreatment.Unbounded)`，无硬边椭圆贴片，保持开关实心白圆钮不变。

## v1.3.3 界面与交互更新

- **修复透明卡片与模糊滑块联动**：修正 `GlassCardView` 中 `layers.record(...)` 与 `setLayers(...)` 调用顺序，解决卡片全透明不可见问题；将 `玻璃模糊程度` 滑块端到端接入 `GlassCardView` 实时模糊与乳白磨砂高光边缘，并支持冷启动持久化。
- **顶栏模糊增强与可调**：提高默认顶栏渐变毛玻璃强度（`topBarBlur = 0.65`），并在 `设置` 中新增 `顶栏模糊` 滑块实时调节。
- **底栏胶囊按压缩放动效**：参考 `AFK-surf/Comma` `ShellTabBar.kt`，在纯 Miuix 与 `GlassTabBar` 双模式为**整个底栏胶囊**加入按压缩放（`BAR_PRESS_GROWTH = 0.0486f`）与弹簧回弹动画，拖拽时支持轻微横向牵引位移。
- **弹性与速度解耦**：`底栏与透镜弹性`（`柔和` / `标准` / `Q弹` + 滑块）改为仅调整弹簧阻尼 `dampingRatio`，保持刚度 `stiffness`（响应速度）一致。
- **控件环境泛光（Glow/Bloom）**：新增 `GlowSlider`，开启 `控件泛光效果` 后在滑块轨道与操作按钮周围投射柔和彩色径向环境光，原生开关白圆钮保持纯白实心。
- **自适应圆角桌面图标**：补齐 `mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`、`ic_launcher_background.xml` 与留白前景图标。
- **统一背景图大小与位置调节**：选择自定义背景图后可在 `设置` 中使用 `调整图片大小位置` 统一调整缩放（`1.0x–3.0x`）、左右位置与上下位置，并支持一键重置。
- **恢复完整诊断与关于概览**：`诊断` 页恢复完整 10 项 `运行状态` 详细指标；`关于` 页新增简洁 `功能概览` 卡片与 `AFK-surf/Comma` (`AGPL-3.0-only`) 致谢说明。

## v1.3.2 界面与交互更新

- **顶栏渐变毛玻璃（回退 `v1.3.1` Comma 顶栏）**：移除 `setTopBand()` / `GlassTopBarOverlay`，双模式统一回到 `v1.3.0` 的 `Scaffold(topBar = ...)` 结构，滚动时启用上高下低的无缝渐变毛玻璃遮罩（`0.94 -> 0.68 -> 0.28 -> 0.0`），无硬接缝、无空转循环。
- **底栏切换动效**：保留 `v1.3.1` 纯图标 `26dp`、`HomeHouseIcon` 与 `8dp` 透镜限位；纯 Miuix 新增弹簧滑动选中胶囊 + `1.14x` 图标缩放，`GlassTabBar` 点击/拖拽均触发弹簧透镜与 `1.14x` 图标缩放。
- **卡片真实 `AFK-surf/Comma` 液态玻璃**：新增 `GlassCardView`，在 `液态玻璃 (Comma)` 与 `卡片液态玻璃材质` 同时开启时直接调用 `GlassLayers` + `GlassSheet(shadow = false)` 运行真实 AGSL 折射与模糊管线（无双阴影/黑框）。
- **按钮外部径向泛光**：移除按钮内描边与紧贴阴影，开启 `按钮泛光效果` 后在按钮外部与下方投射柔和径向渐变彩色环境光到卡片表面（不影响原生开关实心白圆钮）。
- **精简「运行状态」与「关于」**：`诊断` 页 `运行状态` 精简为 4 行直观摘要（保留全部底层检测、6 组件开关、黑名单与捕获功能）；`关于` 页精简为标题/版本与 3 行核心信息卡片。

## v1.3.1 界面与交互更新

- **纯图标悬浮底栏（双模式统一）**：`首页` 改为圆角小房子图标（`HomeHouseIcon`）；隐藏 `首页` / `诊断` / `设置` / `关于` 的视觉文字标签（保留完整 `contentDescription` / `Role.Tab` 无障碍语义）；4 个图标放大至 `26dp`，更舒展清晰。
- **底栏透镜左右限位**：`GlassTabBar` 透镜拖拽/按压时允许受控轻微突出（`maxOverhangPx = 8dp`），在 `moveTo` / `drop` / `frame` 全链路严格限位，避免越出胶囊范围。
- **顶栏实时模糊修复**：将 `TopAppBar` 移至 `BackdropBlurLayout` 上方的独立 `GlassTopBarOverlay` `ComposeView`，正文通过 `topPadding` 滚到顶栏背后，并由 `setTopOverflow(scroll.value > 4)` 驱动 `setTopBand()` 渐进模糊。
- **液态玻璃弹性与质感选项**：设置页新增 `底栏透镜弹性`（`柔和` / `标准` / `Q弹` 预设 + 滑块，实时联动 `TabBarLens` / `DesignSpring`）、`卡片液态玻璃材质`（默认关）与 `按钮泛光效果`（默认关，不影响开关圆钮）。
- **连续切页动画**：纯 Miuix 与液态玻璃双模式均采用 `AnimatedContent` 方向性水平滑动 + 淡入淡出转场。

## v1.3.0 界面与交互更新

- **Miuix 优先原生界面**：默认关闭液态玻璃（`ui_liquid_glass = false`），采用原生 Miuix `Card`、`Switch`、`TextField`、`Button` 与悬浮胶囊底栏，无额外玻璃渲染开销。
- **可选 `AFK-surf/Comma` 液态玻璃**：在「设置」中开启后保存并触发 `Activity.recreate()` 生效；开启时 `BackdropBlurLayout(Mode.GLASS)` 直接包裹背景与滚动正文，顶栏启用 `setTopBand()` 渐进模糊，底栏 `GlassTabBar` 实时采样滚动内容（移除旧反射逻辑）。
- **四页底部导航**：`首页` / `诊断` / `设置` / `关于`，均补齐无障碍 `contentDescription` / `Role.Tab` 语义；支持下滑收起标题、上滑收起底栏。
- **沉浸式边到边与自定义背景**：`enableEdgeToEdge()` 透明状态栏与导航栏（小白条沉浸）；两种材质模式均支持本机自定义背景图与统一模糊强度换算（`0..1` → `0..40dp`，冷启动与滑块共用，`0` 保持 `0`）。

## 功能

- 强制满分：`ScanCircleView.m(...)` 显示 100，`vo5.k(int)` 忽略扣分
- 病毒风险强制安全：病毒库计数归零，`VirusScanViewModel` 计数归零、列表清空
- 安装风险拦截：`RiskDetectDataProvider` 返回空风险，`RealTimeMonitorReceiver` 跳过安装后实时扫描
- 家庭守护事件拦截：`FamilyGuardProvider.insertSecurityEvent` 丢弃安装风险安全事件
- 反诈事件静默：`AppRiskProvider.call` 返回 `ret=-3`，适配 `aivoicecalldetect.utils.a/b`，保留 `TrackWrapper.track` 拦截
- 包名过滤与风险捕获（精简版无微信 Hook、无 C++ 分叉）：
  - 6 个系统安全组件独立开关（`phonemanager` / `familyguard` / `securityguard` / `packageinstaller` / `remoteguardservice` / `securepay`）
  - 已捕获风险包列表（刷新 / 清空 / 一键拉黑）与黑名单管理（包名校验、系统包与自身保护）
  - 可选「自动拉黑隐藏」（**默认关闭**）
  - 应急关闭属性：`setprop debug.normsg.pkghide 0`

UI 开关（保存于 SharedPreferences）：

- 强制满分 `pm_full_score`
- 病毒风险强制安全 `pm_virus_safe`
- 安装风险拦截 `pm_install_risk`
- 家庭守护事件拦截 `pm_family_guard`
- 风险数据接口 `provider`
- 反诈事件静默 `anti_fraud`
- 包名过滤总开关与 6 目标组件开关、自动拉黑隐藏（默认关）
- 液态玻璃开关 `ui_liquid_glass`（默认关）、模糊强度 `ui_blur`（默认 `0.5`）、透镜弹性 `ui_glass_elasticity`（默认 `0.5`）、卡片玻璃 `ui_glass_cards`（默认关）、按钮泛光 `ui_button_glow`（默认关）、主题 `ui_theme`、自定义背景图 `ui_bg_image`、收起标题 `ui_collapse_title`、收起底栏 `ui_hide_bar`

## 安装与测试

1. 安装 `Ohide-v1.3.4.apk`（debug 测试签名包；若与现有正式签名冲突，请先卸载旧包或自行重签）
2. 如需同步系统属性，安装/更新纯脚本模块 `normsg_guard_zygisk` 后重启设备
3. LSPosed 启用 `dev.probe.normsg`，作用域按需勾选：
   - `com.coloros.phonemanager`
   - `com.coloros.familyguard`
   - `com.coloros.securityguard`
   - `com.android.packageinstaller`
   - `com.coloros.remoteguardservice`
   - `com.coloros.securepay`
4. 重启对应系统组件使开关/黑名单生效；如需临时关闭包名过滤，可执行 `setprop debug.normsg.pkghide 0`

## 构建

APK 使用 `panel/` 下的 Gradle 工程配置构建（JDK 17 + Gradle 9.4.1，`:app:assembleDebug`）。

Zygisk 属性桥接模块：把 `zygisk/module/` 下全部内容作为 zip 根打包。

## 许可证与致谢

- 本项目整体按 **AGPL-3.0** 分发；许可证全文见 [LICENSE](LICENSE)。
- 第三方组件许可证与声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)、[CREDITS.md](CREDITS.md) 和 `LICENSES/`。
- 液态玻璃渲染核心来自 **AFK-surf/Comma**（**AGPL-3.0-only**）；对应源码已包含在 `panel/app/src/main/java/surf/comma/`。

### v1.3.12 (18)
- 色散与折射强度回退至 v1.3.8 参数，消除高对比度线条边缘过强彩边。
- 修复纵向越位回弹时卡片背景卡帧问题：由 Compose onGloballyPositioned 实时传递窗口坐标。
- 修复页面从底部回到顶部时的抖动：锁定展开态顶栏预留高度，并将顶栏折叠动画改为纯 GPU graphicsLayer 缩放与透明度变换。
- 修复底栏上滑收起/恢复时的胶囊与图标错位，每帧同步浮动玻璃组坐标与透明度。


### v1.3.12 (19)
- 启用 R8 代码混淆与资源压缩（保留全部 Xposed / DexKit / Comma 入口），APK 体积从 37.4 MB 降至 4.17 MB（-88.9%）。
- 修复模糊曲线 50% > 100% 的非线性问题，改为严格单调曲线并限制 ill/edge 采样上限。
- 百分比数值支持点击弹窗直接输入，自动钳制到有效范围。
- 泛光效果覆盖全部开启态开关、按钮与滑块，保持柔和无界高斯模糊外泛光。
- 弹性与响应速度解耦并统一改名为「玻璃弹性」，同时为玻璃卡片加入轻微跟手微动。
- 顶栏收起改为常开并移除对应开关；底栏 4 个图标在不改形状的前提下统一线宽与视觉大小。
- 修复深色模式壁纸与玻璃适配，扩展顶栏渐进模糊覆盖折叠标题区。


### v1.3.12 (20)
- 移除应用内「主题」手动切换项，完全跟随系统深浅色模式。
- 强化玻璃卡片按压与拖拽弹性跟手微动（非消费 Initial 通道监听，不影响滚动与控件点击），松手由共享「玻璃弹性」弹簧柔和回弹。
- 保持 R8 精简发布包（约 3.97 MB）。

### v1.3.13 (21)
- 设置 → 交互新增「卡片跟手微动」开关（默认开启），可随时切换卡片按住拖拽微动效果。
- 卡片跟手位移由 X/Y 独立方框钳制改为 360° 径向 	anh 柔阻尼微位移（最大约 4dp），各个方向拖动均匀顺滑。
- 移除按压瞬间的突兀放大效果，仅保留柔和微位移与按「玻璃弹性」阻尼曲线进行的跟手/回弹动画。
- 保持 R8 精简发布包（4,165,659 B，约 3.97 MB）。
