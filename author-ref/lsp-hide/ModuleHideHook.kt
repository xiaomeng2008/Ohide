package com.mfxiao.wxhelper.lsp.hook.hide

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.VersionedPackage
import android.os.Build
import android.os.Looper
import android.util.Log
import com.mfxiao.wxhelper.lsp.config.ModuleSettings
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitDiagnostics
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitKey
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitManager
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitPrewarmRegistry
import com.mfxiao.wxhelper.lsp.dexkit.RustDexSession
import com.mfxiao.wxhelper.lsp.resource.ModuleResourceManager
import com.mfxiao.wxhelper.lsp.util.WxLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.io.PrintStream
import java.io.PrintWriter
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 微信宿主模块隐藏 Hook。
 *
 * 结合 Android 框架稳定入口（PackageManager、ActivityManager、StackTrace/printStackTrace、
 * ClassLoader/DexPathList 文本净化与 `Class.forName`/`ClassLoader.loadClass` 拦截）与基于 Rust 规则引擎
 * 定位的微信 Normsg/WCProbe 探测入口（`WCProbe$Info` 底层 Native 代理、`c$q` 回调链与
 * `TinkerCrashProtect` 栈检测），在 App 层屏蔽本模块包名、类名、加载路径、调用栈帧、动态包名探测及
 * `PACKAGE_ADDED` 广播上报；底层 Native `SVC #0` 系统调用与 `/proc/self/maps` 净化由配套 Zygisk 模块协同完成。
 */
object ModuleHideHook {

    private const val FEATURE_NAME = "hide"
    private val TAG = DyDexKitDiagnostics.tagForFeature(FEATURE_NAME)
    private const val PROVIDER_NAME = "wechat_hide_resolver"
    private const val NORMSG_PACKAGE = "com.tencent.mm.normsg"
    private const val WCPROBE_INFO_CLASS = "com.tencent.mm.normsg.WCProbe\$Info"
    internal const val WCPROBE_FALLBACK_RULE_ID = "wechat_hide_wcprobe_wrapper_fallback_v1"
    private const val BASE_DEX_CLASSLOADER_CLASS = "dalvik.system.BaseDexClassLoader"
    private const val DEX_PATH_LIST_CLASS = "dalvik.system.DexPathList"
    private const val DEX_PATH_ELEMENT_CLASS = "dalvik.system.DexPathList\$Element"
    private const val MAX_CLASSLOADER_PARENT_DEPTH = 5

    private val frameworkInstalled = AtomicBoolean(false)
    private val frameworkHideReady = AtomicBoolean(false)
    private val hookedMethodKeys = ConcurrentHashMap.newKeySet<String>()
    private val wcProbeInstalledLoaders = ConcurrentHashMap.newKeySet<Int>()
    private val normsgInstalledLoaders = ConcurrentHashMap.newKeySet<Int>()
    private val tinkerInstalledLoaders = ConcurrentHashMap.newKeySet<Int>()
    private val bypassDepth = ThreadLocal<Int>()
    private val stackFilterReentry = ThreadLocal<Boolean>()
    private val classLoadReentry = ThreadLocal<Boolean>()
    private val printStackTraceReentry = ThreadLocal<Boolean>()

    @Volatile
    private var trustedClassLoaders: Set<ClassLoader> = emptySet()

    @Volatile
    private var activeHostClassLoader: ClassLoader? = null

    /**
     * 在当前线程临时绕过模块隐藏过滤，供本模块自身读取资源或偏好时使用。
     *
     * @param block 需要以真实包可见性执行的代码块。
     * @return 代码块返回值。
     */
    inline fun <T> runWithoutHide(block: () -> T): T {
        enterBypass()
        return try {
            block()
        } finally {
            exitBypass()
        }
    }

    /**
     * 增加当前线程的隐藏绕过嵌套计数。
     */
    @PublishedApi
    internal fun enterBypass() {
        val current = bypassDepth.get() ?: 0
        bypassDepth.set(current + 1)
    }

    /**
     * 减少当前线程的隐藏绕过嵌套计数并在归零时清理 ThreadLocal。
     */
    @PublishedApi
    internal fun exitBypass() {
        val current = bypassDepth.get() ?: 0
        if (current <= 1) {
            bypassDepth.remove()
        } else {
            bypassDepth.set(current - 1)
        }
    }

    /**
     * 判断当前线程是否处于内部绕过窗口内。
     *
     * @return 若处于绕过窗口返回 true。
     */
    private fun isBypassed(): Boolean {
        return (bypassDepth.get() ?: 0) > 0
    }

    /**
     * 注册模块隐藏所需的跨版本 DexKit 预热任务与完成回调。
     *
     * 即使 `ModuleSettings.moduleHideEnabled` 暂未开启，首次预热仍一次性扫描并缓存隐藏规则；
     * 仅在开关开启时安装对应方法 Hook。保持 `isCacheUsable = null` 以复用
     * [DyDexKitPrewarmRegistry] 的零反射原生加密缓存批量快检，同时通过 `onCacheHit`
     * 在 `init` 尚未完成安装时零扫描补装，已在 `init` 完成安装的冷启动路径按 `loaderId` O(1) 短路。
     */
    fun registerDexKitPrewarmProvider() {
        DyDexKitPrewarmRegistry.registerProvider(PROVIDER_NAME) { classLoader ->
            val loaderId = System.identityHashCode(classLoader)
            listOf(
                DyDexKitPrewarmRegistry.Task(
                    taskId = DyDexKitManager.methodProgressTaskId(
                        DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS,
                        classLoader
                    ),
                    progressText = DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS.progressText,
                    onCacheHit = {
                        if (ModuleSettings.moduleHideEnabled && !wcProbeInstalledLoaders.contains(loaderId)) {
                            runCatching {
                                installWcProbeHooks(
                                    resolveWcProbeNativeMethods(classLoader, allowDexKitScan = false),
                                    classLoader
                                )
                            }.onFailure {
                                WxLog.e(TAG, "WCProbe 缓存命中回调安装 Hook 失败，保留宿主原行为", it)
                            }
                        }
                    },
                    action = {
                        val methods = resolveWcProbeNativeMethods(classLoader, allowDexKitScan = true)
                        if (ModuleSettings.moduleHideEnabled) {
                            installWcProbeHooks(methods, classLoader)
                        }
                    }
                ),
                DyDexKitPrewarmRegistry.Task(
                    taskId = DyDexKitManager.methodProgressTaskId(
                        DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS,
                        classLoader
                    ),
                    progressText = DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS.progressText,
                    onCacheHit = {
                        if (ModuleSettings.moduleHideEnabled && !normsgInstalledLoaders.contains(loaderId)) {
                            runCatching {
                                installNormsgCallbackHooks(
                                    resolveNormsgCallbackMethods(classLoader, allowDexKitScan = false),
                                    classLoader
                                )
                            }.onFailure {
                                WxLog.e(TAG, "Normsg 缓存命中回调安装 Hook 失败，保留宿主原行为", it)
                            }
                        }
                    },
                    action = {
                        val methods = resolveNormsgCallbackMethods(classLoader, allowDexKitScan = true)
                        if (ModuleSettings.moduleHideEnabled) {
                            installNormsgCallbackHooks(methods, classLoader)
                        }
                    }
                ),
                DyDexKitPrewarmRegistry.Task(
                    taskId = DyDexKitManager.methodProgressTaskId(
                        DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS,
                        classLoader
                    ),
                    progressText = DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS.progressText,
                    onCacheHit = {
                        if (ModuleSettings.moduleHideEnabled && !tinkerInstalledLoaders.contains(loaderId)) {
                            runCatching {
                                installTinkerProtectHooks(
                                    resolveTinkerProtectMethods(classLoader, allowDexKitScan = false),
                                    classLoader
                                )
                            }.onFailure {
                                WxLog.e(TAG, "TinkerCrashProtect 缓存命中回调安装 Hook 失败，保留宿主原行为", it)
                            }
                        }
                    },
                    action = {
                        val methods = resolveTinkerProtectMethods(classLoader, allowDexKitScan = true)
                        if (ModuleSettings.moduleHideEnabled) {
                            installTinkerProtectHooks(methods, classLoader)
                        }
                    }
                )
            )
        }
        DyDexKitPrewarmRegistry.registerOnFinished(PROVIDER_NAME) { classLoader ->
            if (!ModuleSettings.moduleHideEnabled) return@registerOnFinished
            val loaderId = System.identityHashCode(classLoader)
            // 已在 Application.attach 缓存快路径完成全部 3 组隐藏 Hook 安装时直接短路，避免预热完成回调重复触发 JNI 反射解析。
            if (!wcProbeInstalledLoaders.contains(loaderId)) {
                runCatching {
                    installWcProbeHooks(resolveWcProbeNativeMethods(classLoader, allowDexKitScan = false), classLoader)
                }.onFailure {
                    WxLog.e(TAG, "预热完成回调补装 WCProbe Hook 失败", it)
                }
            }
            if (!normsgInstalledLoaders.contains(loaderId)) {
                runCatching {
                    installNormsgCallbackHooks(resolveNormsgCallbackMethods(classLoader, allowDexKitScan = false), classLoader)
                }.onFailure {
                    WxLog.e(TAG, "预热完成回调补装 Normsg Hook 失败", it)
                }
            }
            if (!tinkerInstalledLoaders.contains(loaderId)) {
                runCatching {
                    installTinkerProtectHooks(resolveTinkerProtectMethods(classLoader, allowDexKitScan = false), classLoader)
                }.onFailure {
                    WxLog.e(TAG, "预热完成回调补装 TinkerCrashProtect Hook 失败", it)
                }
            }
        }
    }

