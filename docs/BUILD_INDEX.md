# 产出索引（最新）

## APK（LSPosed 模块，UI + Java 层反检测）
- 最新源码构建：`D:\deepseekharrnes\work\mm\module\app\build\outputs\apk\debug\app-debug.apk`
  - versionName=1.5，versionCode=6，minSdk=33，targetSdk=37，33.5 MB
- 手机副本：`/sdcard/环境伪装-1.5-miuix.apk`
- 历史副本：`D:\deepseekharrnes\work\mm\环境伪装-1.5-miuix.apk`（15:03 的旧版，无属性兜底，勿用）

## Zygisk 模块（原生层隐藏 + 共存握手）
- 最新：`D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.5.zip`（16:29，含 service.sh 属性转发 + 共存节点）
- 手机副本：`/sdcard/环境伪装-zygisk-v1.5.zip`
- 已安装：`/data/adb/modules/normsg_guard_zygisk/`（module.prop 仍写 v1.4，但 post-fs-data.sh / service.sh 已是最新；重装 zip 后显示 v1.5）

## 关键源码
- Zygisk C++：`D:\deepseekharrnes\work\mm\zygisk\jni\zygisk_hide.cpp`
- Java 反检测：`D:\deepseekharrnes\work\mm\module\app\src\main\java\dev\probe\normsg\`
  - `StealthHook.java`（A 组 PM/AM/栈/流/类加载器）
  - `NativeProbeGuard.java`（B 组 WCProbe/normsg/Tinker）
  - `ProbeHook.java`（PM 风险接口 + ORIM + root 扫描）
  - `AntiFraud.java`（反诈上报）
  - `Config.java`（配置：provider 优先、系统属性兜底）
  - `MainActivity.kt`（Miuix UI + 玻璃底栏）
- 交付文档：`D:\deepseekharrnes\work\mm\HANDOFF.md`

## 设备环境
- Zygisk Next 1.5.2（864）
- LSPosed 2.2.1
- 微信 8.0.80（3220）
- 原作者模块 WxHelper 1.5（versionCode 7）
- 共存：coexist=true（我们的模块 + 他的模块同时工作）
## 追加（18:5x）
- Zygisk v1.7：`D:\deepseekharrnes\work\mm\环境伪装-zygisk-v1.7.zip`（已安装，/sdcard 同名）
  - 对齐 wxhelper 伴生 v1.1：/proc 清洗扩容（status/attr/cmdline/environ/uid_map/task/net-route/smaps）、
    /proc/*/mem 拒绝、属性伪装扩展（root_access/debuggable/flash.locked/vbmeta）、dlsym 拦截
- WxHelper 1.6（versionCode 8）实测：与我们的 APK + Zygisk v1.7 共存正常，0 崩溃

## 稳定/开发分支（2026-11-23）
- **stable（当前安装）**：`环境伪装-zygisk-v2.4-stable.zip`
  - 内容 = WxHelper 伴生 v1.2 原版能力 + 环境伪装共存合并（双自包名 / 状态后缀 / 标记表扩展）
  - 不含任何实验性拦截与 trace
  - 源码：`zygisk\jni\zygisk_hide.cpp`（基线备份 `zygisk_hide_v12_author.cpp`）
- **dev（未启用）**：`zygisk\jni\zygisk_hide_dev_trace.cpp`
  - 含：JNI/属性/syscall 检测面采集、调用者归因（JNICALLER）、readlink 别名验证（LINK）
  - 待做：字段读取值伪造（accessFlags / artMethod / sHookedMethodCallbacks），禁止在查找层返回 null（会导致 ART `fid == null` abort）
- 崩溃教训：`JNI DETECTED ERROR: fid == null` → 进程崩溃循环；定位用 tombstone + `llvm-addr2line -e obj/local/arm64-v8a/libnormsg_hide.so`
- 验证方法论：`SKILL-反检测验证闭环.md`
- 检测面证据（v2.3.1 trace）：
  - ART：`artMethod | J`、`java/lang/reflect/Executable`
  - DEX：`pathList`、`dexElements`
  - 系统服务：`IActivityManagerSingleton`
  - Hook 框架：`invokeOriginalMethod`、`invokeExactOriginalMethod`
  - 线程：`render_thread_name`、`com/tencent/wxperf/thread/ThreadInspect`
  - 实际读取属性：`persist.sys.root_access`、`ro.boot.flash.locked`、`ro.boot.vbmeta.device_state`、`ro.boot.verifiedbootstate`、`ro.debuggable`
  - memfd 别名验证：`/proc/self/fd/N → /proc/self/maps`
  - 作者自检发现：AMS 单例为 `$Proxy17`（动态代理，LSPosed/HMA 造成）→ 待处理

## FunBox 兼容性排查（2026-11-23 17:00）
- 现象：安装 v2.4（作者 v1.2 基线，JNI Hook 默认开）后，FunBox(have.fun v2353) 的原生方法全部 `No implementation found`，长按表情面板即崩。
- A/B：模块禁用 → FunBox 正常；`persist.sys.wxh.jni` 掩码二分：
  - 0 → 0 报错；1 → 2；2 → 26；4 → 8；7 → 26
- 调用者放行实验（v2.5-dev-gate：仅 libwechatnormsg 走拦截，其它直接透传）→ 报错降到 13，未根治：
  - 说明问题不止"拦截逻辑"，连 JNI 表替换本身（或配套的 libcore Linux.open / PLT/自修复）都会破坏 FunBox 内存 ClassLoader 的 RegisterNatives。
- 稳定结论：stable 分支保持 `persist.sys.wxh.jni=0`（v2.4.1-stable），代价是失去最新反检测层（ART accessFlags/getArtMethod、Xposed 回调表、DexPaths）。
- 待办（dev）：继续二分 hookJniNativeMethods(libcore/io/Linux)/FixupOwnPltSlots/PLT 安装；或由作者修复 JNI 表替换对内存 ClassLoader 的兼容。

## v3.0.1-merge 合并作者 v1.3 修复版（2026-11-23 20:05）
- 基线换成作者新源码：`zygisk_hide(2).cpp` + `zygisk_hide_core.hpp`（v1.3：调用者归因 IsNormsgCaller、setAttestationChallenge 引用崩溃修复、GetJavaClassName 修复、Release 日志关闭 WXH_ENABLE_LOG、memfd 路径 512、dlopen/nativeLoad 竞态修复）
- 我们的共存补丁已重新移植：双自包名（com.mfxiao.wxhelper + dev.probe.normsg）、状态后缀扩展（;wechat_installed=1;wechat_adapted=1;wechat_vc=3220）、标记表 kM22/kM23
- 实机验证（微信 8.0.80/3220，OnePlus PLK110）：
  - v3.0（作者默认 mask=7）：微信启动正常、崩溃 0，但 FunBox 长按表情仍崩（G1p.BBK native 缺失）
  - mask=0 对照：FunBox 0 报错 0 崩溃 → 归因确认：JNI 表 Hook 层本身（即使只对 normsg 拦截）会破坏 FunBox 内存 ClassLoader 模块的 native 注册
  - 因此 v3.0.1 默认 `GetJniHookMask()` = 0；需要反检测 JNI 层时 setprop persist.sys.wxh.jni 7
- 产物：`环境伪装-zygisk-v3.0.1-merge.zip`（约 130KB）
- 待反馈作者：FunBox(have.fun v2353) 兼容问题在 v1.3 仍未解决（install JNI 表 Hook 即触发），建议他排查"表替换/初始化对内存 ClassLoader 模块 JNI_OnLoad 的影响"

## v3.1-webui（2026-11-23 20:12）
- 模块 WebUI：`module/webroot/index.html`（KernelSU/SukiSU 模块页打开）
  - 状态：读取 `persist.sys.wxh.jni` 显示 JNI 反检测层开关 + 掩码
  - 开关：一键 setprop 7(开)/0(关)，提示 FunBox 取舍
  - 按钮：重启微信进程（am force-stop com.tencent.mm）、刷新状态
  - 兼容 `window.ksu.exec` 与 `ksud.exec` 两种管理器 API
- module.prop 增加 `webui=1`；版本 v3.1-webui/versionCode 32
- 源码默认 JNI 掩码恢复 7（反检测优先），FunBox 冲突时用 WebUI 关掉即可
- 打包脚本：`work/mkzip_py.py`（python zipfile，确保 `webroot/index.html` 正斜杠路径）
- 产物：`环境伪装-zygisk-v3.1-webui.zip`

## v3.2-webui 定稿（2026-11-23 20:08）
- WebUI 重写（Miuix 风格，`module/webroot/index.html`）：
  - 大标题/22px 圆角卡片/弹性开关动画/卡片入场动画/自动深浅色/诊断日志面板
  - 模块信息读取：`webroot/status.json` 心跳（service.sh 每 10s 写 version/jni/ts）+ `cat module.prop` 兜底，不再依赖 grep
  - JNI 开关：setprop → 读取校验 → `su -c` 兜底 → 写 `.webui_jni_pending`（service.sh 开机应用）
  - 按钮：重启微信进程、刷新状态、诊断日志展开
- service.sh：新增 status.json 心跳 + pending JNI 掩码开机应用
- 版本 v3.2-webui / versionCode 33；zip 用 `work/mk32.py`（python zipfile，正斜杠路径）
- 实机验证：模块信息正常显示、JNI 开关可开可关（用户确认"可以了"）
- 产物：`环境伪装-zygisk-v3.2-webui.zip`

## 2026-11-23 深夜收尾（WxHelper 1.8 + 我们模块）
- 最终设备组合：**WxHelper APK 1.8（vc10）+ 我们的模块 normsg_guard_zygisk**（已启用，4 段映射）；作者模块 wxhelper_zygisk_hide 已卸载，无冲突。
- DexKit 问题定性：1.7 的 `LspModuleClassLoader` 加载 libdexkit.so 失败（"隐藏过头"，APK 侧 bug），与伴生模块无关；1.8 已由作者修复（用户+作者确认）。
- 双向绑定/协议兼容：已实测通过（1.7 截图"已绑定并激活"）；1.8 设置页入口注入正常。
- 模块构建注意：当前设备装的是 v3.4（389KB，dev 日志+调试插桩构建）；干净版本是 `环境伪装-zygisk-v3.5-webui.zip`（362KB，无日志），日常建议用 v3.5。
- 模块差异（vs 他 v1.2）：同源核心；我们多 WebUI、双自包名（含 dev.probe.normsg）、状态后缀三键、自有标记；他多 denylist_enforce 可选脚本。
- 未采纳：改隐藏规则放行 .so/.apk（因 DexKit 失败已确认是 APK 侧问题，无需改）。

## v3.6-webui：运行期日志开关（2026-11-25）
- 目标：不再为开日志重装模块。
- 实现：日志代码始终编译（`-DWXH_ENABLE_LOG`），但统一走 `WxhLogPrint` 运行时门控；`persist.sys.wxh.log=1` 才输出（进程内缓存，改属性后重启微信生效），默认 `0` 零日志。
- 自检（RunArmSelfCheck）也受该开关控制，避免默认构建产生额外开销。
- WebUI 新增「调试日志」开关：读 `persist.sys.wxh.log`，切换写属性（失效时写 `.webui_log_pending` 由 service.sh 开机应用）。
- 实测（OnePlus PLK110 / 微信 8.0.80）：
  - `log=0` → 模块日志 0 行
  - `log=1` → 145 行（含 `控制路径 RSA 验签成功: mode=b self=0`，说明与 WxHelper 2.0 绑定正常）
  - 再置 0 → 0 行
- 产物：`环境伪装-zygisk-v3.6-webui.zip`（versionCode 37）
- 顺带确认：WxHelper APK 2.0（vc12，dex +576KB）为大功能更新；`libwxhelper_guard.so` 哈希变化、协议键 wechat_vc/installed/adapted 与 moduleVersionCode 检查保留 → 现有 zygisk 模块无需改（与作者说法一致）。

## 情报：服务端"下发包"检测（2026-11-25，来自 mf 与其他作者交流）
- 对方演示：可**强行下发**检测包；三种失败/异常均封号：下发失败封、下发后被拦截封、下发后上传数据不对封。
- 判断：该下发与系统厂商合作（OV 有合作，权限更高），疑似与**手机管家**的包联动。
- 设备取证（只读扫描）：
  - `/data/data/com.coloros.phonemanager/` 存在 `app_turingdfp`、`app_turingfd`（腾讯 Turing 设备指纹/风控 SDK）、`app_avlsdk`（安全 SDK）、`files/avedb.zip`（约 548KB 特征库，可下发更新）、`cloud.cache`、`deepfake_detect` 等目录 → 与"和手机管家联动、权限更高"吻合。
  - 微信侧未见明显新下发插件目录（files/ 下为常规缓存/心跳）。
- 结论：目前无对抗手段，等待后续消息；建议做"新文件监控"，一旦下发包落地立即抓样本分析。

## 作者模块 v1.2.1（2026-11-29）逆向结论
- 产物：`wxhelper-zygisk-hide1.2.1.zip`（v1.2.1 / vc4），.so 334,448 B，SHA256 49F6BB55…66A（1.2.0 为 330,040 B / 8BE11D3E…723F）。
- 变化 1（安全修复，对应审计报告）：新增 ~3,800 字节函数，扫描 `/proc/self/maps` 中名为 `[anon:cfi shadow]` 的映射，mprotect 将其改 RW，把模块自身地址范围对应的 **CFI shadow 条目（2 字节）写成 1**，再恢复只读；`sub_26104` 里 `strcpy(..., "[anon:cfi shadow]")` 被用作 maps 名称匹配串。
  - 目的：让系统库通过 JNIEnv 函数表间接调用模块 hook（FindClass/Get*ID/Call* 等 11 个槽位）时不再在 `__cfi_slowpath` 崩溃；同时覆盖 HookedDlsym 返回模块内部指针的同类风险。
  - 设备证据：本机 Android 17 / WeChat 进程 maps 中有 **35 个 `[anon:cfi shadow]` 映射** → CFI shadow 确实启用，该风险真实存在。
- 变化 2：`customize.sh` 新增自动安装模式：读取 `/data/adb/zygisksu/.wxhelper_auto_mode`（1/2）预置 Zygisk Next denylist 模式，跳过音量键确认，便于脚本化静默安装。
- 结论：**CFI shadow 修复需要合并进我们的 v3.6+**（我们仍直接改全局 JNINativeInterface 槽位，存在同样风险）；最好向作者索要 1.2.1 源码，否则按反推实现（需实机验证）。

## v3.8-webui：CFI shadow 自登记（2026-11-29）
- 背景：审计指出模块把 Hook 函数指针写进全局 JNINativeInterface 槽位（6/33/34/35/36/94/113/114/115/116/144），在 Android 15/16/17 的 LLVM CFI 设备上会被系统 JNI 库间接调用时触发 `__cfi_slowpath` 崩溃。作者 1.2.1 新增了 CFI shadow 修复（无源码）。
- 反推实现（不依赖作者源码）：
  - CFIShadow 布局（AOSP `libc/private/CFIShadow.h`）：每个 2^18=256KB 区间对应 1 个 uint16 条目，`MemToShadowOffset(x)=(x>>18)<<1`；值 1 = kUncheckedShadow（该区间任意地址均为合法 CFI 目标）。
  - 取 shadow base：`dlsym(RTLD_DEFAULT,"__cfi_init")` → 解码函数首部 `ADR x0, <shadow_base_storage>`（imm = immhi<<2 | immlo）→ 读 storage。
  - 对模块每个 PT_LOAD 范围按 256KB 对齐取区间，mprotect 对应 shadow 页 RW → 写 1 → 恢复 PROT_READ；记录写回校验。
- 实测（OnePlus PLK110 / Android 17，微信 8.0.80）：
  - 日志：`CFI shadow: base=0x766b000000 regions=3 marked=3 mmap=0`（3 个区间全部标记成功）
  - 微信正常运行，0 崩溃；运行期日志开关关闭后 0 日志。
- 产物：`环境伪装-zygisk-v3.8-webui.zip`（versionCode 40，含运行期日志开关 + CFI shadow 修复）
- 注意：Zygisk（nya fork）在开机时对模块做快照，更新模块必须重启生效（热替换无效）。

## WxHelper 2.6（实际 2.5，版本号写错）分析 2026-11-29
- 设备已装：versionName=2.6 / versionCode=17 / 安装于 11-29 00:57，dex 5.26MB→5.81MB。
- 新增 native 库：`libdex_idx.so`(2.6MB，替代 libdexkit.so)、`libwxhelper_analytics.so`(567KB)、`libwxhelper_silk.so`(325KB)、`libwxhelper_wxgf.so`(372KB)；`libwxhelper_guard.so` 更新(411,512B)。
- 新功能：聊天记录镜像解密（Root 直接读库，136 会话极速恢复 191ms）、AI 分析套件（DeepSeek/OpenAI/硅基流动/通义千问/Gemini/Ollama，本地脱敏）、统计/画报/关系画像/年度回忆、通知栏快捷回复、Telegram 风格消息菜单、Silk 语音包、表情包增强、红包/骰子/猜拳固定结果、液态玻璃动效。
- 反检测：`magisk` 检测串 2→8、`LSPosed` 5→7；协议键 `wechat_vc/wechat_installed/wechat_adapted`、`/proc/self/wxhb`、`ack:` 计数不变；`moduleVersionCode` 3→4。
- ⚠️ 内置加密伴生模块 `assets/wxh_comp_pkg.dat`（PK zip + WinZip AES，97,158B），APK 可"自动刷入伴生模块"（会装 `wxhelper_zygisk_hide`）→ **不要点**，否则与我们 `normsg_guard_zygisk` 双模块冲突。
- 兼容性实测（与我们的 v3.8）：CFI shadow 3/3 标记成功；他的 `System.loadLibrary("dex_idx") ok`；hook 命中 `normsg.c$p/c$q`；0 崩溃；状态页显示"模块已就绪"。

## v3.9 + WxHelper 2.6(18) 伴生模块 v1.2.1 逆向 2026-11-29
- APK 内置伴生模块：`assets/wxh_comp_pkg.dat` = WinZip AES-256 加密 zip，内含 `companion.xz`；CompanionBundleSpec 标明 `moduleId=wxhelper_zygisk_hide, moduleVersion=v1.2.1, moduleVersionCode=4` → 与作者单独发的 1.2.1 zip 同版本。
- 1.2.1 install 脚本变化：customize.sh 增加静默安装模式（读 `/data/adb/zygisksu/.wxhelper_auto_mode`），其余不变。
- 1.2.1 .so 逆向改动（对比 1.2.0）：
  1) 新增 CFI shadow 自登记函数（0x24DA0, 3800B）：把模块自身 256KB 区间在 CFI shadow 写 1（kUncheckedShadow）。
  2) 状态串新增字段：完整格式 `;zygisk_loaded=1;plt_ok=%d;dl_hook=%d;jni_skipped_self=1;linux_open=%d;cfi_ok=%d`（字符串表新增 `;cfi_ok=%d`，1.2.0 无此串）。
  3) 控制路径 1500→1512B、init 7380→7384B；其余函数为布局位移。
- 我们 v3.9 已补 cfi_ok（gCfiOk：登记成功或无 CFI 记 1）+ CFI shadow 自登记，实测 `CFI shadow marked=3/3`，微信 0 崩溃。
- DexKit "异常" 真相：微信设置→WxHelper 设置→DexKit 调试弹窗显示 `DexKit 已初始化 · 132 条规则`、命中 50、**异常仅 1 条** `[infra] r_23`（unsupported，single key rescan finished without usable...）→ 作者该版本规则未适配微信 8.0.80(3220)，与 zygisk 模块无关。

## v4.0-webui：合并作者最新源码（1.2.1+） 2026-11-29
- 作者发来最新 `zygisk_hide.cpp`（289,013B / 6,678 行，比旧基底多 295 行），新增：
  1) 官方 `EnsureSelfCfiShadowUnchecked()`（+281 行）：走原始 svc 读 /proc/self/maps，按 inode/dev 匹配本模块全部 r-xp 段，解析 [anon:cfi shadow] 连续影区间，mprotect RW→写 kCfiUncheckedShadow(1)→恢复 R；未映射时静默跳过并允许后续 dlopen 补登。
  2) 状态串 `kObfStatusDiagFmt` 增加 `;cfi_ok=%d`，值取 `gCfiShadowOk`（4 参：plt/dl/linux_open/cfi_ok）。
  3) 新增全局 `gCfiShadowMapped/gCfiShadowOk`；`postAppSpecialize` 在 JNI/PLT hook 前调用 `EnsureSelfCfiShadowUnchecked()`。
  4) dlopen 相关 ±6 行调整。
- 需要配套 core 新符号（作者未发新 hpp，我们自行补）：`kCfiShadowEntrySize=2`、`kCfiUncheckedShadow=1`、`IsCfiShadowMapsTag()`、`ComputeCfiShadowWriteSpan()`（(addr>>18)<<1 语义，clamp 连续影区间）。
- 合并方式：以作者新 cpp 为基底，重放我们的补丁（运行期日志开关 WxhLogEnabled/WxhLogPrint、双自包 dev.probe.normsg、状态串追加 `;wechat_installed=1;wechat_adapted=1;wechat_vc=3220`、selfcheck 日志门），去掉我们此前的 CFI/cfi_ok 手写版（改用官方实现）。
- 实测（重启 #24）：`CFI shadow 自登记完成: ok=1 execSegs=1 shadow=0x77dac00000..0x785ac00000`（区间正好 2GB=kShadowSize）；微信 0 崩溃；WxHelper 设置入口正常；DexKit 调试 132 条规则、命中 50、**异常 0**（此前 r_23 为负缓存陈旧，清缓存后消失）。
- 产物：`环境伪装-zygisk-v4.0-webui.zip`（vc42）。

## v4.1-webui：完整合并 WxHelper 1.3.0FIX 2026-12-13
- 拆包结论：`wxhelper-zygisk-hide1.3.0FIX.zip`（v1.3.0 / vc5）中 `zygisk/arm64-v8a.so` 与 1.2.1 **字节完全相同**（SHA256 49F6BB…），无内核代码变化；新增内容全在脚本 + `bin/wxhelper_sched_keeper`（468,176B ELF，arm64）。
- 新增 keeper：定时发送硬件 RTC 保活守护进程。str: timerfd_create/timerfd_settime、CLOCK_BOOTTIME_ALARM/CLOCK_REALTIME_ALARM、/sys/power/wake_lock、/dev/freezer/cgroup.procs、/dev/cpuset；状态目录 /data/adb/wxhelper_sched_keeper（enabled.flag/stop.flag/keeper.lock/keeper.pid/status.json），默认关闭，由 WXHelper 设置开启后写 enabled.flag。
- 脚本合并（1.3.0FIX 逻辑 + 我们原有逻辑）：
  - customize.sh：memory_type=0 + denylist_enforce 策略选择（默认 2/UM，音量键可选 1/DE，支持 .wxhelper_auto_mode 预设），备份到 /data/adb/zygisksu/.normsg_*.bak，写 .denylist_mode；bin 权限 0755。
  - post-fs-data.sh：每启动确保 memory_type=0、按 .denylist_mode 同步 denylist_enforce；保留 prefs→props 转发。
  - service.sh：保留 WebUI 心跳/JNI pending；新增 boot_completed 后按 enabled.flag 拉起 keeper（默认不拉），清理 legacy /data/adb/service.d/wxhelper_sched_keeper.sh。
  - uninstall.sh：恢复 memory_type/denylist_enforce + 停 keeper + 清理状态目录。
- 实测（重启 #25）：模块加载 4 映射、CFI `ok=1 execSegs=1`；zygisksu 值 memory_type=0/denylist_enforce=2、.normsg_* 备份与 .denylist_mode=2 已生成；keeper 默认未运行；手动拉起 keeper 成功（pid/lock/status.json，CLOCK_REALTIME_ALARM 就绪）后停止清理；微信 0 崩溃；日志关后 0 行。
- 已移除旧 author 模块目录（其 v1.2.1 已禁用且被 v4.1 完全取代）。
- 产物：`环境伪装-zygisk-v4.1-webui.zip`（vc43，318,934B）。

## 面板 v1.6：手机管家 17.12.1 适配 2026-12-13
- 系统更新：PLK110_17.0.2.301(CN01)，手机管家 com.coloros.phonemanager 17.9.3(vc1700009003) → **17.12.1(vc1700012001)**，APK 105MB→77.8MB，dex 6→4 (58MB→33MB)。
- 新包结构变化（dex class_def 实测）：
  - 保留：`AppRiskProvider`、`AppRiskResult$OutputData`（AppRisk 反诈查询入口不变）
  - 删除/重命名：`VirusCloudScanner`、`AiDetectStatistics`(外层类)、`AiVoiceDetectDCSUtils`、`com.oplus.nearx.track.TrackApi`
  - 新增：反诈上报改走 obus SDK `com.oplus.drs.track.TrackWrapper#track(group,event,map)`；云端校验入口变成 `nf7`（含 getVerifyApp 逻辑）；AppRiskResult protobuf 入口改名：实例方法 `m76toBuilder()`、builder 类 `AppRiskResult$OutputData$b`、setter `i(int)`、build `m105build()`
