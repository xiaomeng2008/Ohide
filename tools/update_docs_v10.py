# -*- coding: utf-8 -*-
import os

mm = r"D:\deepseekharrnes\work\mm"


def edit(name, reps):
    p = os.path.join(mm, name)
    t = open(p, encoding="utf-8").read()
    for a, b in reps:
        if a not in t:
            print("  WARN not found in", name, ":", a[:60])
        t = t.replace(a, b)
    open(p, "w", encoding="utf-8", newline="\n").write(t)


# HANDOVER
edit("HANDOVER-2026-12-22.md", [
    ("zygisk 升至 `v4.5-webui / vc47`（作者最新 `__open_2/__openat_2` 修复）",
     "zygisk 现为 `v1.0 / vc1`（GitHub 首发版本号，原 v4.5/vc47；作者最新 `__open_2/__openat_2` 修复）"),
    ("ohide v4.6 APK 已叠加新隐藏类（新测试签名，见 §9.3）",
     "ohide v4.6 UI APK 已叠加新隐藏类并定为 `v1.0 / vc1`（`Ohide-v1.0.apk`，新测试签名，见 §9.3/§10）"),
    ("`v4.4-webui / vc46` 已被 §9 的 `v4.5-webui / vc47` 取代",
     "`v4.4-webui / vc46` 已被 §9 的合并版取代，现版本号定为 `v1.0 / vc1`"),
    ("`环境伪装-zygisk-v4.5-webui.zip`", "`环境伪装-zygisk-v1.0-webui.zip`"),
    ("version=v1.0-webui", "version=v1.0"),
    ("module.prop` = `v4.5-webui / vc1`", "module.prop` = `v1.0 / vc1`"),
    ("module.prop` = `v4.5-webui / vc47`", "module.prop` = `v1.0 / vc1`"),
    ("（333,779 B，12 条目，sha256 `f5b5ad013965542d8c21af11226f2e4dad0f36c0c392250bf915359a60f4fbc6`）",
     "（333,763 B，12 条目，sha256 `f114e7c2c02a534e68a79dc5d4f9846f8790001a261459c3adfe8ead2b39cd23`；`customize.sh`/`webroot` 文案同步为 v1.0 + 4.1）"),
    ("版本：`module/app/build.gradle.kts` → versionCode 9 / versionName 1.8；`assembleDebug` 构建成功（JDK17 + Gradle 9.9.2）。",
     "版本：`module/app/build.gradle.kts` → versionCode 1 / versionName 1.0（GitHub 首发）；`assembleDebug` 构建成功（JDK17 + Gradle 9.9.2）。"),
    ("`session_20261222-merge/Ohide-glass-chrome-v4.6-hide41.apk`（36,830,332 B，sha256 `7a3b5454c4691275b82741a8cc7aa77b538dfad85274b8cb08049ee5e81b5dec`），保留 v4.6 UI（GlassRoot/GlassBarOptics 等）与包内 1.7(8)。",
     "`work/mm/Ohide-v1.0.apk`（36,830,332 B，sha256 `e90ec0f56449785876453452ce1f705a1f970c460c4709389a69b0412992a838`），保留 v4.6 UI（GlassRoot/GlassBarOptics 等），包内 Manifest 已改为 versionCode 1 / versionName 1.0。"),
    ("`/sdcard/v45.zip`", "`/sdcard/v10.zip`"),
    ("模块 v4.5：先真机验证 §5.3", "模块 v1.0：先真机验证 §5.3"),
])

# README
edit("README.md", [
    ("`module.prop` = `v4.5-webui / vc47`，已打包 `环境伪装-zygisk-v4.5-webui.zip`；**未安装、未真机验证**。",
     "`module.prop` = `v1.0 / vc1`，已打包 `环境伪装-zygisk-v1.0-webui.zip`；已安装，模块行为验证通过（版本标签重启后完全生效）。"),
    ("`versionCode 9 / 1.8`；ohide v4.6 UI 版本已叠加新隐藏类（`session_20261222-merge\\Ohide-glass-chrome-v4.6-hide41.apk`，新测试签名）；均未真机验证。",
     "`versionCode 1 / 1.0`；ohide v4.6 UI 已叠加新隐藏类并定为 `Ohide-v1.0.apk`（新测试签名）；真机验证通过（日志见 HANDOVER §10）。"),
    ("| `环境伪装-zygisk-v4.5-webui.zip` | 最新合并版（作者 4.1 源码），待安装验证 |",
     "| `环境伪装-zygisk-v1.0-webui.zip` | GitHub 首发版（作者 4.1 源码合并），已真机验证 |\n| `Ohide-v1.0.apk` | GitHub 首发版面板（ohide v4.6 UI + 新隐藏逻辑），已真机验证 |"),
])

# SPEC
edit("SPEC.md", [
    ("（当前 `v4.5-webui / 47`，作者 4.1 源码合并版）", "（当前 `v1.0 / 1`，GitHub 首发；作者 4.1 源码合并版）"),
    ("（当前 9 / 1.8，已合入 4.0/4.1 隐藏逻辑）", "（当前 1 / 1.0，GitHub 首发；已合入 4.0/4.1 隐藏逻辑）"),
    ("`环境伪装-zygisk-v4.5-webui.zip`", "`环境伪装-zygisk-v1.0-webui.zip`"),
    ("'/sdcard/v45.zip'", "'/sdcard/v10.zip'"),
])

# README-deliver
edit("README-deliver.md", [
    ("（面板 v1.8 / vc9；ohide v4.6 UI 走 APK 补丁）", "（面板 v1.0 / vc1；ohide v4.6 UI 走 APK 补丁）"),
])
print("docs updated")