    /**
     * 在 `Application.attach` 后初始化模块隐藏 Hook。
     *
     * 1. 立即安装稳定的 Android 框架层隐藏（PackageManager、ActivityManager、StackTrace、ClassLoader）。
     * 2. 仅从版本隔离缓存读取 DexKit 结果（`allowDexKitScan = false`）并立即安装，确保冷启动
     *    命中缓存时零扫描开销且绝不阻塞主线程；各组隐藏 Hook 独立做异常边界隔离。
     * 3. 若 `WCProbe` Native 缓存尚未就绪（如首次冷启动预热窗口，或 `:hotpot..` `NormsgDataService`
     *    等未加载 DexKit 的微信子进程），通过未混淆稳定锚点 `com.tencent.mm.normsg.WCProbe$Info`
     *    按唯一参数/返回签名安装结构化兜底保护。
     *
     * @param context 微信宿主 Context。
     * @param classLoader Tinker 注入完成后的统一宿主 ClassLoader。
     * @return 当且仅当模块隐藏已启用且核心框架隐藏 Hook 安装到位时返回 `true`；否则返回 `false` 供入口拦截后续业务模块加载。
     */
    fun init(context: Context, classLoader: ClassLoader): Boolean {
        if (!ModuleSettings.moduleHideEnabled) {
            DyDexKitDiagnostics.recordInfraEvent(
                event = "hide_disabled",
                feature = FEATURE_NAME,
                detail = "reason=setting_off"
            )
            return false
        }

        val frameworkReady = runCatching {
            installFrameworkHooks(context, classLoader)
        }.onFailure {
            WxLog.e(TAG, "安装框架层模块隐藏失败，阻断业务模块加载", it)
        }.getOrDefault(false)

        if (!frameworkReady) {
            DyDexKitDiagnostics.recordInfraEvent(
                event = "hide_not_ready",
                feature = FEATURE_NAME,
                detail = "reason=framework_hide_incomplete"
            )
            return false
        }

        runCatching {
            val wcProbeMethods = resolveWcProbeNativeMethods(classLoader, allowDexKitScan = false)
            if (wcProbeMethods.isNotEmpty()) {
                installWcProbeHooks(wcProbeMethods, classLoader)
            } else {
                // 首次冷启动预热前或 :hotpot.. 等无 DexKit 子进程下，使用未混淆 WCProbe$Info 包装层兜底。
                val fallbackMethods = resolveWcProbeWrapperFallbackMethods(classLoader)
                if (fallbackMethods.isNotEmpty()) {
                    installWcProbeHooks(
                        methods = fallbackMethods,
                        classLoader = classLoader,
                        markNativeInstalled = false,
                        sourceTag = "wcprobe_wrapper_fallback"
                    )
                }
            }
        }.onFailure {
            WxLog.e(TAG, "初始化 WCProbe 隐藏 Hook 失败，保留宿主原行为", it)
        }

        runCatching {
            val normsgMethods = resolveNormsgCallbackMethods(classLoader, allowDexKitScan = false)
            installNormsgCallbackHooks(normsgMethods, classLoader)
        }.onFailure {
            WxLog.e(TAG, "初始化 Normsg 回调隐藏 Hook 失败，保留宿主原行为", it)
        }

        runCatching {
            val tinkerMethods = resolveTinkerProtectMethods(classLoader, allowDexKitScan = false)
            installTinkerProtectHooks(tinkerMethods, classLoader)
        }.onFailure {
            WxLog.e(TAG, "初始化 TinkerCrashProtect 隐藏 Hook 失败，保留宿主原行为", it)
        }
        return true
    }

    /**
     * 安装不依赖宿主混淆符号的 Android 框架层隐藏（PackageManager、ActivityManager、StackTrace/printStackTrace、
     * ClassLoader/DexPathList 文本净化与类加载拦截）。
     *
     * 安装顺序上必须先完成 `dalvik.system.*` 类解析与 `toString` 挂钩，最后再挂钩 `Class.forName` /
     * `ClassLoader.loadClass`，避免初始化阶段触发多余拦截判断。
     *
     * @param context 宿主 Context，用于获取真实 PackageManager 实现类。
     * @param classLoader 宿主 ClassLoader。
     * @return 核心框架隐藏（PackageManager、StackTrace、ClassLoader）均安装成功时返回 `true`。
     */
    private fun installFrameworkHooks(context: Context, classLoader: ClassLoader): Boolean {
        if (!frameworkInstalled.compareAndSet(false, true)) return frameworkHideReady.get()

        val pmReady = installPackageManagerHooks(context)
        installActivityManagerHooks()
        val stackReady = installStackTraceHooks()
        installClassLoaderToStringHooks()
        val classReady = installClassLoadingHooks(classLoader)
        val allReady = pmReady && stackReady && classReady
        frameworkHideReady.set(allReady)
        DyDexKitDiagnostics.recordInfraEvent(
            event = if (allReady) "framework_hide_installed" else "framework_hide_incomplete",
            feature = FEATURE_NAME,
            detail = "pkg=${ModuleHidePolicy.SELF_PACKAGE_NAME} pm=$pmReady stack=$stackReady cls=$classReady classLoader=${classLoader.javaClass.simpleName}"
        )
        return allReady
    }

