# 交接手记 — 环境伪装（WxHelper 1.4.1 + 4.0 合并）2026-12-22

> 写给下一个会话：读完这份直接开工，不用重查。
> 源码包：`D:\deepseekharrnes\work\mm\normsg-guard-v1.0-src.zip`（同内容目录 `deliver-20261222\normsg-guard\`，已 `git init` 提交在 `main`）。
> 目标：**合并作者 WxHelper 的 lsp 更新 → 构建 APK → 打包模块 → 真机验证 → 上传 GitHub**。
>
> **路径约定**：本文同时供工作区 `work\mm\` 与交付包 `normsg-guard/` 使用——包内 `panel/` = 工作区 `module/`；包内 `tools/` = 工作区 `session_20261214-15/` 的精选脚本 + 作者隐藏实现摘录（`mhh_pm.txt`、`mhp_struct.txt` 等）；包内 `docs/` = 工作区 `BUILD_INDEX.md`、`HANDOVER-2026-12-16.md`、`SKILL-反检测验证闭环.md`。工作区根目录的旧版本/旧脚本已归档到 `archive/`（清单见 `archive\MANIFEST-2026-12-22.md`）。

---

## 0. 一句话现状

- **12/22 晚已合并作者 4.1 最新源码 + ohide v4.6 隐藏面；版本号定为 `v1.0 / vc1` 并完成真机验证（见 §9/§10）**：zygisk 为 `v1.0 / vc1`（原 v4.5/vc47；作者最新 `__open_2/__openat_2` 修复）；lsp 隐藏已移植进 `panel`（`HidePolicy.kt` + `HideFramework.kt`，原 `StealthHook` 变为薄入口）；ohide v4.6 UI APK 已叠加新隐藏类并定为 `v1.0 / vc1`（`Ohide-v1.0.apk`，新测试签名，见 §9.3/§10）。
- **zygisk 侧已按作者 1.4.1 合并完脚本**（12/16 晚；`v4.4-webui / vc46` 已被 §9 的合并版取代，现版本号定为 `v1.0 / vc1`），**已安装并真机验证（§10）；设备重启后 v1.0 更新完全生效**。
- **lsp 侧（我们的 APK `dev.probe.normsg`）还没合并**：目前 v1.7（vc8），隐藏逻辑仍按 WxHelper 1.4 的 `ae1/xd1` 对齐；作者最新源码（3.8FIX）的隐藏增强见 §3，按 §4 的步骤移植即可。
- `.so` **不需要重建**：作者 1.4.1 的 `.so` 与 1.4.0 **字节相同**（md5 `082e470f`）；我们保留自己的合并版（md5 `8f6d7be2…`，353,768 B）。
- 手机上现在是：模块 **v4.3-webui (vc45)**（旧脚本）+ 面板 **1.7**；WxHelper 已升到 **4.2 (vc40)**（比我们手上的 4.0 APK 更新，未分析；4.0 与 3.8FIX 隐藏逻辑一致，见 §3.2）。

---

## 1. 背景与素材（先说清版本关系，避免再绕）

| 文件/来源 | 结论 |
|---|---|
| `C:\Users\xiaom\Downloads\WEIXINDAOCHU-master.zip`（40,703,444 B，md5 `06125528…`） | **与 12/15 旧 zip 完全相同**，是 **3.8FIX / vc36** 源码，不含 4.0 源码。作者 lsp 隐藏源码就以它为准（`app/src/main/java/com/mfxiao/wxhelper/lsp/hook/hide/`）。 |
| `C:\Users\xiaom\AppData\Local\Temp\wxhelper-zygisk-hide1.4.1.zip`（318,095 B） | 1.4.1 模块。**`.so` 与 1.4.0 相同**（md5 `082e470f…`，338,088 B）；变化在脚本 + `perf_syncd` + 控制台。已解包在 `work\auth_141\`。 |
| `C:\Users\xiaom\AppData\Local\Temp\WxHelper4.0.apk`（20,077,134 B，md5 `7e59e889…`） | 4.0（vc38）。已拉一份到 `work\wxhelper40\wxhelper40.apk` 并 jadx 反编译到 `work\wxhelper40\jadx\`。内嵌伴生模块为 **1.4.1 (vc7)**。 |
| 手机当前 WxHelper | **4.2 (vc40)**（12/22 查看）。手头没有 4.2 APK；如需要可先从手机 `pm path com.mfxiao.wxhelper` 拉取再分析。 |

### 1.1 4.0 vs 3.8FIX 的核对结论（lsp 侧）

- **隐藏逻辑一致**：隐藏包名单（14 个）、类前缀、文本标记、`/proc/self/wxhb/` 绑定协议、`wechat_installed / wechat_adapted / wechat_vc` 状态键、`ack:` 完全一致（反编译类：`o0/tj3`=隐藏策略、`o0/qa6`=绑定校验、`o0/pa6`=attestation）。
- 4.0 的变化主要是**功能更新**：群成员角色标签、朋友圈原图、转发 9 人上限解除、@昵称插入、后台静默拉起 UI、来点免打扰、AI 相关文案等（新中文文案 185 条，与隐藏无关）。
- 4.0 对伴生的依赖：提示刷入 v1.4.1、`CompanionBundleSpec(moduleVersion=v1.4.1, moduleVersionCode=7)`、保活 `silent_revive.flag` / `revive_mode`。
- **结论：lsp 合并以 3.8FIX 源码为准**（`author-ref/lsp-hide/`），4.0 APK 仅作常量核对；4.2 如有需要再拉 APK 核对隐藏名单是否变化。

---

## 2. 已完成：zygisk 侧 1.4.1 合并（12/16 晚，未安装验证）

源目录：`work\mm\zygisk\module\`（旧版备份 `work\mm\zygisk\module.v43bak\`）。

| 文件 | 变更（1.4.0 → 1.4.1 合并进我们的适配） |
|---|---|
| `customize.sh` | 方案 A 安装时同时写 `memory_type=0` + `linker=0`；`backup_and_set_opt` 通用化（备份 `.normsg_${OPT}.bak`）；`LEGACY_MOD_MODE` 迁移保留我们三处候选；ui_print 改为 v4.4-webui / 合并 1.4.1；保留末尾 `set_perm_recursive` |
| `post-fs-data.sh` | 方案 A（mode=2）时同步 `memory_type=0` + `linker=0`（`zygiskd memory-type default` / `linker system`）；mode=none 不动任何 ZN 配置；**保留我们的 prefs→props 转发**（任何模式都执行） |
| `uninstall.sh` | 恢复 `denylist_enforce` / `memory_type` / `linker` 三项（`.normsg_*.bak`），按备份值调用对应 `zygiskd` 命令；保留保活清理 |
| `bin/wxh_ctl.sh` | 以 1.4.1 为底重写：`set-mode` 方案 A 写 `memory_type/linker=0`；`status` 增加 `actualMemoryType` / `actualLinker`、`keepAlive.silentRevive`、`mismatch` 冲突判断（mode=2 时 mem/linker 被打开也报冲突）；保留我们的适配（MODDIR、内置 `dev.probe.normsg`、`SCAN_PAT` 含 `normsg_guard_zygisk`、`ZN_MOD_LOADED` 识别 normsg）；**新增 `keepalive-silent on|off`**（写/删 `silent_revive.flag` 并热重启 perf_syncd） |
| `bin/perf_syncd` | 换成 1.4.1 版（486,120 B；支持 `silent_revive.flag`、`revive_mode`/`silent_revive` 状态） |
| `webroot/console.html` | 换成作者 1.4.1 控制台（内存/linker 冲突提示、静默拉起等），保留我们的标题/CTL 路径/模块 ID |
| `webroot/index.html` | 我们的 Miuix 面板：副标题改「WxHelper 1.4.1 + 4.0 合并版」、控制台说明改「含静默拉起」 |
| `module.prop` | `v4.4-webui / vc46` |
| `service.sh` / `scope.list` / `skip_mount` | 不变 |
| `zygisk/arm64-v8a.so` | 不变（353,768 B，md5 `8f6d7be2…`，1.4.0 基底 + 双包/extra status/日志开关 + soname 修复） |

**未做**：
1. 还没用新 `module/` 重打 zip（当前 `环境伪装-zygisk-v4.3-webui.zip` 仍是旧版）。
2. 还没安装到手机、没重启验证（手机仍是 v4.3 vc45，`perf_syncd` 482,704 / `wxh_ctl.sh` 21,032）。
3. 12/16 的脚本合并尚未跑过真机；**先做这一步验证**（见 §5.3），再动 lsp。

> 重放/打包脚本：`tools\zip_v43_final.py`（旧版，改成新版本名即可打包：复制 `libs\arm64-v8a\libnormsg_hide.so` 到 `module\zygisk\arm64-v8a.so` 并 zip `module\` 下所有文件；注意它现在把 zip 名写死为 v4.3）。

---

## 3. lsp 侧：3.8FIX 隐藏逻辑 vs 我们现状

我们 APK 源码：`panel/`（= `work\mm\module\`，`dev.probe.normsg` v1.7 / vc8）。
- `assets/xposed_init` = `dev.probe.normsg.ProbeHook`（入口）。
- `StealthHook.java`（528 行）：隐藏模块自身（PM/AM/栈/异常打印/类加载器）；按 WxHelper 1.4 的 `ae1/xd1` 对齐；`Config.isCoexist()` 时只隐藏 `dev.probe.normsg` 且跳过栈/文本 hook。
- `NativeProbeGuard.java`：WCProbe / normsg / Tinker 反检测（B1/B2/B3）。
- `ProbeHook.java`：normsg 根扫描/环境标志/手机管家风险接口等拦截；`AntiFraud.java`、`VerifyAppResolver.kt`、`ArtDump.java`、`EnvProbe.java`、`DexTracer.java` 等。
- 参考实现：`author-ref/lsp-hide/ModuleHidePolicy.kt`、`ModuleHideHook.kt`、`ZygiskBindingVerifier.kt`、`WeChatHookEntry.kt`。

### 3.1 需要合并进 `StealthHook` 的 3.8FIX 增强项

1. **`PackageManager.checkSignatures(String,String)`**：任一参数命中隐藏包 → 返回 `PackageManager.SIGNATURE_UNKNOWN_PACKAGE`（-1）。参考 `ModuleHideHook.kt:414-448, 495`；策略 `ModuleHidePolicy.isHiddenCheckSignaturesArgs`。
2. **`ClassLoader.loadClass` 拦截**（不 hook `Class.forName`，避免 LSPHooker 改变 `getCallerClass()`）：
   - 隐藏类名前缀（仅 loadClass 用）：`de.robv.android.xposed.`、`org.lsposed.`、`io.github.lsposed.`、`com.zte.heartyservice.SCC.FrameworkBridge`、自身包 `dev.probe.normsg.`、`com.mfxiao.wxhelper.`（非 coexist 时）；
   - 带**可信 ClassLoader 集合**（自身/模块/父链到 host 为止）、`classLoadReentry` 重入守卫、bypass；命中且接收方 loader 不可信 → 抛 `ClassNotFoundException(className)`；
   - 参考 `ModuleHideHook.kt:832-970`。
3. **`classloader toString` 清洗增强**：`BaseDexClassLoader` / `DexPathList` 用 `ModuleHidePolicy.sanitizeClassLoaderString`；`DexPathList$Element` 用 `sanitizeDexPathElementString`；隐藏 DEX 元素置空、收紧分隔符。参考 `ModuleHideHook.kt:763-819`、`ModuleHidePolicy.kt:426-513`。
4. **不可变 List 写时复制过滤**：`filterListCopyOnHit`（`ModuleHidePolicy.kt:157-185`），避免只读 `List` 抛 `UnsupportedOperationException`（我们现在是 `iterator().remove()`）。
5. **PM 细节对齐**：
   - `getPackagesForUid` 过滤后为空返回 `null`（我们现在返回空数组）；
   - `getLaunchIntentForPackage` 命中隐藏包返回 `null`（我们现在抛 `NameNotFoundException`）；
   - `getInstallerPackageName` 命中抛 `IllegalArgumentException("Unknown package: …")`（`ModuleHideHook.kt:396-412`）；
   - `getInstalledPackages*` / `getInstalledApplications*` 用 copy-on-write；`getPackageInfo` / `getApplicationInfo` / `getPackageUid` / `getInstallSourceInfo` / `getPackageGids` 命中抛 `NameNotFoundException`（`ModuleHideHook.kt:381-394`）。
6. **`ActivityManager.getRunningServices`**：过滤用 `info.service?.packageName ?: info.process`（我们只用 `processName`，`ModuleHideHook.kt:592-614`）。
7. **文本/栈清洗规则**：
   - `hiddenTextMarkers` = 自身包名、`wxhelper`、`de.robv.android.xposed`、`com.zte.heartyservice.SCC.FrameworkBridge`、`org.lsposed`、`io.github.lsposed`、`lsposed`、`LSPHooker`（`ModuleHidePolicy.kt:89-98, 564-620`）；
   - `filterStackTraceElements`（276-310）、`sanitizeStackTraceString` / `isHiddenStackTraceLine`（515-539）、`printStackTrace` 用 `wrapPrintWriter/wrapPrintStream` 逐行过滤（540-563, 821-957）。
   - 注意：非 coexist 模式加 `wxhelper`/`com.mfxiao.wxhelper`；coexist 模式保持我们现有策略（只隐藏自身，避免干扰作者模块）。
8. `ModuleSettings.moduleHideEnabled` 开关与 `enterBypass/exitBypass`：我们可用 `Config` 现有开关（root_scan/provider/orim/anti_fraud/native_log/coexist）替代；至少保留 `bypass`/重入守卫，防止过滤函数自触发。
9. **WCProbe/normsg/Tinker**：3.8FIX 用 DexKit 规则 + `RustDexSession` 定位（`ModuleHideHook.kt:973-1221, 1222-1630`）。我们已有 `NativeProbeGuard` 硬编码实现且实测可用，**非必须**改；如要合并，可保留反射兜底、只补 3.8FIX 的签名判定（`ModuleHidePolicy.kt:186-274`）或做 DexKit 加速。

### 3.2 不要动的东西（避免回退）

- 我们 `ProbeHook` 的 normsg 检测点拦截、手机管家 `AppRiskProvider` 拦截、`AntiFraud`、`VerifyAppResolver`、UI（Miuix/玻璃底栏）、`Config`/`ConfigProvider`、`Config.propBool` 属性兜底。
- `StealthHook` 的 coexist 分支语义（`Config.isCoexist()` 时只隐藏 dev.probe.normsg，且跳过栈/文本 hook），保持与 WxHelper 共存。
- `xposed_init`、包名 `dev.probe.normsg`、`minSdk 33 / targetSdk 37`、依赖清单（AGP 9.1.0、Kotlin Compose 2.4.20、miuix 0.9.5-beta03、dexkit 2.3.1）。
- 隐藏包名单：我们已比 3.8FIX 多（含 `have.fun`、`com.suqi8.oshin`、`com.sukisu.*`、`org.frknkrc44.hma_oss` 等），**保留超集**，只补缺项（author 的 14 个我们都有）。

---

## 4. 建议开工顺序（新会话）

1. 读本文件 + 看一眼 `tools\mhh_pm.txt`、`tools\mhp_struct.txt`（作者隐藏实现摘录；工作区对应 `..\mhh_pm.txt`、`..\mhp_struct.txt`）。
2. **先验证 zygisk 1.4.1 脚本合并**（§5.3）：打包 → 安装 → 重启 → 验证（这一步不依赖 lsp）。
3. 合并 lsp：在 `panel/app/src/main/java/dev/probe/normsg/` 增加 `HidePolicy.java`（移植 `ModuleHidePolicy` 纯逻辑：名单、`isHiddenClassName`、`sanitizeClassLoaderString`、`sanitizeDexPathElementString`、`sanitizeStackTraceString`、`filterListCopyOnHit`、`isHiddenCheckSignaturesArgs` 等），再改 `StealthHook.java` 接入 §3.1 的 1–7 项。
4. 构建 APK（§5.2），升 `versionCode=1 / versionName="1.0"`（`app/build.gradle.kts`），真机安装验证（§5.4）。
5. 更新 `README` / 本 handover 记录结果；`git init` 并上传 GitHub（§6）。

---

## 5. 构建、安装与验证

### 5.1 工具路径

| 用途 | 路径 |
|---|---|
| Android NDK | `D:\deepseekharrnes\work\tools\android-ndk-r26d\android-ndk-r26d\ndk-build.cmd` |
| Gradle | `D:\deepseekharrnes\work\tools\gradle-9.9.2\gradle-9.9.2\bin\gradle.bat`（注意多一层 `gradle-9.9.2`） |
| Python | `C:\Users\xiaom\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe` |
| adb | `C:\Users\xiaom\AppData\Local\Android\Sdk\platform-tools\adb.exe`（序列号 `3B15B5002NM00000`） |
| git bash | `C:\Program Files\Git\bin\bash.exe` |
| 手机 | OnePlus PLK110 / Android 17 / KernelSU 4.3.0-r2 / Zygisk Next 1.5.2-864 / LSPosed 2.2.1 / 微信 8.0.80 (3220) |

### 5.2 构建命令

**APK（lsp 侧）**：
```powershell
$gradle = 'D:\deepseekharrnes\work\tools\gradle-9.9.2\gradle-9.9.2\bin\gradle.bat'
& $gradle -p 'D:\deepseekharrnes\work\mm\module' assembleDebug --console=plain
# 产物: work\mm\module\app\build\outputs\apk\debug\app-debug.apk
# 安装: adb -s 3B15B5002NM00000 install -r <apk>（LSPosed 模块需在 LSPosed 管理器中启用/勾选作用域 com.tencent.mm）
```
> 首次构建会下载依赖（阿里云镜像已配）；`local.properties` 需 `sdk.dir=C:\\Users\\xiaom\\AppData\\Local\\Android\\Sdk`（包内未带，按本机生成）。

**.so（zygisk 侧，通常不需要，1.4.1 未改 so）**：
```powershell
$ndk='D:\deepseekharrnes\work\tools\android-ndk-r26d\android-ndk-r26d'
& "$ndk\ndk-build.cmd" -C 'D:\deepseekharrnes\work\mm\zygisk' -j 8 NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=jni/Android.mk NDK_APPLICATION_MK=jni/Application.mk
# 产物: work\mm\zygisk\libs\arm64-v8a\libnormsg_hide.so
```
源码重建重放脚本在 `tools\`：`merge_author140.py`（作者 1.4.0 基底 + 日志门控）→ `patch_dual.py`（双包）→ `patch_extra_status.py`（状态串）→ `fix_soname.py`；**注意这会覆盖当前 jni 文件，一般不用重跑**（当前 `zygisk/jni/` 已是成品）。

**模块 zip**（§9 已完成 `v1.0` 打包）：把 `module\` 下全部文件（12 项，含 `zygisk/arm64-v8a.so`）打成 `环境伪装-zygisk-v1.0-webui.zip`；可直接改 `tools\zip_v43_final.py` 里的输出名，或：
```powershell
Compress-Archive -Path 'D:\deepseekharrnes\work\mm\zygisk\module\*' -DestinationPath 'D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.0-webui.zip' -Force
```
> 注意 zip 内路径必须是相对 `module\` 的根（`module.prop`、`customize.sh`、`zygisk/…`），不能多一层 `module/`。

### 5.3 安装 + 真机验证（zygisk 模块）

```powershell
$adb='C:\Users\xiaom\AppData\Local\Android\Sdk\platform-tools\adb.exe'; $d='3B15B5002NM00000'
& $adb -s $d push 'D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.0-webui.zip' '/sdcard/v10.zip'
& $adb -s $d shell "su -c 'ksud module install /sdcard/v10.zip'"
& $adb -s $d reboot
```
- 重启后等 2–3 分钟再启动微信；用重试循环 `am start -n com.tencent.mm/.ui.LauncherUI`（项目里踩过「Activity class does not exist」）。
- 验证脚本：`tools\v49.sh` / `tools\v50.sh`（push 到 `/data/local/tmp` 后 `su -c 'sh …'`；注意 `su -c` 引号坑，用脚本文件最稳）。
- 检查项：
  - `grep -c normsg_guard_zygisk /proc/$(pidof com.android.settings)/maps` → **0**；`system_server` → **0**；微信 → **4**；
  - logcat `PerfCache` / `WxHelper.ZygiskHide`：`CFI shadow 自登记完成: ok=1 execSegs=1`、`Zygisk 伴生模块就绪 (JNI+PLT): self=0 jniHook=1`、`RSA 验签成功: mode=b`；
  - `set-mode 2` 后 `/data/adb/zygisksu/memory_type=0`、`linker=0`，`status` 的 `actualMemoryType=0/actualLinker=0`、`mismatch=false`（**新行为**；当前设备 linker=1，装新模块后应被改 0；`/data/adb/zygisksu/.normsg_linker.bak` 会记录原值 1）；
  - 保活：`wxh_ctl.sh keepalive on` → `state.json` 生成、`silentRevive=false`；`wxh_ctl.sh keepalive-silent on` → `silent_revive.flag` 存在、`state.json` 里 `revive_mode=silent`（若 daemon 读到）；`off` 恢复；最终按用户习惯决定保持开/关（当前设备 `active.flag` 存在=开）；
  - `scope-add com.coloros.alarmclock` → 时钟 app 4 映射；`scope-del` 恢复；
  - `wxh_ctl.sh status` JSON 正常；`logcat` 崩溃计数（只看与我们相关：`normsg`/`ZygiskHide` 0 崩溃；`init` 等无关 FATAL 忽略）；
  - 调试日志 `persist.sys.wxh.log=1`，**收尾设回 0**；
  - **注意**：`committed=0`（`plt_ok=0`）是作者 1.4.0 同款行为，非回退。

### 5.4 lsp/APK 验证

- 安装新 APK（`adb install -r`），LSPosed 管理器确认作用域 `com.tencent.mm`（以及已有作用域）；重启微信。
- 确认：微信启动 0 崩溃、normsg 根扫描/环境标志/手机管家拦截仍生效（`debug.normsg.*` 属性 + logcat `NormsgProbe`）；模块隐藏（logcat 中不再出现 `dev.probe.normsg`/`LSPosed` 栈；可参考 `ProbeHook` 的 `z26` 检查或自检页面）；与 WxHelper 4.2 共存正常。
- 常用自检：`adb logcat -d | grep -E 'NormsgProbe|Stealth'`；`dumpsys package dev.probe.normsg`。
- 当前设备上还有 `persist.sys.wxh.jni`（JNI 掩码）与 Miuix 面板开关，勿破坏。

---

## 6. 上传 GitHub

源码包已按可直接建库的结构整理（`normsg-guard-v1.0-src.zip` / `deliver-20261222\normsg-guard\`，本地 git 仓库已 `main` 分支首次提交，未推送）：

```
normsg-guard/
  README.md            仓库说明（构建/安装/结构/致谢）
  HANDOVER.md          本手记（2026-12-22）
  SPEC.md              合并与交付规范（命名/合并/构建/验证门禁/红线）
  .gitignore
  zygisk/              我们的 zygisk 模块源码（jni/、module/、build.ps1）
  panel/               我们的 LSPosed APK 源码（Gradle 工程，不含 build/、.gradle/、local.properties）
  tools/               合并/验证/分析脚本（来自 2026-12-14/15 会话）+ 作者隐藏实现摘录（mhh_pm.txt 等）
  author-ref/          作者 WxHelper 参考素材（3.8FIX hide 源码、1.4.0 zygisk 源码、1.4.1 模块解包）
  docs/                BUILD_INDEX.md、HANDOVER-2026-12-16.md、SKILL-反检测验证闭环.md（历史记录/验证清单）
  RELEASE-v1.0.md      发布说明（在 docs/ 内）
