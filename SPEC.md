# 合并与交付规范（normsg-guard）

> 适用于本仓库的 zygisk 模块（`normsg_guard_zygisk`）与 LSPosed APK（`dev.probe.normsg`）。
> 新会话合并作者 WxHelper 更新、构建、验证、发版时按本规范执行；具体进度与待办见当前交接手记（交付包内为 `HANDOVER.md`，工作区为 `HANDOVER-2026-12-22.md`）。

---

## 1. 命名与版本

| 项 | 固定值/规则 |
|---|---|
| Zygisk 模块 ID | `normsg_guard_zygisk`（**不可改**，与用户手机上的安装/升级路径绑定） |
| 模块源目录 | `zygisk/module/`（zip 根 = 该目录内容，**不能多一层 `module/`**） |
| 模块版本 | `version=vX.Y-webui`、`versionCode` 单调递增（当前 `v1.0 / 1`，GitHub 首发；作者 4.1 源码合并版）；每次改动模块源都同步 `module.prop` |
| 模块 `.so` | 构建产物名 `libnormsg_hide.so`，打包时复制为 `zygisk/arm64-v8a.so` |
| APK 包名 | `dev.probe.normsg`（**不可改**；xposed_init = `dev.probe.normsg.ProbeHook`，LSPosed 作用域 `com.tencent.mm`） |
| APK 版本 | `app/build.gradle.kts` 的 `versionCode` 单调递增、`versionName` 语义化；改隐藏逻辑时升（当前 1 / 1.0，GitHub 首发；已合入 4.0/4.1 隐藏逻辑） |
| APK 源目录 | `panel/`（Gradle 工程，`settings.gradle.kts` 根项目名 `NormsgGuard`） |
| 作者对应物 | zygisk = `wxhelper-zygisk-hide`（1.4.1）；lsp = WxHelper APK（4.0 / 3.8FIX 源码） |

产物命名约定：
- 模块 zip：`环境伪装-zygisk-v<版本>-webui.zip`
- APK：`环境伪装-面板-v<版本>-<主题>.apk`
- 中间产物/备份不进入发布包（`.bak`、`*.i64`、旧版 zip）。

---

## 2. 合并规范

### 2.1 Zygisk 侧（作者 `zygisk-hide`）

- **基底**：作者源码为基底（当前 1.4.0 源码 + 1.4.1 脚本），我们的补丁**只保留 4 类**：
  1. 双包检测：`dev.probe.normsg` 视为自包（`kObfSelfModulePackage2`）；
  2. 状态串附加：`;wechat_installed=1;wechat_adapted=1;wechat_vc=3220`；
  3. 运行期日志门控：`WxhLogEnabled()`（`persist.sys.wxh.log=1`）+ `WxhLogPrint`（dlopen liblog，不增加 DT_NEEDED）；
  4. 模块打包/适配：模块 ID `normsg_guard_zygisk`、MODDIR、内置 `dev.probe.normsg`、`scope.list` 读取（作者 `MatchesCustomScopeList` + `getModuleDir`）、`.normsg_*.bak` 备份命名、`perf_syncd`/`wxh_ctl.sh`/`webroot` 的路径与文案。
- **合并作者更新**：逐文件 diff（作者旧版 vs 新版），把作者新增逻辑**手动移植**进我们的适配版，**不要**整文件覆盖丢掉上面的适配；同步检查 `.so` 是否变化（作者 1.4.1 的 so 与 1.4.0 相同 → 不重建）。
- **重放脚本**：`tools/merge_author140.py` → `patch_dual.py` → `patch_extra_status.py` → `fix_soname.py` 仅用于从作者原版重建；**重跑会覆盖 `zygisk/jni/`**，非必要不跑。
- **版本差异记录**：每次合并把「作者改了什么 / 我们保留了什么 / 验证结果」写进 `docs/BUILD_INDEX.md`。

### 2.2 LSPosed 侧（作者 WxHelper APK → 我们的 `dev.probe.normsg`）

- **合并对象**：只合并**隐藏/反检测**相关逻辑（`ModuleHidePolicy`、`ModuleHideHook` 的框架隐藏部分、文本清洗规则）；**不**合并作者的聊天/朋友圈/转账等业务功能与 UI。
- **基底**：我们的 `panel/` 工程与 `ProbeHook`/`NativeProbeGuard`/`AntiFraud`/`VerifyAppResolver` 等功能保持不变；隐藏增强放在 `HidePolicy.kt`（纯策略）+ `HideFramework.kt`（框架层 Hook），`StealthHook.java` 只保留 `install(ClassLoader)` 稳定入口。
- **必须保留的语义**：
  - `Config.isCoexist()` = true 时：只隐藏 `dev.probe.normsg`（不隐藏 `com.mfxiao.wxhelper`），跳过栈/文本 hook（避免干扰作者模块）；
  - `Config.isCoexist()` = false 时：隐藏超集名单（含作者 14 个 + 我们的扩展包名）与文本标记；
  - `xposed_init` 仍为 `ProbeHook`；不新增 `assets/xposed_init` 条目；
  - 不引入 DexKit 强依赖到隐藏层；`NativeProbeGuard` 的硬编码反射方案继续可用（可选改 DexKit 只在确有收益时做，并保留兜底）；
  - 不改变 `ProbeHook` 对 normsg/手机管家的拦截行为与 `Config.propBool` 属性兜底。