- 面板适配（v1.5 → v1.6 / vc6→7）：
  1) `ProbeHook.buildNotCompared` 改为**签名反射**（不依赖混淆名）：先找 OutputData 静态工厂(旧版 newBuilder)，否则找静态默认实例 + 实例 toBuilder + nested builder(新版)；int setter/build/toByteArray 全部按签名/返回类型定位，同时兼容 17.9.x 与 17.12.x。
  2) `AntiFraud` 新增 `com.oplus.drs.track.TrackWrapper#track(String,String,…)` 钩子（6 个重载），按事件名 anti_fraud/ai_detect/fraud 前缀拦截；旧 nearx TrackApi 钩子保留为 legacy。
  3) `hookVerifyApp` 支持新类 `nf7`（boolean 参数 + List 返回），旧 VirusCloudScanner 优先。
  4) 启动时打印 `[PM] version x (vc)` 便于诊断。
  5) 版本 1.6 (vc7)。
- 实测（content call 直连 provider）：`PM -> AppRiskProvider.call` → `buildNotCompared: ret=-3 via b/i/a` → `PM !! call() -> ret=-3`，返回 `Bundle[{outputData=[8,-3,...]}]`；`AFB drs TrackWrapper.track -> 6 hooked`；微信重启后 4 映射正常、0 崩溃。
- 已知遗留：aivoicecalldetect 旧的 AiDetectStatistics/AiVoiceDetectDCSUtils 类已不存在（外层类被 R8 合并），旧钩子仅打印 skip 不再生效；新上报仍由 drs TrackWrapper 兜底拦截。


