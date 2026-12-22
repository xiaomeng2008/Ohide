# normsg-guard v1.0 发布说明

首个 GitHub 公开版本：Zygisk 模块 `normsg_guard_zygisk` 与 Ohide 面板 `dev.probe.normsg`。
对应 ohide v4.6 UI（底栏独立采样修复）与作者 WxHelper 4.1 隐藏逻辑合并版。

## 发布物

| 文件 | 说明 |
|---|---|
| `环境伪装-zygisk-v1.0-webui.zip` | Zygisk 模块 v1.0 / vc1（作者 4.1 最新 `zygisk_hide.cpp` + 1.4.1 脚本 + 我们的补丁） |
| `Ohide-v1.0.apk` | Ohide 面板 v1.0 / vc1（ohide v4.6 UI + 4.0/4.1 隐藏逻辑移植；**测试证书**） |
| `normsg-guard-v1.0-src.zip` | 完整源码（`panel/`、`zygisk/`、`tools/`、`docs/`、`author-ref/`） |

校验值见 `SHA256SUMS.txt`。

## 本版要点

- **Zygisk**：升级作者 4.1 的 `zygisk_hide.cpp`（`__open_2`/`__openat_2` 独立入口与原指针、`__openat` PLT hook），保留双包检测、extra status、运行期日志门控、soname 修复。
- **LSPosed 面板**：新增 `HidePolicy.kt` + `HideFramework.kt`（移植作者 `ModuleHidePolicy` / `ModuleHideHook` 框架层：PM/AM/栈/ClassLoader/`loadClass` 拦截），`StealthHook.java` 仅保留稳定入口。
- **界面**：沿用 ohide v4.6 玻璃底栏（独立采样、滚动实时折射），Manifest 版本改为 `1.0 (1)`。
- **手机管家**：`VerifyAppResolver` 已采用 DexKit 三级定位（strict/medium/loose + 缓存 + 签名兜底），无需按版本硬编码。

## 安装提示

1. 模块：KernelSU 刷入 `环境伪装-zygisk-v1.0-webui.zip` → 重启。
2. APK：`Ohide-v1.0.apk` 使用测试证书（CN=ohide-merge-test），若已安装旧测试签名版本无法覆盖，请先卸载或改用你的正式签名重签。
3. 首次开机后若 LSPosed 未注入微信，重启微信（`am force-stop` 后再启动）即可。

## 已验证（2026-12-22，OnePlus PLK110 / Android 17 / 微信 8.0.80 3220）

- 模块：`moduleLoaded=1`、`enforceDenylist=2`、`memoryType=0`、`linker=0`、`mismatch=0`；微信 maps=4，settings/system_server maps=0；CFI shadow ok、JNI+PLT 就绪、无相关崩溃。
- 面板：`loaded com.tencent.mm`、`hide framework pm=true stack=true cls=true coexist=true`。
- 未覆盖：完整检测面逐项触发、长时间稳定性；详见 `docs/HANDOVER.md`（交付包内）§10。

## 已知问题修复

- 早期 v1.0 构建在 Android 17 真机启动微信白屏：`ClassLoader.loadClass` hook 内调用 Kotlin `startsWith(ignoreCase=...)` 扩展导致延迟类加载递归死锁（ANR trace 指向 `HidePolicy.isHiddenClassName` ↔ `StringsKt__StringsKt`）。当前 `Ohide-v1.0.apk` 已修复（`HidePolicy` 改用 String 成员方法、非空预热门、loadClass hook 入口 reentry 守卫），实测微信主界面正常；详见 `HANDOVER` §11。
- 诊断页 `原生模块活动=false`：`StatusProbe` 旧日志匹配导致；已改为读微信进程 maps 并兼容 `hide framework pm=… cls=…` 新日志。`已处理服务/服务总数` 需临时 `persist.sys.wxh.log=1` 并重启微信才显示（实测 18/18）。

## 许可 / 第三方

- **隐藏部分鸣谢 mfxiao（WxHelper 作者）**：隐藏功能基于 WxHelper（zygisk-hide 1.4.1、4.0/4.1 lsp 隐藏实现），版权与功劳归原作者。
- 面板 UI 含 AGPL-3.0 的 Comma liquid glass 代码，公开分发需遵守 AGPL 并保留 NOTICE。
- `author-ref/` 为作者 WxHelper 的参考源码/模块解包，仅供本地对照；公开仓库前请自行决定是否移除或取得许可。
- 仅供个人学习/研究使用，请遵守当地法律法规与软件许可。