    /**
     * Hook `ApplicationPackageManager`（及当前宿主 `packageManager` 实际实现类），对宿主屏蔽本模块包名。
     *
     * Hook 点说明：
     * - 目标类：`context.packageManager.javaClass`（回退 `android.app.ApplicationPackageManager`）。
     * - 定位依据：Android 框架公开与稳定实现类，不依赖微信混淆符号。
     * - Hook 目的：拦截包列表枚举、单包查询（含 Android 8+ `VersionedPackage` 重载）、签名校验、
     *   安装来源查询、显式与隐式 Intent 组件查询及 UID 反查包名。
     * - 兼容风险：部分 ROM 返回不可变 `List`，采用写时复制替换 `param.result` 防止 `UnsupportedOperationException`。
     * - 失败降级：单接口 Hook 失败仅记录日志并跳过；核心 `getInstalledPackages` 与 `getPackageInfo` 缺失时返回 `false`。
     *
     * @param context 宿主 Context。
     * @return 核心包查询隐藏 Hook（`getInstalledPackages` 与 `getPackageInfo`）均安装成功时返回 `true`。
     */
    private fun installPackageManagerHooks(context: Context): Boolean {
        val pmClass = runCatching {
            context.packageManager?.javaClass
        }.getOrNull() ?: runCatching {
            Class.forName("android.app.ApplicationPackageManager")
        }.getOrNull() ?: return false

        val listFilterHook = object : XC_MethodHook() {
            /**
             * 在包列表、应用列表或组件解析结果返回后，使用写时复制过滤命中隐藏清单的条目。
             *
             * @param param Xposed 方法回调参数，返回值可能为只读或可变 `List`。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                runCatching {
                    val rawList = param.result as? List<*> ?: return
                    val filtered = ModuleHidePolicy.filterListCopyOnHit(rawList) { item ->
                        ModuleHidePolicy.isHiddenPackageName(extractPackageNameFromPmItem(item))
                    }
                    if (filtered !== rawList) {
                        param.result = filtered
                    }
                }
            }
        }

        val targetQueryHook = object : XC_MethodHook() {
            /**
             * 在按包名或 `VersionedPackage` 查询前先用纯内存 O(1) 匹配快速过滤非隐藏包名，
             * 避免高频调用触发配置读取与 ThreadLocal 查询。
             *
             * @param param Xposed 方法回调参数，首个参数为目标包名或 `VersionedPackage`。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pkgArg = extractPackageNameArg(param.args) ?: return
                if (!ModuleHidePolicy.isHiddenPackageName(pkgArg)) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                param.throwable = PackageManager.NameNotFoundException(pkgArg)
            }
        }

        val installerQueryHook = object : XC_MethodHook() {
            /**
             * 拦截 `getInstallerPackageName(String)` 对隐藏包名的探测。
             *
             * 按 AOSP `ApplicationPackageManager.getInstallerPackageName` 契约，包不存在时抛出
             * `IllegalArgumentException` 而非未声明的受检异常 `NameNotFoundException`。
             *
             * @param param Xposed 方法回调参数，首个参数为目标包名。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                val pkgArg = if (args.isNotEmpty()) args[0] as? String else null
                if (pkgArg == null || !ModuleHidePolicy.isHiddenPackageName(pkgArg)) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                param.throwable = IllegalArgumentException("Unknown package: $pkgArg")
            }
        }

        val checkSignaturesHook = object : XC_MethodHook() {
            /**
             * 拦截 `checkSignatures(String, String)` 对隐藏包名的双参数签名比对。
             *
             * 同时检查第 1、第 2 个包名参数，命中隐藏清单时按 AOSP 契约返回
             * [PackageManager.SIGNATURE_UNKNOWN_PACKAGE]，避免抛出未声明的受检异常。
             *
             * @param param Xposed 方法回调参数，前两个参数为待比对包名或 UID。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                if (args.size < 2) return
                val firstPkg = args[0] as? String
                val secondPkg = args[1] as? String
                if (firstPkg == null && secondPkg == null) return
                if (!ModuleHidePolicy.isHiddenCheckSignaturesArgs(firstPkg, secondPkg)) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                param.result = PackageManager.SIGNATURE_UNKNOWN_PACKAGE
            }
        }

        val intentQueryHook = object : XC_MethodHook() {
            /**
             * 在 Intent 组件解析前先校验显式目标包名是否命中隐藏清单，未命中直接放行以降低高频查询开销。
             *
             * @param param Xposed 方法回调参数，首个参数为目标 `Intent`。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                val intent = if (args.isNotEmpty()) args[0] as? Intent else null
                val targetPkg = intent?.`package` ?: intent?.component?.packageName
                if (targetPkg == null || !ModuleHidePolicy.isHiddenPackageName(targetPkg)) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                param.result = emptyList<ResolveInfo>()
            }

            /**
             * 在隐式 Intent（如 `ACTION_MAIN` / `CATEGORY_LAUNCHER`）组件查询返回后，
             * 二次过滤结果列表中的隐藏包 `ResolveInfo`，补齐无显式包名时的漏网查询。
             *
             * @param param Xposed 方法回调参数，返回值为 `List<ResolveInfo>`。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                runCatching {
                    val rawList = param.result as? List<*> ?: return
                    val filtered = ModuleHidePolicy.filterListCopyOnHit(rawList) { item ->
                        ModuleHidePolicy.isHiddenPackageName(extractPackageNameFromPmItem(item))
                    }
                    if (filtered !== rawList) {
                        param.result = filtered
                    }
                }
            }
        }

        val launchIntentHook = object : XC_MethodHook() {
            /**
             * 在查询启动 Intent 前先做隐藏包名快速过滤，仅命中模块包名时校验开关并返回 null。
             *
             * @param param Xposed 方法回调参数，首个参数为目标包名。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                val pkgArg = if (args.isNotEmpty()) args[0] as? String else null
                if (pkgArg == null || !ModuleHidePolicy.isHiddenPackageName(pkgArg)) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                param.result = null
            }
        }

        val installedPkgsHooked = hookAllByName(pmClass, "getInstalledPackages", listFilterHook)
        hookAllByName(pmClass, "getInstalledPackagesAsUser", listFilterHook)
        hookAllByName(pmClass, "getInstalledApplications", listFilterHook)
        hookAllByName(pmClass, "getInstalledApplicationsAsUser", listFilterHook)
        val pkgInfoHooked = hookAllByName(pmClass, "getPackageInfo", targetQueryHook)
        hookAllByName(pmClass, "getApplicationInfo", targetQueryHook)
        hookAllByName(pmClass, "getPackageUid", targetQueryHook)
        hookAllByName(pmClass, "getInstallerPackageName", installerQueryHook)
        hookAllByName(pmClass, "getInstallSourceInfo", targetQueryHook)
        hookAllByName(pmClass, "getPackageGids", targetQueryHook)
        hookAllByName(pmClass, "checkSignatures", checkSignaturesHook)
        hookAllByName(pmClass, "queryIntentActivities", intentQueryHook)
        hookAllByName(pmClass, "queryIntentServices", intentQueryHook)
        hookAllByName(pmClass, "queryBroadcastReceivers", intentQueryHook)
        hookAllByName(pmClass, "getLaunchIntentForPackage", launchIntentHook)

        hookAllByName(
            pmClass,
            "getPackagesForUid",
            object : XC_MethodHook() {
                /**
                 * 在 `getPackagesForUid` 返回后剔除隐藏包名，若全部被剔除则按 AOSP 契约返回 `null`。
                 *
                 * @param param Xposed 方法回调参数，返回值为 `String[]`。
                 */
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                    runCatching {
                        val raw = param.result as? Array<*> ?: return
                        val filtered = raw.filterIsInstance<String>()
                            .filterNot { ModuleHidePolicy.isHiddenPackageName(it) }
                        if (filtered.size != raw.size) {
                            param.result = if (filtered.isEmpty()) null else filtered.toTypedArray()
                        }
                    }
                }
            }
        )
        return installedPkgsHooked > 0 && pkgInfoHooked > 0
    }

    /**
     * 从 `PackageManager` 查询参数数组中提取首个目标包名（兼容 `String` 与 Android 8+ `VersionedPackage`）。
     *
     * @param args Hook 回调收到的实参数组。
     * @return 提取到的包名；首参非包名类型时返回 `null`。
     */
    private fun extractPackageNameArg(args: Array<Any?>?): String? {
        if (args == null || args.isEmpty()) return null
        val first = args[0] ?: return null
        if (first is String) return first
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && first is VersionedPackage) {
            return first.packageName
        }
        return null
    }

    /**
     * 从 `PackageManager` 返回列表的单个条目中提取所属应用包名。
     *
     * @param item 列表元素（`PackageInfo` / `ApplicationInfo` / `ResolveInfo`）。
     * @return 提取到的包名；非支持类型时返回 `null`。
     */
    private fun extractPackageNameFromPmItem(item: Any?): String? {
        return when (item) {
            is PackageInfo -> item.packageName
            is ApplicationInfo -> item.packageName
            is ResolveInfo -> item.activityInfo?.packageName
                ?: item.serviceInfo?.packageName
                ?: item.providerInfo?.packageName
            else -> null
        }
    }

    /**
     * Hook `ActivityManager` 运行进程与服务枚举接口，使用写时复制过滤包含本模块包名的记录。
     */
    private fun installActivityManagerHooks() {
        hookAllByName(
            ActivityManager::class.java,
            "getRunningAppProcesses",
            object : XC_MethodHook() {
                /**
                 * 在 `getRunningAppProcesses` 返回后剔除命中隐藏清单的进程记录。
                 *
                 * @param param Xposed 方法回调参数，返回值为运行进程列表。
                 */
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                    runCatching {
                        val rawList = param.result as? List<*> ?: return
                        val filtered = ModuleHidePolicy.filterListCopyOnHit(rawList) { item ->
                            val info = item as? ActivityManager.RunningAppProcessInfo ?: return@filterListCopyOnHit false
                            ModuleHidePolicy.isHiddenPackageName(info.processName) ||
                                info.pkgList?.any { ModuleHidePolicy.isHiddenPackageName(it) } == true
                        }
                        if (filtered !== rawList) {
                            param.result = filtered
                        }
                    }
                }
            }
        )

        hookAllByName(
            ActivityManager::class.java,
            "getRunningServices",
            object : XC_MethodHook() {
                /**
                 * 在 `getRunningServices` 返回后剔除命中隐藏清单的服务记录。
                 *
                 * @param param Xposed 方法回调参数，返回值为运行服务列表。
                 */
                @Suppress("DEPRECATION")
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                    runCatching {
                        val rawList = param.result as? List<*> ?: return
                        val filtered = ModuleHidePolicy.filterListCopyOnHit(rawList) { item ->
                            val info = item as? ActivityManager.RunningServiceInfo ?: return@filterListCopyOnHit false
                            val pkg = info.service?.packageName ?: info.process
                            ModuleHidePolicy.isHiddenPackageName(pkg)
                        }
                        if (filtered !== rawList) {
                            param.result = filtered
                        }
                    }
                }
            }
        )
    }

    /**
     * Hook `Thread.getStackTrace`、`Thread.getAllStackTraces`、`Throwable.getStackTrace`、
     * `Log.getStackTraceString` 以及 `Throwable.printStackTrace(PrintWriter/PrintStream)`，
     * 过滤调用栈与崩溃打印输出中的本模块和 Xposed/LSPosed 栈帧。
     *
     * @return `Thread.getStackTrace` 与 `Throwable.getStackTrace` 均安装成功时返回 `true`。
     */
    private fun installStackTraceHooks(): Boolean {
        val stackArrayHook = object : XC_MethodHook() {
            /**
             * 在调用栈数组返回后剔除模块与框架栈帧，并通过线程重入守卫避免递归过滤。
             *
             * @param param Xposed 方法回调参数。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                if (stackFilterReentry.get() == true) return
                stackFilterReentry.set(true)
                try {
                    @Suppress("UNCHECKED_CAST")
                    val raw = param.result as? Array<StackTraceElement> ?: return
                    val filtered = ModuleHidePolicy.filterStackTraceElements(raw)
                    if (filtered !== raw) {
                        param.result = filtered
                    }
                } finally {
                    stackFilterReentry.remove()
                }
            }
        }

        val threadStackHooked = hookAllByName(Thread::class.java, "getStackTrace", stackArrayHook)
        val throwableStackHooked = hookAllByName(Throwable::class.java, "getStackTrace", stackArrayHook)
        hookAllByName(
            Log::class.java,
            "getStackTraceString",
            object : XC_MethodHook() {
                /**
                 * 在 `Log.getStackTraceString` 返回后过滤包含隐藏特征的异常栈行。
                 *
                 * @param param Xposed 方法回调参数。
                 */
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                    val raw = param.result as? String ?: return
                    val sanitized = ModuleHidePolicy.sanitizeStackTraceString(raw)
                    if (sanitized !== raw) {
                        param.result = sanitized
                    }
                }
            }
        )

        val printWriterHook = object : XC_MethodHook() {
            /**
             * 在 `Throwable.printStackTrace(PrintWriter)` 执行前替换为过滤包装写入器。
             *
             * 因 AOSP `Throwable.printStackTrace` 内部直接调用私有的 `getOurStackTrace()` 而不经过
             * `getStackTrace()`，通过幂等包装 `PrintWriter` 可拦截自身、cause 及 suppressed 全部栈帧。
             *
             * @param param Xposed 方法回调参数，首个参数为目标 `PrintWriter`。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                if (printStackTraceReentry.get() == true) return
                val writer = param.args.firstOrNull() as? PrintWriter ?: return
                printStackTraceReentry.set(true)
                try {
                    val wrapped = ModuleHidePolicy.wrapPrintWriter(writer)
                    if (wrapped !== writer) {
                        param.args[0] = wrapped
                    }
                } finally {
                    printStackTraceReentry.remove()
                }
            }
        }

        val printStreamHook = object : XC_MethodHook() {
            /**
             * 在 `Throwable.printStackTrace(PrintStream)` 执行前替换为过滤包装打印流。
             *
             * 无参 `Throwable.printStackTrace()` 会转发至 `printStackTrace(System.err)`，因此一并受此钩子保护。
             *
             * @param param Xposed 方法回调参数，首个参数为目标 `PrintStream`。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                if (printStackTraceReentry.get() == true) return
                val stream = param.args.firstOrNull() as? PrintStream ?: return
                printStackTraceReentry.set(true)
                try {
                    val wrapped = ModuleHidePolicy.wrapPrintStream(stream)
                    if (wrapped !== stream) {
                        param.args[0] = wrapped
                    }
                } finally {
                    printStackTraceReentry.remove()
                }
            }
        }

        hookExactMethod(Throwable::class.java, "printStackTrace", PrintWriter::class.java, printWriterHook)
        hookExactMethod(Throwable::class.java, "printStackTrace", PrintStream::class.java, printStreamHook)

        hookAllByName(
            Thread::class.java,
            "getAllStackTraces",
            object : XC_MethodHook() {
                /**
                 * 在 `Thread.getAllStackTraces` 返回后按线程逐一过滤隐藏栈帧。
                 *
                 * @param param Xposed 方法回调参数。
                 */
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                    if (stackFilterReentry.get() == true) return
                    stackFilterReentry.set(true)
                    try {
                        @Suppress("UNCHECKED_CAST")
                        val rawMap = param.result as? Map<Thread, Array<StackTraceElement>> ?: return
                        var modified = false
                        val copy = HashMap<Thread, Array<StackTraceElement>>(rawMap.size)
                        for ((thread, frames) in rawMap) {
                            val filtered = ModuleHidePolicy.filterStackTraceElements(frames) ?: frames
                            if (filtered !== frames) {
                                modified = true
                            }
                            copy[thread] = filtered
                        }
                        if (modified) {
                            param.result = copy
                        }
                    } finally {
                        stackFilterReentry.remove()
                    }
                }
            }
        )
        return threadStackHooked > 0 && throwableStackHooked > 0
    }

    /**
     * Hook `dalvik.system.BaseDexClassLoader.toString()`、`dalvik.system.DexPathList.toString()` 与
     * `dalvik.system.DexPathList$Element.toString()`，净化其中暴露模块或框架路径的条目。
     */
    private fun installClassLoaderToStringHooks() {
        val classLoaderToStringHook = object : XC_MethodHook() {
            /**
             * 在 `BaseDexClassLoader` / `DexPathList` 转字符串后移除隐藏路径条目并收紧空白分隔符。
             *
             * @param param Xposed 方法回调参数。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                val raw = param.result as? String ?: return
                val sanitized = ModuleHidePolicy.sanitizeClassLoaderString(raw)
                if (sanitized !== raw) {
                    param.result = sanitized
                }
            }
        }

        val elementToStringHook = object : XC_MethodHook() {
            /**
             * 在 `DexPathList$Element.toString()` 返回后置空包含隐藏特征的单个 DEX/APK 元素。
             *
             * @param param Xposed 方法回调参数。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                val raw = param.result as? String ?: return
                val sanitized = ModuleHidePolicy.sanitizeDexPathElementString(raw)
                if (sanitized !== raw) {
                    param.result = sanitized
                }
            }
        }

        runCatching {
            Class.forName(BASE_DEX_CLASSLOADER_CLASS)
        }.onSuccess { clazz ->
            hookAllByName(clazz, "toString", classLoaderToStringHook)
        }.onFailure {
            WxLog.d(TAG, "未找到 $BASE_DEX_CLASSLOADER_CLASS，跳过 toString 隐藏: ${it.message}")
        }

        runCatching {
            Class.forName(DEX_PATH_LIST_CLASS)
        }.onSuccess { clazz ->
            hookAllByName(clazz, "toString", classLoaderToStringHook)
        }.onFailure {
            WxLog.d(TAG, "未找到 $DEX_PATH_LIST_CLASS，跳过 toString 隐藏: ${it.message}")
        }

        runCatching {
            Class.forName(DEX_PATH_ELEMENT_CLASS)
        }.onSuccess { clazz ->
            hookAllByName(clazz, "toString", elementToStringHook)
        }.onFailure {
            WxLog.d(TAG, "未找到 $DEX_PATH_ELEMENT_CLASS，跳过 toString 隐藏: ${it.message}")
        }
    }

    /**
     * Hook `java.lang.Class.forName`（全部重载）与 `java.lang.ClassLoader.loadClass`（全部重载），
     * 阻止宿主探测 Xposed/LSPosed/FrameworkBridge 与本模块类。
     *
     * 为避免破坏本模块自身初始化、资源布局加载（`ModuleResourceManager`）及 LSPosed 内部类加载，
     * 对可信 ClassLoader 链与可信直接调用方直接放行，并通过 `classLoadReentry` 与 `runWithoutHide`
     * 防止重入递归。
     *
     * @param hostClassLoader 微信宿主主 ClassLoader。
     * @return `ClassLoader.loadClass` 隐藏钩子安装成功时返回 `true`。
     */
    private fun installClassLoadingHooks(hostClassLoader: ClassLoader): Boolean {
        activeHostClassLoader = hostClassLoader
        trustedClassLoaders = collectTrustedClassLoaders(hostClassLoader)
        // 显式触发 ModuleHidePolicy <clinit> 并预热类加载判定路径，防止首次进入 Class.forName /
        // ClassLoader.loadClass 回调时因延迟加载 ModuleHidePolicy 引发重入递归或 ClassCircularityError。
        ModuleHidePolicy.isHiddenClassName("")
        ModuleHidePolicy.isClassLoadCallerTrusted(emptyArray())

        val classLoaderLoadClassHook = object : XC_MethodHook() {
            /**
             * 在 `ClassLoader.loadClass` 执行前拦截宿主类加载器对隐藏类名的探测。
             *
             * 性能契约：冷启动与运行期 `ClassLoader.loadClass` 调用量高达数万次，因此前置执行已预热且零分配的
             * [ModuleHidePolicy.isHiddenClassName] 判定；99.99% 正常宿主类直接短路返回，避免每次类加载都访问
             * `ThreadLocal` 与 `PrefsManager` 同步时钟检查。
             *
             * @param param Xposed 方法回调参数，兼容 `(String)`、`(String, boolean)` 及 `(Module, String)` 重载。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                val className = (if (args.isNotEmpty()) args[0] as? String else null)
                    ?: (if (args.size > 1) args[1] as? String else null)
                    ?: return
                if (!ModuleHidePolicy.isHiddenClassName(className)) return
                if (classLoadReentry.get() == true) return
                if (!ModuleSettings.moduleHideEnabled || isBypassed()) return
                val receiverLoader = param.thisObject as? ClassLoader
                if (shouldBlockClassLoad(receiverLoader)) {
                    param.throwable = ClassNotFoundException(className)
                }
            }
        }

        return runWithoutHide {
            // 不 Hook Class.forName，避免 LSPHooker 改变单参 forName 的 Reflection.getCallerClass() 加载器。
            hookAllByName(ClassLoader::class.java, "loadClass", classLoaderLoadClassHook) > 0
        }
    }

    /**
     * 收集本模块、模块资源 Context 与 Xposed/LSPosed 框架专用的可信 ClassLoader 集合。
     *
     * 使用引用相等集合（`IdentityHashMap`）并在遇到宿主、系统或 BootClassLoader 前终止向上遍历，
     * 确保绝不会将宿主或公共系统类加载器误标为可信。
     *
     * @param hostClassLoader 微信宿主 ClassLoader。
     * @return 只读快照形式的可信 ClassLoader 集合。
     */
    private fun collectTrustedClassLoaders(hostClassLoader: ClassLoader): Set<ClassLoader> {
        val systemLoader = runCatching { ClassLoader.getSystemClassLoader() }.getOrNull()
        val bootLoader = Any::class.java.classLoader
        val collected = Collections.newSetFromMap(IdentityHashMap<ClassLoader, Boolean>())

        /**
         * 将指定加载器及其非公共祖先加载器加入可信集合。
         *
         * @param start 起始类加载器，可为空。
         */
        fun addChain(start: ClassLoader?) {
            var current = start
            var depth = 0
            while (current != null &&
                depth < MAX_CLASSLOADER_PARENT_DEPTH &&
                current !== hostClassLoader &&
                current !== systemLoader &&
                current !== bootLoader
            ) {
                if (!collected.add(current)) break
                current = current.parent
                depth++
            }
        }

        addChain(ModuleHideHook::class.java.classLoader)
        addChain(XposedBridge::class.java.classLoader)
        addChain(runCatching { ModuleResourceManager.getContext()?.classLoader }.getOrNull())
        return Collections.unmodifiableSet(collected)
    }

    /**
     * 判断给定 ClassLoader 或其近邻父加载器是否属于本模块或 Xposed/LSPosed 专用可信加载器。
     *
     * @param loader 待判定的目标 ClassLoader，可为空。
     * @return 属于模块/框架可信加载器链时返回 true；宿主、系统、Boot 或空加载器返回 false。
     */
    private fun isTrustedClassLoader(loader: ClassLoader?): Boolean {
        if (loader == null) return false
        val hostLoader = activeHostClassLoader
        val systemLoader = runCatching { ClassLoader.getSystemClassLoader() }.getOrNull()
        val bootLoader = Any::class.java.classLoader
        val moduleResLoader = runCatching { ModuleResourceManager.getContext()?.classLoader }.getOrNull()
        val trusted = trustedClassLoaders
        var current: ClassLoader? = loader
        var depth = 0
        while (current != null && depth < MAX_CLASSLOADER_PARENT_DEPTH) {
            if (current === hostLoader || current === systemLoader || current === bootLoader) {
                return false
            }
            if (current === moduleResLoader || current in trusted) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    /**
     * 在确认类名命中隐藏前缀后，综合目标加载器与未过滤调用栈判定是否应拦截本次类加载。
     *
     * 通过 `classLoadReentry` 守卫防止判定逻辑自身触发重入递归，并在抓取原始调用栈时借用
     * [runWithoutHide] 绕过自身 StackTrace Hook，确保能准确识别模块或框架直接调用方。
     *
     * @param targetLoader `ClassLoader.loadClass` 接收者或 `Class.forName` 显式传入的加载器，可为空。
     * @return 确认为非可信宿主探测且应抛出 `ClassNotFoundException` 时返回 true。
     */
    private fun shouldBlockClassLoad(targetLoader: ClassLoader?): Boolean {
        if (classLoadReentry.get() == true) return false
        classLoadReentry.set(true)
        return try {
            if (isTrustedClassLoader(targetLoader)) {
                false
            } else {
                val rawStack = runWithoutHide { Throwable().stackTrace }
                !ModuleHidePolicy.isClassLoadCallerTrusted(rawStack)
            }
        } finally {
            classLoadReentry.remove()
        }
    }

    /**
     * 解析 `WCProbe$Info` 底层对应的 Native 探测方法。
     *
     * 优先命中 [DyDexKitManager] 缓存并校验加载器可见性与方法签名；若缓存条目的签名或加载器
     * 全部校验失败，记录 `signature_invalid` 诊断事件并在允许扫描时失效陈旧缓存后触发重扫。
     *
     * @param classLoader 微信宿主 ClassLoader。
     * @param allowDexKitScan 是否允许在缓存未命中时触发 DexKit 扫描。
     * @return 已解析并通过校验的方法列表；缓存未命中且禁止扫描时返回空列表。
     */
    internal fun resolveWcProbeNativeMethods(
        classLoader: ClassLoader,
        allowDexKitScan: Boolean
    ): List<Method> {
        val key = DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS
        val rawCached = DyDexKitManager.readCachedMethods(
            key = key,
            classLoader = classLoader
        ).orEmpty()
        val cached = rawCached.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidWcProbeNativeMethod(it, NORMSG_PACKAGE)
        }
        if (cached.isNotEmpty()) {
            return cached
        }
        if (rawCached.isNotEmpty()) {
            DyDexKitDiagnostics.recordKeyEvent(
                key = key,
                event = "signature_invalid",
                source = "cache",
                detail = "raw=${rawCached.size} usable=0"
            )
            if (allowDexKitScan && !isMainThread()) {
                DyDexKitManager.invalidateKey(key, reason = "hide_wcprobe_cache_unusable")
            }
        }
        if (!allowDexKitScan || !DyDexKitManager.isInitialized() || isMainThread()) {
            return emptyList()
        }

        return DyDexKitManager.getOrFindMethods(
            key = key,
            classLoader = classLoader,
            progressText = key.progressText
        ) { session ->
            findWcProbeNativeMethods(session, classLoader)
        }.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidWcProbeNativeMethod(it, NORMSG_PACKAGE)
        }
    }

    /**
     * 通过未混淆稳定锚点类 `com.tencent.mm.normsg.WCProbe$Info` 按唯一静态参数/返回签名定位包装方法。
     *
     * 仅作为以下两种无原生缓存场景的轻量兜底：
     * 1. 首次冷启动 2000ms 延迟预热完成前；
     * 2. `:hotpot..`（承载 `NormsgDataService`，调用 `WCProbe$Info.g(Intent)`）等未初始化 DexKit 的子进程。
     * 定位过程不硬编码任何混淆方法名；若某签名匹配数量不等于 1，则视为歧义并安全跳过。
     *
     * 8.0.80 (3220) Smali 核验：
     * - `Lcom/tencent/mm/normsg/WCProbe$Info;->o(Ljava/lang/String;Z)Ljava/lang/String;` 唯一转发至 `c$p->ac`
     * - `Lcom/tencent/mm/normsg/WCProbe$Info;->g(Landroid/content/Intent;)[B` 唯一转发至 `c$p->am`
     *
     * @param classLoader 微信宿主 ClassLoader。
     * @param wrapperClassName 锚点包装类全限定名，默认 [WCPROBE_INFO_CLASS]（参数化以便 JVM 单元测试）。
     * @return 唯一命中的包装方法列表；类缺失或签名歧义时返回空列表。
     */
    internal fun resolveWcProbeWrapperFallbackMethods(
        classLoader: ClassLoader,
        wrapperClassName: String = WCPROBE_INFO_CLASS
    ): List<Method> {
        val startNs = System.nanoTime()
        val wrapperClass = runCatching {
            Class.forName(wrapperClassName, false, classLoader)
        }.getOrNull() ?: return emptyList()

        val declared = runCatching { wrapperClass.declaredMethods }.getOrNull().orEmpty()
        val staticMethods = declared.filter {
            Modifier.isStatic(it.modifiers) && !it.isSynthetic && !it.isBridge && isUsableMethod(it, classLoader)
        }
        val clientCheckMatches = staticMethods.filter { ModuleHidePolicy.isWcProbeClientCheckSignature(it) }
        val packageAddedMatches = staticMethods.filter { ModuleHidePolicy.isWcProbePackageAddedSignature(it) }

        val resolved = ArrayList<Method>(2)
        if (clientCheckMatches.size == 1) {
            resolved.add(clientCheckMatches[0])
        }
        if (packageAddedMatches.size == 1) {
            resolved.add(packageAddedMatches[0])
        }

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val targets = resolved.map { DyDexKitDiagnostics.describeMethod(it) }
        DyDexKitDiagnostics.recordDynamicRuleEvent(
            ruleId = WCPROBE_FALLBACK_RULE_ID,
            feature = FEATURE_NAME,
            event = if (resolved.isNotEmpty()) "fallback" else "scan_miss",
            source = "reflection_anchor",
            elapsedMs = elapsedMs,
            targets = targets,
            detail = "anchor=$wrapperClassName clientCheck=${clientCheckMatches.size} packageAdded=${packageAddedMatches.size}"
        )
        if (resolved.isNotEmpty()) {
            WxLog.d(
                TAG,
                "未混淆锚点兜底定位 WCProbe 包装方法（${resolved.size} 个）：${targets.joinToString("; ")}"
            )
        }
        return resolved
    }

    /**
     * 通过 [RustDexSession] 执行 `WCProbe$Info` 底层 Native 探测方法定位规则并校验签名与加载器。
     *
     * 8.0.80 (3220) Smali 核验：
     * - `Lcom/tencent/mm/normsg/c$p;->ac(Ljava/lang/String;Z)Ljava/lang/String;`
     * - `Lcom/tencent/mm/normsg/c$p;->am(Landroid/content/Intent;)[B`
     *
     * @param session 当前原生 Rust 扫描会话。
     * @param classLoader 宿主 ClassLoader。
     * @return 命中的底层 Native 方法列表。
     */
    internal fun findWcProbeNativeMethods(
        session: RustDexSession,
        classLoader: ClassLoader
    ): List<Method> {
        val candidates = runCatching {
            session.resolveMethods(
                key = DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS,
                classLoader = classLoader
            )
        }.getOrElse {
            WxLog.e(TAG, "DexKit 定位 WCProbe Native 方法失败", it)
            emptyList()
        }

        val resolved = LinkedHashMap<String, Method>()
        for (method in candidates) {
            if (!ModuleHidePolicy.isValidWcProbeNativeMethod(method, NORMSG_PACKAGE)) continue
            if (!isUsableMethod(method, classLoader)) continue
            val sigKey = buildMethodIdentityKey(method)
            if (resolved.putIfAbsent(sigKey, method) == null) {
                WxLog.d(
                    TAG,
                    "DexKit 定位 WCProbe Native 方法：${DyDexKitDiagnostics.describeMethod(method)}"
                )
            }
        }
        return resolved.values.toList()
    }

    /**
     * 解析 `com.tencent.mm.normsg` 中由 Native 回调的 Java 探测方法（包名清单、异步栈、应用名读取）。
     *
     * 优先命中缓存并校验加载器可见性与方法签名；若缓存全部失效则记录 `signature_invalid`
     * 并在允许扫描时清理陈旧键后触发重扫。
     *
     * @param classLoader 微信宿主 ClassLoader。
     * @param allowDexKitScan 是否允许在缓存未命中时触发 DexKit 扫描。
     * @return 已解析的方法列表。
     */
    internal fun resolveNormsgCallbackMethods(
        classLoader: ClassLoader,
        allowDexKitScan: Boolean
    ): List<Method> {
        val key = DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS
        val rawCached = DyDexKitManager.readCachedMethods(
            key = key,
            classLoader = classLoader
        ).orEmpty()
        val cached = rawCached.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidNormsgCallbackMethod(it, NORMSG_PACKAGE)
        }
        if (cached.isNotEmpty()) {
            return cached
        }
        if (rawCached.isNotEmpty()) {
            DyDexKitDiagnostics.recordKeyEvent(
                key = key,
                event = "signature_invalid",
                source = "cache",
                detail = "raw=${rawCached.size} usable=0"
            )
            if (allowDexKitScan && !isMainThread()) {
                DyDexKitManager.invalidateKey(key, reason = "hide_normsg_cache_unusable")
            }
        }
        if (!allowDexKitScan || !DyDexKitManager.isInitialized() || isMainThread()) {
            return emptyList()
        }

        return DyDexKitManager.getOrFindMethods(
            key = key,
            classLoader = classLoader,
            progressText = key.progressText
        ) { session ->
            findNormsgCallbackMethods(session, classLoader)
        }.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidNormsgCallbackMethod(it, NORMSG_PACKAGE)
        }
    }

    /**
     * 通过 [RustDexSession] 执行 `com.tencent.mm.normsg` 回调方法定位规则并校验签名与加载器。
     *
     * 8.0.80 (3220) Smali 核验（均声明于 `Lcom/tencent/mm/normsg/c$q;`）：
     * - `c29()Ljava/util/List;`：使用 `"[|]"` 拆分 `clicfg_android_check_installed_pkgs`
     * - `c15(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;`：读取包应用标签（委托 `e->Fj`）
     * - `c30()Ljava/util/List;`：同类中无 `Collections.sort` / `LinkedList` 且构造 `ArrayList(Collection)` 复制 `e->d`
     *
     * @param session 当前原生 Rust 扫描会话。
     * @param classLoader 宿主 ClassLoader。
     * @return 命中的回调方法列表。
     */
    internal fun findNormsgCallbackMethods(
        session: RustDexSession,
        classLoader: ClassLoader
    ): List<Method> {
        val candidates = runCatching {
            session.resolveMethods(
                key = DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS,
                classLoader = classLoader
            )
        }.getOrElse {
            WxLog.e(TAG, "DexKit 定位 Normsg 回调方法失败", it)
            emptyList()
        }

        val resolved = LinkedHashMap<String, Method>()
        for (method in candidates) {
            if (!ModuleHidePolicy.isValidNormsgCallbackMethod(method, NORMSG_PACKAGE)) continue
            if (!isUsableMethod(method, classLoader)) continue
            val sigKey = buildMethodIdentityKey(method)
            if (resolved.putIfAbsent(sigKey, method) == null) {
                val role = if (ModuleHidePolicy.isNormsgLabelCallbackSignature(method)) "应用标签查询" else "列表/栈回调"
                WxLog.d(
                    TAG,
                    "DexKit 定位 Normsg $role 方法：${DyDexKitDiagnostics.describeMethod(method)}"
                )
            }
        }
        return resolved.values.toList()
    }

    /**
     * 安装 `WCProbe` 探测方法隐藏 Hook（`ClientCheckHook` 结果净化与 `PACKAGE_ADDED` 拦截）。
     *
     * Hook 点说明：
     * - 目标类：DexKit 定位的 `com.tencent.mm.normsg.*` Native 方法（8.0.80 为 `c$p#ac` 与 `c$p#am`），
     *   或在兜底模式下为未混淆包装类 `com.tencent.mm.normsg.WCProbe$Info` 对应静态方法（8.0.80 为 `o` 与 `g`）。
     * - 定位依据：未混淆 `WCProbe$Info` 调用链 -> Native 修饰符 + 精确参数/返回类型签名。
     * - Hook 目的：净化 ClientCheckHook 返回字符串中的模块/框架特征；拦截包含隐藏包名的安装广播上报并返回空字节数组。
     * - 失败降级：逐方法独立 `runCatching` 隔离，失败时回滚去重键并记录诊断事件，保持宿主原行为。
     *
     * @param methods 解析得到的目标方法列表。
     * @param classLoader 当前宿主 ClassLoader。
     * @param markNativeInstalled 是否将当前 `classLoader` 记入 [wcProbeInstalledLoaders]（兜底包装层传入 `false` 以便预热后继续升级安装底层 Native Hook）。
     * @param sourceTag 诊断事件来源标识。
     */
    private fun installWcProbeHooks(
        methods: List<Method>,
        classLoader: ClassLoader,
        markNativeInstalled: Boolean = true,
        sourceTag: String = DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS.id
    ) {
        if (methods.isEmpty()) return
        val loaderId = System.identityHashCode(classLoader)
        var installedAny = false
        val newlyInstalledTargets = ArrayList<String>(methods.size)
        for (method in methods) {
            val hookKey = "wcprobe:$loaderId:${buildMethodIdentityKey(method)}"
            if (!hookedMethodKeys.add(hookKey)) {
                installedAny = true
                continue
            }

            val desc = DyDexKitDiagnostics.describeMethod(method)
            when {
                ModuleHidePolicy.isWcProbeClientCheckSignature(method) -> {
                    val hooked = runCatching {
                        XposedBridge.hookMethod(
                            method,
                            object : XC_MethodHook() {
                                /**
                                 * 在 ClientCheckHook 探测返回后净化命中本模块或 Xposed/LSPosed 特征的片段。
                                 *
                                 * @param param Xposed 方法回调参数，首参为分隔符字符串。
                                 */
                                override fun afterHookedMethod(param: MethodHookParam) {
                                    if (!ModuleSettings.moduleHideEnabled) return
                                    runCatching {
                                        val raw = param.result as? String ?: return
                                        val separator = param.args.getOrNull(0) as? String ?: ","
                                        val sanitized = ModuleHidePolicy.sanitizeClientCheckOutput(raw, separator)
                                        if (sanitized !== raw) {
                                            param.result = sanitized
                                        }
                                    }
                                }
                            }
                        )
                    }.onFailure { err ->
                        hookedMethodKeys.remove(hookKey)
                        WxLog.e(TAG, "安装 ClientCheckHook 净化 Hook 失败：$desc", err)
                        DyDexKitDiagnostics.recordInfraEvent(
                            event = "hide_hook_install_failed",
                            feature = FEATURE_NAME,
                            detail = "source=$sourceTag role=client_check target=[$desc] err=${err.javaClass.simpleName}"
                        )
                    }.isSuccess
                    if (hooked) {
                        installedAny = true
                        newlyInstalledTargets.add(desc)
                        WxLog.d(TAG, "已安装 ClientCheckHook 净化 Hook：$desc")
                    }
                }

                ModuleHidePolicy.isWcProbePackageAddedSignature(method) -> {
                    val hooked = runCatching {
                        XposedBridge.hookMethod(
                            method,
                            object : XC_MethodHook() {
                                /**
                                 * 在 `PACKAGE_ADDED` 等包变更广播上报前拦截命中隐藏清单的包并返回空字节数组。
                                 *
                                 * @param param Xposed 方法回调参数，首参为广播 `Intent`。
                                 */
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    if (!ModuleSettings.moduleHideEnabled) return
                                    runCatching {
                                        val intent = param.args.firstOrNull() as? Intent ?: return
                                        val hidden = ModuleHidePolicy.isHiddenIntentTarget(
                                            schemeSpecificPart = intent.data?.schemeSpecificPart,
                                            intentPackage = intent.`package`,
                                            componentPackage = intent.component?.packageName
                                        )
                                        if (hidden) {
                                            param.result = ByteArray(0)
                                        }
                                    }
                                }
                            }
                        )
                    }.onFailure { err ->
                        hookedMethodKeys.remove(hookKey)
                        WxLog.e(TAG, "安装 PACKAGE_ADDED 广播拦截 Hook 失败：$desc", err)
                        DyDexKitDiagnostics.recordInfraEvent(
                            event = "hide_hook_install_failed",
                            feature = FEATURE_NAME,
                            detail = "source=$sourceTag role=package_added target=[$desc] err=${err.javaClass.simpleName}"
                        )
                    }.isSuccess
                    if (hooked) {
                        installedAny = true
                        newlyInstalledTargets.add(desc)
                        WxLog.d(TAG, "已安装 PACKAGE_ADDED 广播拦截 Hook：$desc")
                    }
                }

                else -> {
                    hookedMethodKeys.remove(hookKey)
                }
            }
        }
        if (installedAny && markNativeInstalled) {
            wcProbeInstalledLoaders.add(loaderId)
        }
        if (newlyInstalledTargets.isNotEmpty()) {
            DyDexKitDiagnostics.recordInfraEvent(
                event = "hide_hooks_installed",
                feature = FEATURE_NAME,
                detail = "source=$sourceTag count=${newlyInstalledTargets.size} targets=${newlyInstalledTargets.joinToString("; ")}"
            )
        }
    }

    /**
     * 安装 `com.tencent.mm.normsg` 回调方法隐藏 Hook。
     *
     * Hook 点说明：
     * - 目标类：DexKit 定位的 `com.tencent.mm.normsg.*` 回调类（8.0.80 为 `c$q#c15`、`c$q#c29`、`c$q#c30`）。
     * - 定位依据：`"[|]"` 拆分 Expt 包名列表锚点与 `(Context, String)->String` / `()->List` 结构特征。
     * - Hook 目的：剔除待检测包清单与异步采集栈中的隐藏特征；对隐藏包名的应用标签查询直接返回空串（与 `e->Fj` 异常分支一致）。
     * - 失败降级：逐方法独立 `runCatching` 隔离，失败时回滚去重键并记录诊断事件。
     *
     * @param methods 解析得到的目标方法列表。
     * @param classLoader 当前宿主 ClassLoader。
     */
    private fun installNormsgCallbackHooks(methods: List<Method>, classLoader: ClassLoader) {
        if (methods.isEmpty()) return
        val loaderId = System.identityHashCode(classLoader)
        var installedAny = false
        val newlyInstalledTargets = ArrayList<String>(methods.size)
        val sourceTag = DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS.id
        for (method in methods) {
            val hookKey = "normsg:$loaderId:${buildMethodIdentityKey(method)}"
            if (!hookedMethodKeys.add(hookKey)) {
                installedAny = true
                continue
            }

            val desc = DyDexKitDiagnostics.describeMethod(method)
            when {
                ModuleHidePolicy.isNormsgListCallbackSignature(method) -> {
                    val hooked = runCatching {
                        XposedBridge.hookMethod(
                            method,
                            object : XC_MethodHook() {
                                /**
                                 * 在 Normsg 包名清单或异步栈列表返回后剔除隐藏包名与模块/框架栈特征。
                                 *
                                 * @param param Xposed 方法回调参数，返回值为字符串列表。
                                 */
                                override fun afterHookedMethod(param: MethodHookParam) {
                                    if (!ModuleSettings.moduleHideEnabled) return
                                    runCatching {
                                        val rawList = param.result as? List<*> ?: return
                                        if (rawList.isEmpty()) return
                                        val filtered = ModuleHidePolicy.filterListCopyOnHit(rawList) { item ->
                                            val text = item as? String ?: return@filterListCopyOnHit false
                                            ModuleHidePolicy.isHiddenPackageName(text) ||
                                                ModuleHidePolicy.containsHiddenMarker(text)
                                        }
                                        if (filtered !== rawList && filtered != null) {
                                            param.result = ArrayList(filtered)
                                        }
                                    }
                                }
                            }
                        )
                    }.onFailure { err ->
                        hookedMethodKeys.remove(hookKey)
                        WxLog.e(TAG, "安装 Normsg List 回调隐藏 Hook 失败：$desc", err)
                        DyDexKitDiagnostics.recordInfraEvent(
                            event = "hide_hook_install_failed",
                            feature = FEATURE_NAME,
                            detail = "source=$sourceTag role=normsg_list target=[$desc] err=${err.javaClass.simpleName}"
                        )
                    }.isSuccess
                    if (hooked) {
                        installedAny = true
                        newlyInstalledTargets.add(desc)
                        WxLog.d(TAG, "已安装 Normsg List 回调隐藏 Hook：$desc")
                    }
                }

                ModuleHidePolicy.isNormsgLabelCallbackSignature(method) -> {
                    val hooked = runCatching {
                        XposedBridge.hookMethod(
                            method,
                            object : XC_MethodHook() {
                                /**
                                 * 在 Normsg 查询应用标签前拦截隐藏包名，返回空字符串以匹配宿主未安装分支语义。
                                 *
                                 * @param param Xposed 方法回调参数，第 2 个参数为目标包名。
                                 */
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    if (!ModuleSettings.moduleHideEnabled) return
                                    val pkg = param.args.getOrNull(1) as? String ?: return
                                    if (ModuleHidePolicy.isHiddenPackageName(pkg)) {
                                        param.result = ""
                                    }
                                }
                            }
                        )
                    }.onFailure { err ->
                        hookedMethodKeys.remove(hookKey)
                        WxLog.e(TAG, "安装 Normsg 应用标签隐藏 Hook 失败：$desc", err)
                        DyDexKitDiagnostics.recordInfraEvent(
                            event = "hide_hook_install_failed",
                            feature = FEATURE_NAME,
                            detail = "source=$sourceTag role=normsg_label target=[$desc] err=${err.javaClass.simpleName}"
                        )
                    }.isSuccess
                    if (hooked) {
                        installedAny = true
                        newlyInstalledTargets.add(desc)
                        WxLog.d(TAG, "已安装 Normsg 应用标签隐藏 Hook：$desc")
                    }
                }

                else -> {
                    hookedMethodKeys.remove(hookKey)
                }
            }
        }
        if (installedAny) {
            normsgInstalledLoaders.add(loaderId)
        }
        if (newlyInstalledTargets.isNotEmpty()) {
            DyDexKitDiagnostics.recordInfraEvent(
                event = "hide_hooks_installed",
                feature = FEATURE_NAME,
                detail = "source=$sourceTag count=${newlyInstalledTargets.size} targets=${newlyInstalledTargets.joinToString("; ")}"
            )
        }
    }

    /**
     * 解析 `TinkerCrashProtect` 中检测 Xposed/FrameworkBridge 栈的方法。
     *
     * 优先命中缓存并校验加载器可见性与 `(StackTraceElement[]) -> boolean` 签名；
     * 若缓存条目全部失效，记录 `signature_invalid` 并在允许扫描时失效陈旧键以触发重扫。
     *
     * @param classLoader 微信宿主 ClassLoader。
     * @param allowDexKitScan 是否允许在缓存未命中时触发 DexKit 扫描。
     * @return 解析到的目标方法列表。
     */
    internal fun resolveTinkerProtectMethods(
        classLoader: ClassLoader,
        allowDexKitScan: Boolean
    ): List<Method> {
        val key = DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS
        val rawCached = DyDexKitManager.readCachedMethods(
            key = key,
            classLoader = classLoader
        ).orEmpty()
        val cached = rawCached.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidTinkerProtectMethod(it)
        }
        if (cached.isNotEmpty()) {
            return cached
        }
        if (rawCached.isNotEmpty()) {
            DyDexKitDiagnostics.recordKeyEvent(
                key = key,
                event = "signature_invalid",
                source = "cache",
                detail = "raw=${rawCached.size} usable=0"
            )
            if (allowDexKitScan && !isMainThread()) {
                DyDexKitManager.invalidateKey(key, reason = "hide_tinker_cache_unusable")
            }
        }
        if (!allowDexKitScan || !DyDexKitManager.isInitialized() || isMainThread()) {
            return emptyList()
        }

        return DyDexKitManager.getOrFindMethods(
            key = key,
            classLoader = classLoader,
            progressText = key.progressText
        ) { session ->
            findTinkerProtectMethods(session, classLoader)
        }.filter {
            isUsableMethod(it, classLoader) && ModuleHidePolicy.isValidTinkerProtectMethod(it)
        }
    }

    /**
     * 通过 [RustDexSession] 执行 `TinkerCrashProtect` 栈检测方法内置定位规则并校验签名与加载器。
     *
     * 8.0.80 (3220) Smali 核验：`Lcom/tencent/mm/app/j3;->a([Ljava/lang/StackTraceElement;)Z`。
     *
     * @param session 当前原生 Rust 扫描会话。
     * @param classLoader 宿主 ClassLoader。
     * @return 命中的方法列表。
     */
    internal fun findTinkerProtectMethods(
        session: RustDexSession,
        classLoader: ClassLoader
    ): List<Method> {
        val candidates = runCatching {
            session.resolveMethods(
                key = DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS,
                classLoader = classLoader
            )
        }.getOrElse {
            WxLog.e(TAG, "DexKit 定位 TinkerCrashProtect 栈检测方法失败", it)
            emptyList()
        }

        val resolved = LinkedHashMap<String, Method>()
        for (method in candidates) {
            if (!ModuleHidePolicy.isValidTinkerProtectMethod(method)) continue
            if (!isUsableMethod(method, classLoader)) continue
            val sigKey = buildMethodIdentityKey(method)
            if (resolved.putIfAbsent(sigKey, method) == null) {
                WxLog.d(
                    TAG,
                    "DexKit 定位 TinkerCrashProtect 栈检测方法：${DyDexKitDiagnostics.describeMethod(method)}"
                )
            }
        }
        return resolved.values.toList()
    }

    /**
     * 安装 `TinkerCrashProtect` 栈检测屏蔽 Hook，使其始终返回 `false`。
     *
     * Hook 点说明：
     * - 目标类：DexKit 定位的 `com.tencent.mm.app.*` 栈检测类（8.0.80 为 `com.tencent.mm.app.j3#a`）。
     * - 定位依据：`(StackTraceElement[]) -> boolean` 签名 + `"de.robv.android.xposed.XposedBridge"` /
     *   `"com.zte.heartyservice.SCC.FrameworkBridge"` 常量特征。
     * - Hook 目的：阻止 `TinkerCrashProtect` 与 `nw1/x$$d`（返回 `-26`）基于调用栈识别 Xposed/FrameworkBridge。
     * - 失败降级：逐方法 `runCatching` 隔离，失败时回滚去重键并记录诊断事件，保持宿主原行为。
     *
     * @param methods 解析得到的目标方法列表。
     * @param classLoader 当前宿主 ClassLoader。
     */
    private fun installTinkerProtectHooks(methods: List<Method>, classLoader: ClassLoader) {
        if (methods.isEmpty()) return
        val loaderId = System.identityHashCode(classLoader)
        var installedAny = false
        val newlyInstalledTargets = ArrayList<String>(methods.size)
        val sourceTag = DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS.id
        for (method in methods) {
            val hookKey = "tinker:$loaderId:${buildMethodIdentityKey(method)}"
            if (!hookedMethodKeys.add(hookKey)) {
                installedAny = true
                continue
            }
            val desc = DyDexKitDiagnostics.describeMethod(method)
            val hooked = runCatching {
                XposedBridge.hookMethod(
                    method,
                    object : XC_MethodHook() {
                        /**
                         * 拦截 `TinkerCrashProtect` 调用栈 Xposed 判定并直接返回 `false`。
                         *
                         * @param param Xposed 方法回调参数。
                         */
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!ModuleSettings.moduleHideEnabled) return
                            param.result = false
                        }
                    }
                )
            }.onFailure { err ->
                hookedMethodKeys.remove(hookKey)
                WxLog.e(TAG, "安装 TinkerCrashProtect 隐藏 Hook 失败：$desc", err)
                DyDexKitDiagnostics.recordInfraEvent(
                    event = "hide_hook_install_failed",
                    feature = FEATURE_NAME,
                    detail = "source=$sourceTag role=tinker_protect target=[$desc] err=${err.javaClass.simpleName}"
                )
            }.isSuccess
            if (hooked) {
                installedAny = true
                newlyInstalledTargets.add(desc)
                WxLog.d(TAG, "已安装 TinkerCrashProtect 隐藏 Hook：$desc")
            }
        }
        if (installedAny) {
            tinkerInstalledLoaders.add(loaderId)
        }
        if (newlyInstalledTargets.isNotEmpty()) {
            DyDexKitDiagnostics.recordInfraEvent(
                event = "hide_hooks_installed",
                feature = FEATURE_NAME,
                detail = "source=$sourceTag count=${newlyInstalledTargets.size} targets=${newlyInstalledTargets.joinToString("; ")}"
            )
        }
    }

    /**
     * 校验缓存或扫描得到的方法在当前宿主 ClassLoader 中仍然有效。
     *
     * 在微信 Tinker 热补丁启用的 `DelegateLastClassLoader` 环境下，未受补丁影响的
     * `com.tencent.mm.normsg.*` / `com.tencent.mm.app.*` 类仍由宿主基础 `PathClassLoader`
     * 加载，且往往不是 `classLoader.parent`。因此统一通过 `Class.forName(..., false, classLoader)`
     * 验证运行时可见的类对象与 `method.declaringClass` 完全一致。
     *
     * @param method 待校验方法。
     * @param classLoader 当前宿主 ClassLoader。
     * @return 类对象与当前宿主加载器解析结果一致时返回 true。
     */
    internal fun isUsableMethod(method: Method, classLoader: ClassLoader): Boolean {
        return runCatching {
            Class.forName(method.declaringClass.name, false, classLoader) === method.declaringClass
        }.getOrDefault(false)
    }

    /**
     * 判断当前线程是否为 Android 主线程，避免任何误调用在主线程触发 DexKit 扫描或失效重扫。
     *
     * @return 当前线程为主线程返回 `true`；非主线程或 JVM 单测环境返回 `false`。
     */
    private fun isMainThread(): Boolean {
        return runCatching {
            val mainLooper = Looper.getMainLooper()
            mainLooper != null && mainLooper.thread === Thread.currentThread()
        }.getOrDefault(false)
    }

    /**
     * 构造包含参数列表的方法唯一识别键，防止同类中重载方法被去重误合并。
     *
     * @param method 目标方法。
     * @return `类名#方法名(参数类型...)` 形式的稳定标识。
     */
    private fun buildMethodIdentityKey(method: Method): String {
        val params = method.parameterTypes.joinToString(",") { it.name }
        return "${method.declaringClass.name}#${method.name}($params)"
    }

    /**
     * 批量 Hook 指定类的所有同名方法重载，忽略个别签名缺失。
     *
     * @param clazz 目标类。
     * @param methodName 方法名。
     * @param callback Xposed 回调。
     * @return 成功 Hook 的方法数量；失败返回 `0`。
     */
    private fun hookAllByName(clazz: Class<*>, methodName: String, callback: XC_MethodHook): Int {
        return runCatching {
            XposedBridge.hookAllMethods(clazz, methodName, callback).size
        }.onFailure {
            WxLog.d(TAG, "Hook ${clazz.name}#$methodName 跳过: ${it.message}")
        }.getOrDefault(0)
    }

    /**
     * 按精确参数类型 Hook 指定类的单个方法，异常时仅记录调试日志并安全降级。
     *
     * @param clazz 目标类。
     * @param methodName 方法名。
     * @param parameterType 唯一参数类型。
     * @param callback Xposed 回调。
     */
    private fun hookExactMethod(
        clazz: Class<*>,
        methodName: String,
        parameterType: Class<*>,
        callback: XC_MethodHook
    ) {
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, methodName, parameterType, callback)
        }.onFailure {
            WxLog.d(TAG, "Hook ${clazz.name}#$methodName(${parameterType.simpleName}) 跳过: ${it.message}")
        }
    }
}