## v4.2-webui：完整合并 WxHelper 1.4.0 2026-12-14/15
### 1.4.0 新增内容（作者包 wxhelper-zygisk-hide1.4.0.zip，v1.4.0 / vc6）
- 新内核改动：`.so` 338,088B（比 1.2.1 的 334,448B 大），新增 **scope.list 自定义作用域**：
  preAppSpecialize 里在默认作用域（com.tencent.mm / com.mfxiao.wxhelper）都不匹配时，
  用 `api.getModuleDir()` 拿模块目录 fd → `openat(fd, "scope.list")` → 逐行解析包名 → 匹配则视作微信目标进程。
  匹配规则：去空白、忽略 `#` 注释、包名需 3..128 字符且合法（字母开头，`a-zA-Z0-9_.`，至少一个点）；匹配 `pkg` 或 `pkg:*` 子进程。
- 新增脚本：`bin/wxh_ctl.sh`（WebUI 控制后端：status/scan/set-mode/reapply-mode/scope-add/scope-del/list-apps/keepalive/restart-wechat）、
  `bin/perf_syncd`（RTC 保活守护，替代 1.3.0 的 wxhelper_sched_keeper；状态目录 `/data/adb/.perf_syncd/`，active.flag/run.pid/state.json）、
  `webroot/index.html`（KSU WebUI 实时控制台：作用域管理 + 策略切换 + 保活开关）。