- **移植方式**：直接移植作者 Kotlin 文件（`HidePolicy.kt`、`HideFramework.kt`），包名统一 `dev.probe.normsg`；去掉对 `BuildConfig`/`ModuleSettings`/`DyDexKit*`/`WxLog` 的依赖，改用我们的常量、`Config` 开关、`android.util.Log`；coexist 时 `HidePolicy.coexistMode=true` 只隐藏自身并跳过栈/文本 hook。
- **参考**：`author-ref/lsp-hide/`；差异清单见 `HANDOVER.md` §3。

### 2.3 第三方代码与素材

- 作者源码/APK 属第三方素材：`author-ref/` 仅作本地对照，**是否随仓库公开自行决定**；公开时在 README 致谢并注明基于 WxHelper 1.4.1 / 4.0。
- 不把作者 APK 的「自动刷入伴生模块」产物打进我们的包；不使用作者的 uninstall 脚本。

---

## 3. 构建规范

### 3.1 Zygisk

- NDK r26d；`Android.mk`：`-std=c++17 -O2 -fvisibility=hidden -fno-exceptions -fno-rtti -Wall -DWXH_ENABLE_LOG`；`LOCAL_LDLIBS :=` 为空（**不链接 `-llog`**）；`LOCAL_LDFLAGS := -Wl,--exclude-libs,ALL -Wl,-soname,libnormsg_hide.so`（SONAME 必须正确，旧版坏成 `--no-undefined` 已修）。
- 命令：
  `ndk-build -C zygisk -j 8 NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk NDK_APPLICATION_MK=jni/Application.mk` → `zygisk/libs/arm64-v8a/libnormsg_hide.so`。
- 特性门控：`WXH_ENABLE_LOG` 常开（默认静默，由属性控制输出）；不要在 release 版去掉 `#ifdef WXH_ENABLE_LOG` 结构。

### 3.2 APK

- 工具链：Gradle 9.9.2（`work/tools/gradle-9.9.2/gradle-9.9.2/bin/gradle.bat`）、AGP 9.1.0、Kotlin Compose 2.4.20、compileSdk/targetSdk 37、minSdk 33、JDK 17+（**若系统 java 27 导致 `JdkImageTransform ... core-for-system-modules.jar` 失败，用 JDK 17：`C:\Users\xiaom\.jdks\ms-17.0.19`**，设置 `JAVA_HOME` 后重试）。
- `panel/local.properties` 不提交：`sdk.dir=<Android SDK 路径>`（Windows 反斜杠转义）。
- 命令：`gradle -p panel assembleDebug --console=plain` → `panel/app/build/outputs/apk/debug/app-debug.apk`。
- 依赖锁定：AGP/Kotlin/miuix/dexkit 版本见 `panel/app/build.gradle.kts`；不要随意升级依赖，改依赖需重新验证 UI 与 Xposed API 兼容。

### 3.3 打包

- 模块 zip 根目录必须直接包含 `module.prop`、`customize.sh`、`zygisk/…`、`bin/…`、`webroot/…`、`skip_mount`。
- 打包前检查：脚本全部 LF、`sh -n` 语法通过（git bash `bash -n` 可做）；`module.prop` 版本号正确；`perf_syncd`/`wxh_ctl.sh` 可执行位（zip 内权限由 Magisk/KSU 安装脚本 chmod，`customize.sh` 已处理）。

---

## 4. 验证门禁（每次改动 `.so` / 脚本 / APK 后必须过）

真机：OnePlus PLK110 / Android 17 / KernelSU / Zygisk Next 1.5.2-864 / LSPosed 2.2.1 / 微信 8.0.80 (3220) / 序列号 `3B15B5002NM00000`。
**任何 `.so` 或模块脚本改动都需要重启**；开机后等 2–3 分钟再启动微信。

