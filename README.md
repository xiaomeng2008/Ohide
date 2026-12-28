# Ohide

面向 ColorOS / Realme UI 安全组件的精简 LSPosed 模块与 Zygisk 属性桥接脚本，提供 Miuix 原生优先界面与可选的 `AFK-surf/Comma` 液态玻璃渲染。

## 当前正式版

| 组件 | 版本 / 标识 | 说明 |
|---|---|---|
| LSPosed APK | `dev.probe.normsg`，**v1.3.13** (`versionCode = 21`) | R8 精简正式版（`4,165,659` B，约 `3.97 MB`），Miuix 优先 + 可选 `AFK-surf/Comma` 液态玻璃，纯图标 4 Tab |
| Zygisk 模块 | `normsg_guard_zygisk`（纯脚本） | 仅把面板开关转发为 `debug.normsg.*`，无原生 Hook / WebUI |

- 正式版发布页：<https://github.com/xiaomeng2008/Ohide/releases/tag/v1.3.13>
- 完整更新日志：[CHANGELOG.md](CHANGELOG.md)
- APK SHA-256：`22a15888d5621c7428b5a5e56b27e5a28dcfbc0fca0d8c535e0d4165e04b0ad9`

## 核心特性

### 界面与交互
- **Miuix 优先原生界面**：默认关闭液态玻璃（`ui_liquid_glass = false`），使用原生 Miuix `Card` / `Switch` / `TextField` / `Button` 与悬浮胶囊底栏，低开销高稳定。
- **可选 `AFK-surf/Comma` 液态玻璃**：开启后使用 `BackdropBlurLayout`、`GlassCardView`、`GlassTabBar` 与 `TabBarLens` 实时 AGSL 折射与模糊；顶栏采用同级 `GlassTopBarOverlay` 纯渐进模糊（无叠色、无嵌套录制）。
- **跟随系统深浅色**：完全依据系统 `UI_MODE_NIGHT` 自动切换浅色/深色主题与玻璃参数，保留自定义背景图在深色模式下的清晰度。
- **统一「玻璃弹性」与柔和微动**：弹性仅调节阻尼回弹曲线（速度一致）；设置 → 交互提供「卡片跟手微动」开关（默认开），支持 360° 径向 `tanh` 柔阻尼微位移（最大约 `4dp`），无突兀按压放大。
- **可点击百分比输入与严格单调模糊**：所有百分比滑块数值支持点击弹窗直接输入；`0% → 50% → 100%` 模糊曲线严格单调平滑。
- **无界高斯外泛光**：开启「控件泛光效果」后覆盖全部开启态开关、按钮与滑块，原生 Miuix `Switch` 圆钮保持纯白实心。
- **精简体积**：启用 R8 代码混淆与资源压缩（保留 Xposed / DexKit / Comma 入口），APK 体积约 `3.97 MB`。

### 模块功能与 6 目标作用域
- **强制满分**：`ScanCircleView.m(...)` 显示 100，`vo5.k(int)` 忽略扣分
- **病毒风险强制安全**：病毒库计数归零，`VirusScanViewModel` 计数归零、列表清空
- **安装风险拦截**：`RiskDetectDataProvider` 返回空风险，`RealTimeMonitorReceiver` 跳过安装后实时扫描
- **家庭守护事件拦截**：`FamilyGuardProvider.insertSecurityEvent` 丢弃安装风险安全事件
- **反诈事件静默**：`AppRiskProvider.call` 返回 `ret=-3`，保留 `TrackWrapper.track` 拦截
- **包名过滤与风险捕获**：
  - 6 个系统安全组件独立开关（`phonemanager` / `familyguard` / `securityguard` / `packageinstaller` / `remoteguardservice` / `securepay`）
  - 已捕获风险包列表（刷新 / 清空 / 一键拉黑）与黑名单管理（包名校验、系统包与自身保护）
  - 可选「自动拉黑隐藏」（**默认关闭**）
  - **应急关闭属性**：执行 `setprop debug.normsg.pkghide 0` 可临时关闭包名过滤

## 安装与使用

1. 从 [v1.3.13 发布页](https://github.com/xiaomeng2008/Ohide/releases/tag/v1.3.13) 下载 `Ohide-v1.3.13.apk`（debug 测试签名 R8 精简包；若与旧正式签名冲突，请先卸载旧包或自行重签）。
2. 如需同步系统属性，安装/更新纯脚本模块 `normsg_guard_zygisk` 后重启设备。
3. 在 LSPosed 中启用 `dev.probe.normsg`，作用域按需勾选以下 6 个目标：
   - `com.coloros.phonemanager`
   - `com.coloros.familyguard`
   - `com.coloros.securityguard`
   - `com.android.packageinstaller`
   - `com.coloros.remoteguardservice`
   - `com.coloros.securepay`
4. 重启对应系统组件使开关与黑名单生效；如需临时关闭包名过滤，执行：
   ```sh
   setprop debug.normsg.pkghide 0
   ```

## 构建

APK 使用 `panel/` 下的 Gradle 工程构建（JDK 17 + Gradle 9.4.1）：
- Release（R8 精简）：`:app:assembleRelease`
- Debug：`:app:assembleDebug`

Zygisk 属性桥接模块：将 `zygisk/module/` 下全部内容打包为 zip 根目录。

## 许可证与致谢

- 本项目整体按 **AGPL-3.0-only** 分发，许可证全文见 [LICENSE](LICENSE)。
- 第三方组件许可证与声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)、[CREDITS.md](CREDITS.md) 与 `LICENSES/`。
- 液态玻璃渲染核心来自 **AFK-surf/Comma**（**AGPL-3.0-only**），对应源码位于 `panel/app/src/main/java/surf/comma/`。