- 策略持久化：`/data/adb/.wxhelper_zygisk/denylist_mode`（1/2/none），模块目录 `scope.list` 同步；策略变更通过 `zygiskd enforce-denylist` 实时下发。
- 仍保留 memory_type=0（作者 1.4.0 不再动 memory_type；我们为与既有行为一致保留）。

### 2. 我们的合并（v4.2-webui，vc44）
- 脚本全部采用 1.4.0 逻辑 + 我们的 WebUI（index.html 加「实时控制台」入口 → console.html）/ JNI pending / prefs→props 转发。
- `bin/wxh_ctl.sh` 适配本模块：MODDIR 回退到 normsg_guard_zygisk；内置作用域加 dev.probe.normsg；scan/moduleLoaded/SCAN_PAT 识别 normsg_guard_zygisk。
- `webroot/console.html` = 作者控制台，CTL 路径改为本模块。
- `.so`：在 v4.1 源码（作者 1.2.1 源码 + 我们补丁）基础上**手工实现 scope.list 读取**（固定候选路径，不依赖 getModuleDir）：
  `/data/adb/.wxhelper_zygisk/scope.list` → `/data/adb/modules/normsg_guard_zygisk/scope.list` → 旧作者模块目录。
- 修正 zygisk.hpp 的 api_table 布局回原版（曾误改成 Api 顺序，导致 setOption 错位/PLT hook 首次生效引发 open 家族 FORTIFY abort）。
- 拆分 FORTIFY `__open_2` / `__openat_2` 与 `open`/`openat` 的原始函数指针（`orig_open_2`/`orig_openat_2` + HookedOpen2/HookedOpenat2），修复"FORTIFY: open: called with O_CREAT/O_TMPFILE but no mode"崩溃。
- 去掉 liblog 依赖（`WxhLogPrint` 改为 dlopen liblog + dlsym `__android_log_vprint`），`Android.mk` 去掉 -llog、加 `-Wl,--exclude-libs,ALL`。
- 重建后 API 表正确 → `PLT Hook 提交完成: committed=1`。