```

**上传步骤**（新会话里）：
```powershell
cd <normsg-guard>
git init -b main
git add .
git commit -m "merge WxHelper 1.4.1 (zygisk) + 4.0/3.8FIX hide (lsp)"
# 方式 A：gh CLI（如已登录）
gh repo create <user>/<repo> --private --source . --push
# 方式 B：先在 GitHub 建空仓库，再
git remote add origin https://github.com/<user>/<repo>.git
git push -u origin main
```
**注意**：
- 包内已排除 `local.properties`、`build/`、`.gradle/`、`.kotlin/`、`*.bak`；**不要**把本机 SDK 路径/签名/keystore 提交。
- `author-ref/` 含作者 WxHelper 源码与 APK（第三方素材）：是否公开随你；若不公开请只在本地保留，`git rm -r author-ref` 后再推，并在 README 写明「参考/合并不含作者原包」。公开时建议在 README 致谢并说明基于 WxHelper 1.4.1 / 4.0 修改。
- APK、zip 等构建产物建议放 GitHub Releases，不直接进源码树（如要进，确认体积可接受）。
- 上传前跑一遍 `git status` 确认没有意外大文件。

---

## 7. 红线/教训（沿用，别踩）

- **`api_table` 布局**（作者 1.4.0 版）：`impl, registerModule, hookJniNativeMethods, pltHookRegister, exemptFd(+0x20), pltHookCommit(+0x28), connectCompanion, setOption(+0x38), getModuleDir, getFlags`；`Api` 是另一个结构，顺序不同，别混。
- **不要**把我的 `.so` 换成作者 338,088 B 原版（丢双包/extra status/日志门控）；`.so` 改动**必须重启**。
- **不要**清除非目标进程 ELF 头（非目标只 `setOption(DLCLOSE)`）。
- **不要**联系作者；**不要**用作者 APK 的「自动刷入伴生模块」；**不要**用作者模块的 uninstall 脚本。
- 调试完 `persist.sys.wxh.log=0`；重启前先说明。
- 非目标进程现在应为 **0 映射**（`settings`/`system_server`），这是 12/15 修好的，别回退。
- 设备侧写脚本用 push + `su -c 'sh /data/local/tmp/x.sh'`，别硬拼双引号。

---

## 8. 关键文件/哈希速查

| 文件 | 大小 | 备注 |
|---|---|---|
| `work/mm/环境伪装-zygisk-v4.3-webui.zip` | 330,245 B | 手机当前安装版（v4.3 vc45，旧脚本） |
| `work/mm/zygisk/libs/arm64-v8a/libnormsg_hide.so` | 353,768 B | md5 `8f6d7be21610bc60c573139f7b8fbf51`；= `module/zygisk/arm64-v8a.so` |
| `work/mm/zygisk/module/` | 12 文件 | 已合并 1.4.1 脚本 + 4.1 cpp 的新 `.so`（v1.0 vc1），已打包为 `环境伪装-zygisk-v1.0-webui.zip`，已真机验证 |
| `work/mm/zygisk/module.v43bak/` | — | 合并前备份（v4.3 脚本） |
| `work/mm/module/` | — | APK 源码（v1.7 vc8）；`app/build/outputs/apk/debug/app-debug.apk` 最新构建 |
| `work/auth_141/` | — | 作者 1.4.1 模块解包（脚本/`perf_syncd`/`.so`） |
| `work/wxhelper_auth140_src/` | — | 作者 zygisk-hide 1.4.0 源码（我们 jni 的基底） |
| `work/wxhelper_repo/WEIXINDAOCHU-master/` | — | 作者 3.8FIX 全仓源码（= 新 zip 内容） |
| `work/wxhelper40/wxhelper40.apk` | 20,077,134 B | 4.0 APK（与 Temp 的同文件） |
| `work/wxhelper40/jadx/` | — | 4.0 反编译输出 |
| `work/mm/session_20261214-15/` | 312 文件 | 12/14–15 合并/验证脚本归档 |

历史记录：`work/mm/BUILD_INDEX.md`（含 v4.3 终版验证记录）、`work/mm/HANDOVER-2026-12-16.md`（上一版交接）、`work/mm/SKILL-反检测验证闭环.md`（验证清单）。
根目录历史产物（旧版 zip/APK、截图、日志、一次性脚本）已归档到 `work/mm/archive/`，清单见 `work/mm/archive/MANIFEST-2026-12-22.md`。

---

## 9. 2026-12-22 晚合并（作者 4.1 + ohide v4.6）

素材：`C:\Users\xiaom\Desktop\WEIXINDAOCHU-master.zip`（42,534,217 B，4.1 / vc39；`zygisk-hide/module.prop` 仍为 1.4.1 / vc7）、`C:\Users\xiaom\Desktop\ohide-glass-v4.6-all-deliverables.zip`（16,566,211 B）。解包在 `work/mm/session_20261222-merge/`。

### 9.1 作者 4.1 核对
- lsp 隐藏：`ModuleHidePolicy.kt`、`ZygiskBindingVerifier.kt` 与 4.0 逐字节相同；`ModuleHideHook.kt` 仅把 `RustDexSession` 换成 `DexFastSession`（隐藏逻辑无变化）；`WeChatHookEntry.kt` 有改动，但不在隐藏合并范围。→ 隐藏增强仍按 §3.1 的 3.8FIX/4.0 清单合并。
- zygisk：`zygisk-hide` 的脚本（`customize.sh`/`post-fs-data.sh`/`service.sh`/`uninstall.sh`/`bin/wxh_ctl.sh`/`webroot/index.html`/`module.prop`）与 1.4.1 包（`work/auth_141`）逐字节相同；`perf_syncd` 也与 1.4.1 相同（486,120 B，md5 `5928266e160031d758f3793cf93389a5`）。
- **新增**：作者仓库 `zygisk-hide/jni` 比 1.4.1 zip 里的 `.so` 新——`zygisk_hide.cpp` 为 fortified `__open_2`/`__openat_2` 提供独立入口与独立原指针（`HookedOpen2`/`HookedOpenat2`、`CallRealOpen*`、`OpenWithCommonPolicy`/`OpenatWithCommonPolicy`），并把 `__openat` 纳入 PLT hook；`sched_keeper.cpp` 即 1.4.1 源。
- 合并：以作者 4.1 `zygisk_hide.cpp` 为基底重放我们的补丁（双包常量、extra status 常量、日志门控、双包自判），`Android.mk` 不变（soname）。
- 产物：`zygisk/libs/arm64-v8a/libnormsg_hide.so` = `zygisk/module/zygisk/arm64-v8a.so`：**354,904 B，md5 `b145c6a491a1fe8dd8714595ad3dc728`**；`readelf -d` 只有 libc/libm/libdl NEEDED，SONAME `libnormsg_hide.so`。
- 模块：`module.prop` = `v1.0 / vc1`；打包 `环境伪装-zygisk-v1.0-webui.zip`（333,763 B，12 条目，sha256 `f114e7c2c02a534e68a79dc5d4f9846f8790001a261459c3adfe8ead2b39cd23`；`customize.sh`/`webroot` 文案同步为 v1.0 + 4.1）；脚本 `bash -n` 全部通过。
- 旧版备份：`zygisk/jni/zygisk_hide.cpp.v44.bak`、`zygisk_hide_core.v44.bak`（均为合并前版本）。

### 9.2 lsp 隐藏合并（panel 源码）
- 新增 `module/app/src/main/java/dev/probe/normsg/HidePolicy.kt`（移植 `ModuleHidePolicy.kt`：隐藏包超集、`checkSignatures` 双参数、`filterListCopyOnHit`、ClassLoader/DexPathList 文本净化、栈清洗、`isHiddenClassName`/调用方可信判定；`coexistMode` 时只隐藏 `dev.probe.normsg`）。
- 新增 `module/app/src/main/java/dev/probe/normsg/HideFramework.kt`（移植 `ModuleHideHook` 的框架层：PM 列表/单包/Intent/VersionedPackage/checkSignatures/getPackagesForUid、AM 进程与服务、栈与 printStackTrace 包装、ClassLoader toString、`ClassLoader.loadClass` 拦截 + 可信 loader + 重入守卫）。
- `StealthHook.java` 改为稳定入口（`Config.isCoexist()` → `HidePolicy.coexistMode` → `HideFramework.install(cl)`），方法签名不变（`ProbeHook` 与 ohide 均按 `StealthHook.install(ClassLoader)` 调用）。
- 未动：`ProbeHook`、`NativeProbeGuard`、`AntiFraud`、`VerifyAppResolver`、`Config`、UI。手机管家自适配：`VerifyAppResolver.kt` 已是 DexKit 三级定位（strict/medium/loose + 缓存 + 签名兜底 + 后台扫描），符合作者「用 DexKit 自动适配」建议，本次无需改。
- 版本：`module/app/build.gradle.kts` → versionCode 1 / versionName 1.0（GitHub 首发）；`assembleDebug` 构建成功（JDK17 + Gradle 9.9.2）。

### 9.3 ohide v4.6（仅 APK/smali 补丁，无 Gradle 源码）
- v4.6 交付物：`Ohide-glass-chrome-v4.6-test.apk`（base = `Ohide-v6.2-1.7-arm64.apk`，sha256 `77a2fa2a…`；测试证书 `e5d770c0…`）；`source-patch.zip` 是对 base 的 smali 替换补丁，不能当 Gradle 工程编译。
- 合并方式：从新构建的 `module/app/build/outputs/apk/debug/app-debug.apk`（classes4.dex）取出 26 个隐藏类 smali（`StealthHook*`、`HidePolicy*`、`HideFramework*`），在 ohide v4.6 的 `classes3.dex` 删除旧 `StealthHook*` 后覆盖，重新汇编 dex、替换、对齐、签名。
- 产物：`work/mm/Ohide-v1.0.apk`（36,830,332 B，sha256 `e90ec0f56449785876453452ce1f705a1f970c460c4709389a69b0412992a838`），保留 v4.6 UI（GlassRoot/GlassBarOptics 等），包内 Manifest 已改为 versionCode 1 / versionName 1.0。
- **签名注意**：v4.6 原测试私钥不在交付包内（`ohide_v62_signing.jks` 密码不匹配），本次用新生成测试证书（CN=ohide-merge-test，SHA256 `0f3b0779e4aca5bd40de35a8f285e3a7de67aa7ef788dd785d3788494c5c707f`）签名；**不能直接覆盖安装 v4.6**，需卸载旧测试包（会清数据）或用原测试私钥重签。
- 限制：未在真机/模拟器验证；仅静态确认 dex 含 HidePolicy/HideFramework/StealthHook 且 `apksigner verify` 通过。

### 9.4 未验证 / 下一步
1. 模块 v1.0：先真机验证 §5.3（重点：`__open_2/__openat_2` 拆分后无 FORTIFY abort、双包/状态串/日志门控仍在、微信 4 映射、非目标 0 映射）。
2. lsp：安装 `Ohide-glass-chrome-v4.6-hide41.apk`（处理签名）或新 `app-debug.apk`，按 §5.4 验证隐藏（`checkSignatures` / `loadClass` / `getInstallerPackageName` / `getLaunchIntentForPackage` / `getPackagesForUid`），并确认与 WxHelper 4.1/4.2 共存。
3. `session_20261222-merge/` 会话脚本：`merge_author41.py`、`make_hidepolicy.py`、`make_hideframework.py`、`overlay_hide_into_ohide.py`、`package_v45.py`。

---

## 10. 真机验证记录（2026-12-22 18:2x，PLK110）

环境：OnePlus PLK110 / Android 17 / KernelSU 3.0.0 (uapi 6) / Zygisk Next 1.5.2-864 / LSPosed 2.2.1 / 微信 8.0.80 (3220) / 序列号 `3B15B5002NM00000`；18:20 重启（uptime 1 min）。

- **已装模块**：先装 `v4.5-webui / vc47`（`.so` md5 `b145c6a4…`），后换成 `v1.0 / vc1`（`ksud module install` 成功；`/data/adb/modules_update/normsg_guard_zygisk` 存在=待重启完全生效，`/data/adb/modules/.../module.prop` 已显示 v1.0）。`wxh_ctl.sh status`：`moduleLoaded=1`、`enforceDenylist=2`、`memoryType=0`、`linker=0`、`mismatch=0`、`keepAlive.enabled=1`、`silentRevive=1`。
- **已装 APK**：`Ohide-v1.0.apk`（Manifest `1.0 / 1`；与已装 `Ohide-glass-chrome-v4.6-hide41.apk` 同签名，`adb install -r -d` 成功）。
- **进程映射**：WeChat `maps=4`；`com.android.settings` `maps=0`；`system_server` `maps=0`。
- **Zygisk 日志**（临时 `persist.sys.wxh.log=1`，验证后已设回 0）：`CFI shadow 自登记完成: ok=1 execSegs=1`、`Zygisk 伴生模块就绪 (JNI+PLT): self=0 jniHook=1`、`PLT Hook 提交完成: 新增 libs=394 累计=394 committed=0`（作者同款已知项）。无 `RSA 验签` 行（该日志只在控制路径读取/写入时输出，本次未触发）。
- **LSPosed / 新隐藏逻辑**：需先 `am force-stop com.tencent.mm` 再启动（开机后首次启动未注入，重启微信后正常）：`NormsgProbe: loaded com.tencent.mm`、`hide framework pm=true stack=true cls=true coexist=true classLoader=PathClassLoader`。`coexist=true` 按设计只隐藏自身并跳过栈/文本 hook（`stack=true` 表示该路径已跳过/就绪）。
- **崩溃**：`logcat -b crash` 无 `normsg`/`dev.probe`/`com.tencent.mm` 相关条目；收尾 `persist.sys.wxh.log=0`。
- **未覆盖**：微信内实际触发的完整检测面（`checkSignatures`/`loadClass`/`getInstallerPackageName` 等）本次未逐项触发；`verifyApp`（手机管家）路径未在本次触发。设备重启后可按 §5.3/§5.4 复测。

> 版本号说明（GitHub 首发）：zygisk 模块 `v1.0 / vc1`，ohide 面板 `1.0 / vc1`；旧 `v4.5-webui / vc47` 与 `1.8 / 9` 仅作为合并中间版本保留在 `session_20261222-merge/` 与 `archive/releases/zygisk/`。

---

## 11. 修复：微信白屏（2026-12-22 18:33）

- **现象**：Ohide-v1.0 装上后微信进程正常（maps=4、LSPosed 日志 `hide framework ...` 已打印），但启动后只有白屏。
- **定位**：`/data/anr/anr_25622_2026-12-22-18-29-41-609` 主线程栈：`HidePolicy.isHiddenClassName` 等待 `kotlin.text.StringsKt__StringsKt` 类初始化，重入 `HideFramework` 的 `ClassLoader.loadClass` hook，形成递归死锁（Hook 内调用 Kotlin 扩展 `startsWith(..., ignoreCase=false)` 触发延迟类加载；原预热门调用 `isHiddenClassName("")` 命中了空串短路，实际没预热到 `startsWith`）。
- **修复**：
  1. `HidePolicy.isHiddenClassName` 改用 `String.startsWith(String)` / `indexOf(String)` 成员方法（不再调用 Kotlin 扩展），coexist 前缀用字面量。
  2. `HideFramework.installClassLoadingHooks` 预热门改用非空类名 `dev.probe.normsg.Prewarm` 与 `[Ldev/probe/normsg/Prewarm;`。
  3. `loadClass` hook 最前面判断 `classLoadReentry`，并把 `isHiddenClassName` 调用包在 reentry 守卫里（`try/finally`）。
- **验证**：重新构建 + 覆盖安装 `Ohide-v1.0.apk`（sha256 `4960f728d3eff52dce577fa7ffcd1cbc6b85d939351a7431f3c4f8dc65c5d472`）→ WeChat 主界面正常显示（18:33 截图），pid 稳定、maps=4、无新 ANR/崩溃。`Ohide-v1.0.apk` 已更新为新 sha；`release-v1.0/` 与源码包同步重建。
- **教训**：在 `ClassLoader.loadClass` hook 里绝不能调用可能触发 Kotlin/标准库延迟类加载的扩展函数；任何预热门必须走真实分支，别用空串短路。

---

## 12. 诊断页状态修正（2026-12-22 18:38）

- 现象：面板「诊断」页 `原生模块活动=false`、`已处理服务=0 / 服务总数=0`。
- 结论：**不是模块失效**，是 `StatusProbe.kt` 仍在匹配旧日志（`隐藏已激活`/`Stealth PM hooked`），且默认 `persist.sys.wxh.log=0` 时 Zygisk 侧统计日志不输出。
- 修改：
  1. `nativeActive` 增加 `su` 读 `/proc/<微信pid>/maps` 统计（当前进程 maps>0 即 true），不再只依赖日志；
  2. `svcPatched/svcTotal` 仍解析 `新增修补=N 累计=M`（来自 `内联 SVC #0 扫描完成`），需临时开 `persist.sys.wxh.log=1` 并重启微信后才有值；实测为 `新增修补=18 累计=18 跳过=0`；
  3. `stealthPm/Am/Stack/Stream/Cl` 兼容新日志 `hide framework pm=… stack=… cls=… coexist=…`（coexist 时 `stack=skip`）；`HideFramework` 日志据此改成 `skip`。
- 验证（18:38）：重装 `Ohide-v1.0.apk` 后诊断页 `原生模块活动=true`；其余 `Root/微信运行/发现日志/模块版本` 正常，`错误=null`。最终 APK sha256 `6c20d4de6bd86b67d5877c2b87fe46105eaa6d4f4e09019e42a48210f953c48a`（36,834,428 B）。
- 当前 `persist.sys.wxh.log=0`（收尾已设回）。