| # | 检查项 | 通过标准 |
|---|---|---|
| 1 | 非目标进程零残留 | `settings` maps=0、`system_server` maps=0 |
| 2 | 微信映射 | `grep -c normsg_guard_zygisk /proc/$(pidof com.tencent.mm)/maps` = **4** |
| 3 | 本机隐藏就绪 | logcat `PerfCache`/`WxHelper.ZygiskHide`：`CFI shadow 自登记完成: ok=1 execSegs=1`、`Zygisk 伴生模块就绪 (JNI+PLT): self=0 jniHook=1`、`RSA 验签成功: mode=b` |
| 4 | 方案 A 行为 | `denylist_enforce=2` 时 `memory_type=0`、`linker=0`；`status`：`actualMemoryType=0`、`actualLinker=0`、`mismatch=false` |
| 5 | 自定义作用域 | `scope-add com.coloros.alarmclock` → 时钟 app maps=4；`scope-del` 后回收 |
| 6 | 保活 | `keepalive on` → `state.json` 生成；`keepalive-silent on/off` → `silent_revive.flag` 切换且 `status.keepAlive.silentRevive` 正确；`off` 可停 |
| 7 | 控制台 | `wxh_ctl.sh status` JSON 合法；WebUI（index.html + console.html）可打开 |
| 8 | 崩溃 | 与 `normsg`/`ZygiskHide` 相关崩溃 = **0**（无关进程 `init` 等 FATAL 不计） |
| 9 | 日志 | 调试时 `persist.sys.wxh.log=1` 有输出；**收尾设回 0** |
| 10 | APK | 安装后微信启动正常、normsg/手机管家拦截仍生效、与 WxHelper 共存正常、隐藏生效（logcat 无 `dev.probe.normsg`/`LSPosed` 栈） |

已知非回退项：
- `PLT Hook 提交完成: committed=0`（`plt_ok=0`）是作者 1.4.0 同款行为，不影响功能；
- 重启后若先开 `am start` 报 `Activity class ... does not exist`，等待/重试即可（勿判为模块故障）。

脚本：`tools/v49.sh`（首轮验证）、`tools/v50.sh`（#50 终验）、`tools/vfinal_sum.sh`、`tools/vfinal_wxh.sh`；用 push + `su -c 'sh …'` 执行。
更完整的反检测验证方法（静态位置/运行时触发/输出验证三件套）见 `docs/SKILL-反检测验证闭环.md`。
验收后把结果写入 `docs/BUILD_INDEX.md`（版本、so/APK hash、重启序号、各检查项结果、发现的问题）。

---

## 5. 交接与文档规范

- **每次里程碑**新建 `HANDOVER-YYYY-MM-DD.md`（或更新当前 `HANDOVER.md`），必含：
  1. 一句话现状（已完成 / 未完成 / 当前设备状态）；
  2. 素材版本核对（作者 zip/APK 的版本与 md5、是否与旧版相同）；
  3. 改动清单（文件 → 改了什么）；
  4. 未完成项与验证状态（**明确哪些还没装/没测**）；
  5. 构建/安装/验证命令与工具路径；
  6. 已知坑/红线；
  7. 产物哈希。
- `docs/BUILD_INDEX.md` 追加式记录每个版本，不改写历史条目。
- 文档用中文、UTF-8、LF；命令给绝对路径（本机）；不要写「已验证」除非真机跑过并贴证据。
- 交接包结构保持：`zygisk/`、`panel/`、`tools/`、`author-ref/`、`docs/`、`README.md`、`HANDOVER.md`、`SPEC.md`。

---

## 6. 红线（不可违反）

- `api_table` 布局（作者 1.4.0 版）：`impl, registerModule, hookJniNativeMethods, pltHookRegister, exemptFd(+0x20), pltHookCommit(+0x28), connectCompanion, setOption(+0x38), getModuleDir, getFlags`；`Api` 顺序不同，**别混用**。
- **不要**把 `.so` 换成作者原版（338,088 B）；**不要**清除非目标进程 ELF 头（非目标只 `setOption(DLCLOSE)`）；`PrepareUnmapSelfPlan` 只用于目标进程。
- **不要**运行作者模块的 uninstall 脚本；**不要**点作者 APK 的「自动刷入伴生模块」；**不要**联系作者。
- 关闭 `persist.sys.wxh.log` 后再交付；重启前先告知用户。
- 不在日志/文档/仓库里泄露个人信息或本机敏感路径（`local.properties`、签名、cookie 等）。
- 未经用户确认，不推送/不改写用户 GitHub 仓库；上传前 `git status` 复核。

---

## 7. 快速命令卡

```powershell
# 路径
$py='C:\Users\xiaom\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe'
$ndk='D:\deepseekharrnes\work\tools\android-ndk-r26d\android-ndk-r26d'
$gradle='D:\deepseekharrnes\work\tools\gradle-9.9.2\gradle-9.9.2\bin\gradle.bat'
$adb='C:\Users\xiaom\AppData\Local\Android\Sdk\platform-tools\adb.exe'; $d='3B15B5002NM00000'

# 构建 APK（工作区源目录为 module\；交付包/repo 内对应 panel\）
$env:JAVA_HOME='C:\Users\xiaom\.jdks\ms-17.0.19'
& $gradle -p 'D:\deepseekharrnes\work\mm\module' assembleDebug --console=plain

# 构建 .so（一般不用）
& "$ndk\ndk-build.cmd" -C 'D:\deepseekharrnes\work\mm\zygisk' -j 8 NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk NDK_APPLICATION_MK=jni/Application.mk

# 安装模块 + 重启
& $adb -s $d push 'D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.0-webui.zip' '/sdcard/v10.zip'
& $adb -s $d shell "su -c 'ksud module install /sdcard/v45.zip'"
& $adb -s $d reboot
```