### 3. 实机验证（重启 #40，so md5 de6ae29a）
- 微信：4 映射、CFI ok=1 execSegs=1、JNI hook 就绪、RSA 验签 mode=b、崩溃 0。
- PLT Hook：`新增 libs=447 committed=1`。
- scope.list：scope-add 时钟 app 后 4 映射 + 9 条 ZygiskHide 日志；scope-del 后恢复。
- perf_syncd：keepalive on → 进程/state.json（CLOCK_REALTIME_ALARM）正常；off 停止。
- 已知未解：非目标进程残留 3 映射（作者原版 0）；不影响使用。
- 教训：`api_table` 与 `Api` 是两个不同的结构，别把 Api 顺序套到 api_table 上。


## v4.3-webui：最终版 2026-12-15
- 在 v4.2 基础上：
  - `MatchesCustomScope` 改为**优先用 `api->getModuleDir()` 拿模块目录 fd 读 scope.list**（对齐作者 1.4.0 的做法；失败回退到固定路径候选）。
  - 清理全部调试日志。
  - 最终 so md5 `0f6dc5060e3b45bef31145eb2eb7c569`（352,064 B）。
- 最终验证（重启 #48）：
  - 微信 4 映射、CFI ok、JNI hook 就绪、RSA 验签成功、崩溃 0。
  - `PLT Hook 提交完成: committed=1`（#47 验证）。
  - scope.list：scope-add 时钟 app → 4 映射；scope-del 恢复。
  - 控制台 status：v4.3-webui vc45 正常。
