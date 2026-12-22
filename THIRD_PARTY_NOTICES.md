# Third-Party Notices

## WxHelper（mfxiao）

- 用途：隐藏/反检测实现（LSPosed 框架隐藏、模块隐藏策略、类加载/调用栈/文本过滤等）。
- 来源：WxHelper / `wxhelper-zygisk-hide`（1.4.1 及 4.x lsp 隐藏源码）。
- 说明：隐藏部分基于原作者实现；鸣谢原作者 **mfxiao**。仅经作者许可修改/使用；对外分发前请确认作者授权范围。

## Glasmio

- 来源：https://github.com/NEORUAA/Glasmio
- 许可：Apache License 2.0；包含 AndroidLiquidGlass 归属（见许可证文本）。
- 修改：本地 `GlasmioOptics` / `GlasmioButtonMaterial` 适配器将上游着色器接入自有 View 管线。

## Comma（liquid glass）

- 来源：https://github.com/afk-surf/comma
- 许可：GNU AGPL-3.0（本私有仓库当前版本使用；**公开版将替换 Comma 代码**，公开前需移除）。

## DexKit

- 来源：https://github.com/luckypray/DexKit
- 许可：`Core/` 为 LGPL-3.0；其余为 Apache-2.0。APK 内 `libdexkit.so` 为未修改的 Core 库。

## 其他

- Miuix（compose-miuix-ui/miuix）：Apache-2.0
- AndroidX / Jetpack Compose / Kotlin：Apache-2.0
- Xposed API 82：Apache-2.0

各许可证全文见 `LICENSES/`（发布前补齐）。
