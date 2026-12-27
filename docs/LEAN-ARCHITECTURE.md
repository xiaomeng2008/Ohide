# Ohide 精简架构说明（`refactor/lean-props-only`）

本分支将 `Ohide-private` 精简为**零原生 `.so`、零微信重复 Hook** 的轻量组合，只保留手机管家与家庭守护相关能力，以便与**未修改的原版 `mfxiao` `wxhelper_zygisk_hide`** 长期无冲突搭配使用。

## 1. 移除了什么

- **微信侧 Xposed Hook 与重复隐藏层**：
  - 从 `xposedscope` 与 `ProbeHook.java` 中移除了 `com.tencent.mm`、`z26.e.a`、`mv3.a.run` 及 `normsg c$p` 遍历日志。
  - 删除了重复的微信框架隐藏与探测文件：`StealthHook.java`、`HidePolicy.kt`、`HideFramework.kt`、`NativeProbeGuard.java`、`ArtDump.java`、`DexTracer.java`、`EnvProbe.java`。
- **面板中已失效的微信开关与旧诊断**：
  - 移除了 `root_scan`、`orim`、`coexist`、`native_log` 等开关及 `/proc/*/maps` 探测。
- **自定义 Zygisk C++ 分叉**：
  - 移除了 `zygisk/jni/`、`build.ps1`、`build_zygisk.ps1`、`compatible_hashes.txt`、`webroot/`、`bin/`、`zygisk/arm64-v8a.so` 等需要 NDK 维护的文件（历史仍保留在 git 中）。

## 2. 保留了什么

- **`AppRiskProvider.call()` 返回 `ret=-3`**：仍在 `com.coloros.phonemanager` 进程内拦截并返回“无可比对数据”。
- **手机管家增强与反诈静默**：`PhoneManagerBoost.java`（强制满分、病毒安全、安装风险与实时扫描跳过）、`AntiFraud.java`、`VerifyAppResolver.kt`。
- **家庭守护拦截**：`FamilyGuardBlock.java` 与 `FamilyGuardEntry.java`（拦截风险安装安全事件），并已将 `com.coloros.familyguard` 加入 `xposedscope`。
- **配置与开关**：`Config.java`、`ConfigProvider.java`、`BoostFlags.java`、`Settings.java`。
- **纯脚本属性桥接模块（`normsg_guard_zygisk`）**：位于 `zygisk/module/`，仅包含 `module.prop`、`post-fs-data.sh`、`service.sh` 三个文件，兼容 Android 15–17：
  - 同时扫描 `/data/data/dev.probe.normsg/shared_prefs/normsg.xml` 与 `/data/misc/apexdata/*/prefs/dev.probe.normsg/normsg.xml`（取最新文件）。
  - 在 `post-fs-data` 与 `service`（解锁后最多重试 60 次 × 2 秒 = 120 秒）同步以下 6 个属性：
    - `pm_full_score` → `debug.normsg.pmfullscore`
    - `pm_virus_safe` → `debug.normsg.pmvirus`
    - `pm_install_risk` → `debug.normsg.pminstallrisk`
    - `pm_family_guard` → `debug.normsg.pmfamilyguard`
    - `provider` → `debug.normsg.provider`
    - `anti_fraud` → `debug.normsg.antifraud`

## 3. 如何与原版 `mfxiao` `wxhelper_zygisk_hide` 搭配

1. **微信隐藏**交给未修改的官方原版 `wxhelper_zygisk_hide`（直接随上游更新，无需再手动维护自定义 `.so` 或 C++ 补丁）。
2. **手机管家与家庭守护**交给本分支构建的 Ohide 面板 APK，在 LSPosed 中作用域勾选：
   - `com.coloros.phonemanager`（手机管家）
   - `com.coloros.familyguard`（家庭守护）
   - **不要**再把 `com.tencent.mm` 勾选进 Ohide。
3. **属性桥接**刷入 `Ohide-props.zip`（模块 ID 为 `normsg_guard_zygisk`，与 `wxhelper_zygisk_hide` 完全不同，无文件或 Hook 冲突）。
4. 在面板「设置 → 运行状态」中可直接看到 `normsg_guard_zygisk` 版本、6 个 `debug.normsg.*` 属性实时值，以及是否同时检测到原版 `wxhelper_zygisk_hide`。

## 4. 打包 `Ohide-props.zip`（无需 NDK）

```bash
python zygisk/package_props.py
```

脚本会强制使用 Unix LF 换行符，并按 `0755`（`.sh`）/ `0644`（`module.prop`）写入 zip，同时输出 SHA-256。