- 「非目标进程 3 映射」的真相：settings 的 3 段是 `r-xp 0x1000-0x51000 + rw-p + rw-p`，**ELF 头页（0x0-0x1000）已被 unmap**；微信 4 段含头页。说明 Zygisk Next 的 dlclose 部分执行（头页卸载），非完全残留——与作者原版（0 映射）有差，但不影响使用，已接受为已知项。
- 产物：`环境伪装-zygisk-v4.3-webui.zip`（vc45，329,529 B）。


## v4.3-webui 终版（作者 1.4.0 源码基底）2026-12-15 晚
### 拿到作者仓库源码
- 用户提供 `WEIXINDAOCHU-master.zip` → `work/wxhelper_repo/WEIXINDAOCHU-master/`。
- 关键源码：`zygisk-hide/jni/{zygisk_hide.cpp(299,453B), zygisk_hide_core.hpp(87,738B), zygisk.hpp, sched_keeper.cpp}` 等；构建脚本 `build_zygisk.ps1`；`build/wxhelper-zygisk-hide1.4.0.zip`。
- 以**作者 1.4.0 源码为基底**重新合并，替换掉之前的 1.2.1-based 手工改源码。

### 根因（「非目标进程 3 映射」）终于定位
- 作者 `zygisk.hpp` 的 `api_table` 布局：`0x00 impl, 0x08 registerModule, 0x10 hookJniNativeMethods, 0x18 pltHookRegister, 0x20 exemptFd, 0x28 pltHookCommit, 0x30 connectCompanion, 0x38 setOption, 0x40 getModuleDir, 0x48 getFlags`（含 static_assert）。
- 之前「恢复原版」的布局把 `exemptFd` 放末尾 → `setOption` 落到 +0x30 (`connectCompanion`) → `DLCLOSE` 打错槽位 → 非目标进程不卸载。
- 用作者 zygisk.hpp 原文件 + 作者 `api_table` 后：**settings / system_server maps=0**（之前 3）。
- 同时拿到作者 1.4.0 额外优化：fortify `__open_2`/`__openat_2` 拆分、`gRealLoaderDlopen`、`IsSafePltTarget`、MatchesScopeListText 等（旧 1.2.1 源码没有）。

### 以作者 1.4.0 源码为基底的合并（我们的补丁）
- 双包检测：`kObfSelfModulePackage2 = "dev.probe.normsg"`，在 `preAppSpecialize` 里把 `dev.probe.normsg` 也当自包。
- extra status：`kObfStatusSuffixExtra = ";wechat_installed=1;wechat_adapted=1;wechat_vc=3220"`，在 diag 串后追加。
- 日志开关：`WxhLogEnabled()`（`persist.sys.wxh.log=1`，进程内缓存）+ `WxhLogPrint`（dlopen liblog + dlsym `__android_log_vprint`）+ `#define __android_log_print WxhLogPrint`。
- scope.list：用作者原版 `MatchesCustomScopeList(api_, niceName)`（`api->getModuleDir()` + openat）。
- `Android.mk` 修 `-Wl,-soname,libnormsg_hide.so`（之前是坏的 `--no-undefined`）。

### 最终产物
- so: `8f6d7be21610bc60c573139f7b8fbf51`（353,768 B）
- zip: `环境伪装-zygisk-v4.3-webui.zip`（330,245 B，12 条目）
- 验证（重启 #50）：settings maps=0、system_server maps=0、微信 4 映射、CFI ok、JNI 就绪、RSA 成功、scope-add 时钟 app → 4 映射、WXHelper 正常、崩溃 0（无关进程除外）。
- `plt_ok=0`（committed=0）是作者 1.4.0 同款行为（pltHookCommit 返回 false），不影响功能。

### 源码备份
- 旧手工合并版：`jni/zygisk_hide.v43_ours.cpp.bak`、`jni/zygisk_hide_core.v43_ours.hpp.bak`
- 作者原版：`work/wxhelper_auth140_src/{zygisk_hide.cpp,zygisk_hide_core.hpp,zygisk.hpp}`


---

## 面板 v1.7：DexKit 版本适配 2026-12-16
- 依据：作者 `dosc/dexkit指南.md` 第 2 行——严禁直接 Hook 被混淆的类/方法/字段名，须用 DexKit 适配多版本。v1.6 写死的 `nf7` 不合规。
- 离线分析（`pm_17.12.1/PhoneManager-17.12.1.apk`，从设备拉取，81,554,807 B）：`nf7` 即 R8 后的 `VirusCloudScanner`，`b(boolean)` 即 `getVerifyApp(forceRefresh)`，是整个 APK 中**唯一**调用 `com.oplus.cloud.cloudscan.IScanner.verifyThirdApps` 的方法（jadx xref total=1），日志串 `getVerifyApp() error `/`forceRefresh=`。
- 改造：
  1) `app/build.gradle.kts`：`implementation("org.luckypray:dexkit:2.3.1")`，`ndk.abiFilters += arm64-v8a`（APK 内 `lib/arm64-v8a/libdexkit.so` 398,232 B），versionCode 8 / versionName 1.7。
  2) 新增 `VerifyAppResolver.kt`：三级查询——strict（invokeMethods `verifyThirdApps` + returnType List + paramTypes boolean）→ medium（仅 invokeMethods）→ loose（usingStrings `getVerifyApp()`），候选全部反射校验（`(boolean)List`）并去重；结果写入 `<PM cacheDir>/normsg_dexkit_cache.json`（key：schema + 管家 versionCode）；解析顺序 = 缓存 → 签名反射（VirusCloudScanner / nf7 兜底）→ 后台 DexKit 扫描（延迟 5 s，MIN_PRIORITY 线程，仅在非主线程）。
  3) `ProbeHook.hookVerifyApp` 改为 resolver 驱动：先装即时找到的方法，扫描到后再补装（按 Method 去重）。`scheduleScan` 在包加载时拿不到 Application，故在后台线程延迟后再取 context。
