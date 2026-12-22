# Ohide 手机管家版

本仓库只包含手机管家/家庭守护版本，不包含微信侧 Hook 功能。

## 当前版本

| 组件 | 版本/标识 | 说明 |
|---|---|---|
| LSPosed APK | `dev.probe.normsg`，v1.1 | 基于 Ohide v1.0 重组，保留 v4.6 原版 Comma 玻璃（APK 的 classes6/7 未替换） |
| Zygisk 模块 | `normsg_guard_zygisk`，v1.1 | 属性转发、硬件 RTC 保活 `perf_syncd`、WebUI；不含微信侧 Hook |

发布页：<https://github.com/xiaomeng2008/Ohide/releases/tag/v1.1>

## 功能

- 强制满分：`ScanCircleView.m(...)` 显示 100，`vo5.k(int)` 忽略扣分
- 病毒风险强制安全：病毒库计数归零，`VirusScanViewModel` 计数归零、列表清空
- 安装风险拦截：`RiskDetectDataProvider` 返回空风险，`RealTimeMonitorReceiver` 跳过安装后实时扫描
- 家庭守护事件拦截：`FamilyGuardProvider.insertSecurityEvent` 丢弃安装风险安全事件
- 反诈事件静默：`AppRiskProvider.call` 返回 `ret=-3`，适配 `aivoicecalldetect.utils.a/b`，保留 `TrackWrapper.track` 拦截
- 微信 Hook 分支已禁用，不再接管微信

UI 开关（全部可切换，保存于 SharedPreferences）：

- 强制满分 `pm_full_score`
- 病毒风险强制安全 `pm_virus_safe`
- 安装风险拦截 `pm_install_risk`
- 家庭守护事件拦截 `pm_family_guard`
- 风险数据接口 `provider`
- 反诈事件静默 `anti_fraud`

## 安装

1. 安装 `Ohide-phone-manager-v1.1.apk`
2. 安装/更新 `normsg-guard-zygisk-v1.1-webui.zip` 后重启设备
3. LSPosed 启用 `dev.probe.normsg`，作用域至少勾选：
   - `com.coloros.phonemanager`
   - `com.coloros.familyguard`
4. 重启手机管家；开关修改后需要重启手机管家，部分项需要重启设备

## 构建

当前发布 APK 是在 `Ohide-v1.0.apk` 上做 APK 级补丁生成，脚本见 `public-build/build.py`，保留原 classes6/7（Real Comma 玻璃）。`panel/` 为面板源码参考。

Zygisk 模块：把 `zygisk/module/` 下全部内容作为 zip 根打包（`module.prop`、`customize.sh`、`zygisk/`、`bin/`、`webroot/` 等）。

## 许可证与致谢

- 本项目整体按 **AGPL-3.0** 分发；许可证全文见 [LICENSE](LICENSE)。
- 隐藏部分基于 **mfxiao（WxHelper 作者）** 的 zygisk-hide 1.4.1 与 4.x lsp 隐藏实现，经作者许可使用；鸣谢原作者。
- 第三方组件许可证与声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)、[CREDITS.md](CREDITS.md) 和 `LICENSES/`。
- Comma 玻璃材质来自 Ohide v4.6（AGPL-3.0）；对应源码已包含在 `panel/app/src/main/java/surf/comma/`。
