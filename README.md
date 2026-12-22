# 环境伪装（normsg_guard_zygisk + dev.probe.normsg）

微信 8.0.80 环境检测对抗 + 隐藏模块合并工程。由两部分组成：

| 组件 | 包名/模块 ID | 说明 |
|---|---|---|
| **Zygisk 模块** | `normsg_guard_zygisk` | 原生层隐藏（作者 WxHelper 的 zygisk-hide 1.4.1 全量合并 + 我们的双包检测/状态串/日志开关补丁）、自定义作用域 `scope.list`、KSU WebUI 控制台、硬件 RTC 保活 `perf_syncd`（含静默拉起） |
| **LSPosed APK** | `dev.probe.normsg`（面板 v1.0 / vc1；ohide v4.6 UI 走 APK 补丁） | Java 层反检测：normsg 检测点拦截（`ProbeHook` / `NativeProbeGuard`）、OPPO 手机管家风险接口拦截（`AntiFraud`/`VerifyAppResolver`）、模块隐藏（`StealthHook` → `HidePolicy.kt` / `HideFramework.kt`）、Miuix 玻璃 UI |

> 当前进度与待办见 **[HANDOVER.md](HANDOVER.md)**（2026-12-22 交接）；合并/构建/验证规范见 **[SPEC.md](SPEC.md)**。
> 历史记录见 `docs/BUILD_INDEX.md`、`docs/HANDOVER-2026-12-16.md`；反检测验证清单见 `docs/SKILL-反检测验证闭环.md`。

## 目录

```
zygisk/             Zygisk 模块源码
  jni/              C++ 源码（zygisk_hide.cpp 等，作者 1.4.0 基底 + 我们的补丁）
  module/           模块打包源（module.prop / 脚本 / bin / webroot / zygisk/arm64-v8a.so）
  build.ps1         ndk-build + 打包示例
panel/              LSPosed APK 源码（Gradle 工程，dev.probe.normsg）
                    （隐藏逻辑：HidePolicy.kt 纯策略 + HideFramework.kt 框架 Hook + StealthHook.java 入口）
tools/              合并/验证/分析脚本（作者合并重放、真机验证脚本、作者隐藏实现摘录）
author-ref/         作者 WxHelper 参考素材（3.8FIX lsp 隐藏源码、1.4.0 zygisk 源码、1.4.1 模块解包）
docs/               历史构建与交接记录、反检测验证清单
HANDOVER.md         交接手记（当前进度、待办、验证步骤）
SPEC.md             合并与交付规范（命名/合并/构建/验证门禁/红线）
```

## 构建

**APK（panel/）**：
```powershell
# 需要 JDK 17+、Android SDK（platform 37 / build-tools）、Gradle 9.9.2
& '<gradle>\bin\gradle.bat' -p .\panel assembleDebug --console=plain
# 产物: panel\app\build\outputs\apk\debug\app-debug.apk
```
首次构建前在 `panel/local.properties` 写入 `sdk.dir=<Android SDK 路径>`（本仓库不包含本机路径）。

**Zygisk 模块（zygisk/）**：
- `.so`：`ndk-build -C zygisk -j 8 NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk NDK_APPLICATION_MK=jni/Application.mk`（NDK r26d，arm64-v8a）。
- 模块 zip：把 `zygisk/module/` 下全部内容作为 zip 根打包（`module.prop`、`customize.sh`、`zygisk/` 等）。
- 重放合并补丁见 `tools/merge_author140.py` → `patch_dual.py` → `patch_extra_status.py` → `fix_soname.py`（一般无需重跑，`zygisk/jni` 已是成品）。

## 安装

1. Zygisk 模块：`ksud module install <zip>`（或 KernelSU 管理器刷入）→ 重启。
2. APK：`adb install -r app-debug.apk` → 在 LSPosed 管理器中启用并勾选作用域 `com.tencent.mm` → 重启微信。
3. 验证步骤与设备注意事项见 [HANDOVER.md](HANDOVER.md) §5。

## 说明 / 致谢

- **隐藏部分鸣谢：mfxiao（WxHelper 作者）**。LSPosed 隐藏策略/框架层隐藏（`ModuleHidePolicy` / `ModuleHideHook` 及 `StealthHook` 的实现来源）基于 **WxHelper**（`wxhelper-zygisk-hide` 1.4.1、WxHelper 4.0/4.1 lsp 隐藏代码）；隐藏部分的版权与功劳归原作者 mfxiao。
- 其余面板/工具逻辑为自有实现；`author-ref/` 为作者参考素材，仅作本地对照。
- `tools/` 中的脚本路径为开发机绝对路径，换机后需按实际路径调整。
- 仅供个人学习/研究使用；请遵守当地法律法规与软件许可。