- 真机（PLK110，管家 17.12.1 vc1700012001）：`[PM] dexkit verifyApp: strict hits=1 -> public static final java.util.List nf7.b(boolean) (117 ms)`；缓存写入 `{"schema":1,"pmVc":1700012001,"class":"nf7","method":"b","desc":"@boolean"}`；重启 `:service` 进程后 `cache hit` 不再扫描；AppRiskProvider 钩子仍 `ret=-3`，`logcat -b crash` 无 phonemanager 条目。
- 构建：`JAVA_HOME=C:\Users\xiaom\.jdks\ms-17.0.19`，Gradle 9.4.1（`~/.gradle/wrapper/dists/gradle-9.4.1-bin/...`），`assembleDebug`。
- 产物：`环境伪装-面板-v1.7-dexkit适配.apk`（36,314,159 B），已安装。
- 注意：`debug.normsg.verifyapp` 是诊断开关，默认 0；验证时 `setprop debug.normsg.verifyapp 1`，结束已设回 0。验证 provider 用 `content call --uri content://com.oplus.phonemanager.AppRiskProvider --method getCurrentInstall` 可拉起 `:service` 进程（无 launcher activity）。
- 离线分析工具：`work\tools\jadx-headless-mcp-0.7.1-all.jar`（`--transport http --port 8765 --apk <apk>`，MCP 工具 `get_class_source` / `get_xrefs_to_method`）；DexKit 桌面版无 2.x JVM 产物（Maven `org.luckypray:dexkit` 仅 aar），PC 侧只做静态分析，扫描在设备上验证。

## 面板 v1.7-glass：Comma 液态玻璃 UI 2026-12-16
- 来源：用户给的 Comma 玻璃控件评估包（`comma-glass-315\comma-glass-315-extracted\`，原样源码，**AGPL-3.0**，无 Compose 控件，不是可编译 SDK）。README 结论：View/Canvas/RenderNode + 内嵌 AGSL RuntimeShader，API 33 起可用。
- 移植（原样放入 `app\src\main\java\surf\comma\android\...`，只把 `import surf.comma.android.R` 改成 `dev.probe.normsg.R`）：`ui/widget/LiquidGlass.kt`（GlassSheet 材质 + GlassSurface 纯色玻璃 + GlassPress）、`BackdropBlurLayout.kt`（页面录制，底栏玻璃采样用）、`GlassMenuMorph.kt`（LiquidGlass 引用它）、`ui/theme/DesignMotion.kt`、`DesignSpring.kt`。依赖 `androidx.dynamicanimation:dynamicanimation:1.1.0`；颜色 token 在 `res/values/glass_tokens.xml` + `values-night/`（token_bg_primary / token_glass_rim / token_glass_line，Comma 原值）。
- 评估包自身缺一处：`BackdropBlurLayout.kt` 的 `backdropAlphaAt` 调用了包里不存在的 `featherAlphaAt`，按其 `12-upstream-tests` 的断言（0→1，1→0，0.5→0.5，两端无接缝）补成 smoothstep。
- Compose 接法（`dev/probe/normsg/Glass.kt`）：Comma 没有 Compose 控件，每块玻璃 = Compose Box + `AndroidView` 承载 drawable。
  - `GlassSurfaceColor`：Comma `GlassSurface` 的运行时颜色版（Miuix 主题色随时切换）。
  - `GlassPanel`：玻璃卡片（圆角 22dp，内容 Column 定尺寸，玻璃 matchParentSize 垫底，上下各 4 级父容器关掉裁剪让边缘光/阴影露出）。卡片之间行加了 `RowDivider` 细线，作用域标签改为 `GlassChip` 玻璃胶囊。
  - `GlassCapsuleButton`：玻璃胶囊按钮（「刷新状态」），按压跟随手指点亮 + 轻微缩放（Compose Animatable 驱动 `setPress`）。
- 底栏（`dev/probe/normsg/GlassTabBar.kt`）：按 Comma 自己 shell 的接法——`BackdropBlurLayout(GLASS)` 当页面父容器（`ComposeView` 在里面），底栏是它上面的兄弟 View，自己的 `draw()` 里先 `drawContent` 画透页面、再 `drawFloating` 画玻璃、再画图标；胶囊 `setFloatingGroup`，选中项是玻璃自己画出的 28dp 透镜 `GlassMark`（切换时 ValueAnimator 滑过去），按压 `trackPress` 膨胀点亮。Miuix 的 `GlassNavigationBar` / `layerBackdrop` 已移除。Activity 改为 `setContentView(FrameLayout{host, bar})`，底栏 margin 处理了系统栏 inset；加了 `values-night/themes.xml` 避免暗色启动白闪。
- 版本文案改为读包信息（`appVersion()`），不再写死。
- 真机（PLK110）：暗色/亮色均正常，卡片/胶囊/底栏玻璃可见，底栏能真实折射滚动到其下的卡片（文字、开关在玻璃里弯折），切 Tab 透镜滑动，切 Tab 无崩溃。中途踩坑：透镜动画 `ValueAnimator.start()` 会同步回调首帧， animator 必须先登记再 start，否则递归 StackOverflow（已修）。
- 构建：同 v1.7 命令。产物 `环境伪装-面板-v1.7-玻璃UI.apk`，已安装。
- **许可提示**：面板源码里现在含 AGPL-3.0 的 Comma 代码，若对外分发面板需按 AGPL 提供源码。

---

## 交接（2026-12-16）
- 最新交接手记：`HANDOVER-2026-12-16.md`（现状/根因/构建重放/验证流程/待办/工作区布局）
- 目录索引：`README.md`
- 工作区已整理：work 根目录 12/14 之后的 312 个临时脚本/日志已归档到 `mm/session_20261214-15/`。


---

## 交接（2026-12-22）
- 新交接手记：`HANDOVER-2026-12-22.md`（zygisk 1.4.1 脚本已合入未打包/未验证；lsp 3.8FIX 隐藏合并待做）
- 规范：`SPEC.md`（命名/合并/构建/验证门禁/红线）
- 源码交付包：`normsg-guard-src-2026-12-22.zip`（含 panel/ + zygisk/ + tools/ + author-ref/ + docs/）；目录副本 `deliver-20261222/normsg-guard/`；大小与 SHA-256 见同目录 `normsg-guard-src-2026-12-22.sha256`
- 交付包内 `tools/` 增补作者隐藏实现摘录（`mhh_pm.txt`、`mhp_struct.txt`、`mhh_struct.txt`、`mhh_hooks.txt`、`mhh_normsg.txt`、`diff_ours_141.txt`、`diff141.txt`），`docs/` 增补 `SKILL-反检测验证闭环.md`

## 工作区整理（2026-12-22）
- `mm` 根目录历史产物归入 `archive/`（不删除）：`releases/zygisk` 41、`releases/panel-apk` 11、`research` 5、`research/source-apks` 2、`screenshots` 18、`logs` 26、`scripts` 13、`backups` 3，合计 119 个文件；完整清单见 `archive/MANIFEST-2026-12-22.md`。
- 根目录只保留当前文档、当前交付包/校验文件、可回滚产物（`环境伪装-zygisk-v4.3-webui.zip`、`环境伪装-面板-v1.7-dexkit适配.apk`）与源码目录。
- 同步修正：`README.md`（更新为 12-22 索引）、`HANDOVER-2026-12-22.md`（路径约定/工具摘录/文档索引）、`SPEC.md`（SKILL 引用/`module` 与 `panel` 对应说明）、`README-deliver.md`（docs/tools 描述）；文档统一 UTF-8 + LF。

## 合并（2026-12-22 晚：作者 4.1 + ohide v4.6）
- 素材：`WEIXINDAOCHU-master.zip` 4.1 / vc39（`zygisk-hide` 标 1.4.1 / vc7）、`ohide-glass-v4.6-all-deliverables.zip`（APK 仅 smali 补丁，base `Ohide-v6.2-1.7-arm64.apk` sha256 `77a2fa2a…`）。
- 作者 4.1 核对：lsp `ModuleHidePolicy`/`ZygiskBindingVerifier` 与 4.0 相同，`ModuleHideHook` 仅 `RustDexSession`→`DexFastSession`；zygisk 脚本与 1.4.1 包相同，但 `jni/zygisk_hide.cpp` 更新（fortified `__open_2`/`__openat_2` 独立入口/原指针、`__openat` 注册）。
- zygisk 合并：作者 4.1 cpp 为基底 + 我们 4 个补丁（双包常量/自判、extra status、日志门控）。`.so` 354,904 B，md5 `b145c6a491a1fe8dd8714595ad3dc728`；`module.prop` v4.5-webui / vc47；zip `环境伪装-zygisk-v4.5-webui.zip`（333,779 B，12 条目）。
- lsp 合并：新增 `HidePolicy.kt`（移植 `ModuleHidePolicy`，保留隐藏包超集，coexist 只隐藏自身）、`HideFramework.kt`（移植框架层 PM/AM/栈/ClassLoader 隐藏与 loadClass 拦截）；`StealthHook.java` 改为 `install(ClassLoader)` 薄入口。APK 版本 9 / 1.8，Gradle `assembleDebug` 成功。
- ohide 整合：从新构建 APK 取 26 个隐藏类 smali 覆盖进 `Ohide-glass-chrome-v4.6-test.apk` 的 `classes3.dex`（保留 UI），产物 `session_20261222-merge/Ohide-glass-chrome-v4.6-hide41.apk`（36,830,332 B，sha256 `7a3b5454…`）；因原测试私钥不在包内，用新测试证书（SHA256 `0f3b0779…`）签名，不能直接覆盖 v4.6。
- 手机管家自适配：`VerifyAppResolver.kt` 已是 DexKit 三级定位，本次未改。以上均**未真机验证**。

## 首发版本 v1.0 + 真机验证（2026-12-22 18:2x）
- 版本号重置（GitHub 首发）：zygisk `module.prop` → `v1.0 / vc1`；panel `app/build.gradle.kts` → `1 / 1.0`；ohide APK Manifest 原地改为 `1.0 / 1`（等长改写 + 重新签名）→ `work/mm/Ohide-v1.0.apk`（36,830,332 B，sha256 `e90ec0f56449785876453452ce1f705a1f970c460c4709389a69b0412992a838`）；模块 zip `环境伪装-zygisk-v1.0-webui.zip`（333,763 B，sha256 `f114e7c2c02a534e68a79dc5d4f9846f8790001a261459c3adfe8ead2b39cd23`；`customize.sh`/`webroot` 文案同步 v1.0 + 4.1）。
- 真机（PLK110，重启于 18:20）：WeChat maps=4、settings maps=0、system_server maps=0；`CFI shadow ok=1 execSegs=1`、`Zygisk 伴生模块就绪 (JNI+PLT): self=0 jniHook=1`；LSPosed `loaded com.tencent.mm`、`hide framework pm=true stack=true cls=true coexist=true`；无相关崩溃；`persist.sys.wxh.log` 已回 0。
- 模块 v1.0 安装后 `modules_update` 待重启生效（`/data/adb/modules` 的 module.prop 已显示 v1.0）；APK v1.0 已 `install -r -d` 覆盖成功。详见 `HANDOVER-2026-12-22.md` §10。

## 修复：v1.0 微信白屏（2026-12-22 18:33）
- 根因：ANR trace 显示主线程在 `HidePolicy.isHiddenClassName` 等待 `kotlin.text.StringsKt__StringsKt` 初始化，与 `HideFramework` 的 `ClassLoader.loadClass` hook 互相递归（hook 内调用 Kotlin `startsWith(..., ignoreCase=false)` 扩展触发类加载；预热门 `isHiddenClassName("")` 被空串短路）。
- 修复：`isHiddenClassName` 改用 String 成员 `startsWith/indexOf`；预热门改非空类名；loadClass hook 入口加 `classLoadReentry` 并把隐藏判定包在 reentry 守卫内。
- 重新构建并覆盖安装 `Ohide-v1.0.apk`（sha256 `4960f728d3eff52dce577fa7ffcd1cbc6b85d939351a7431f3c4f8dc65c5d472`）；微信主界面正常显示，maps=4，无新 ANR/崩溃。

## 诊断页状态修正（2026-12-22 18:38）
- `StatusProbe.kt`：`nativeActive` 改为读 `/proc/<微信pid>/maps`（不依赖调试日志），补充解析 `hide framework pm=… stack=… cls=… coexist=…`；`HideFramework` 在 coexist 下日志 `stack=skip`。
- 实测开 `persist.sys.wxh.log=1` 重启微信：`内联 SVC #0 扫描完成: 新增修补=18 累计=18 跳过=0`（`svcPatched/svcTotal` 来源）；验证后属性已回 0。
- 最终 `Ohide-v1.0.apk`：36,834,428 B，sha256 `6c20d4de6bd86b67d5877c2b87fe46105eaa6d4f4e09019e42a48210f953c48a`；诊断页 `原生模块活动=true`。
