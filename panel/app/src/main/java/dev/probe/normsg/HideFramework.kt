package dev.probe.normsg

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.VersionedPackage
import android.os.Build
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.io.PrintStream
import java.io.PrintWriter
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 微信宿主模块隐藏 Hook（框架层部分，移植自 WxHelper 4.0/4.1 HideFramework）。
 *
 * 覆盖 PackageManager（含 checkSignatures / VersionedPackage / Intent 解析）、ActivityManager、
 * 调用栈与异常打印、ClassLoader/DexPathList 文本净化与 ClassLoader.loadClass 拦截。
 * WCProbe / normsg / Tinker 的规则定位仍由本模块既有 NativeProbeGuard 与 ProbeHook 负责。
 */
internal object HideFramework {

    private const val TAG = "NormsgProbe"
    private const val BASE_DEX_CLASSLOADER_CLASS = "dalvik.system.BaseDexClassLoader"
    private const val DEX_PATH_LIST_CLASS = "dalvik.system.DexPathList"
    private const val DEX_PATH_ELEMENT_CLASS = "dalvik.system.DexPathList\$Element"
    private const val MAX_CLASSLOADER_PARENT_DEPTH = 5

    private val frameworkInstalled = AtomicBoolean(false)
    private val frameworkHideReady = AtomicBoolean(false)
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
     * 安装框架层模块隐藏。coexist 模式只隐藏自身并跳过栈/文本 hook（由 HidePolicy.coexistMode 控制）。
     */
    fun install(classLoader: ClassLoader) {
        if (!frameworkInstalled.compareAndSet(false, true)) return
        val coexist = HidePolicy.coexistMode
        val context = currentApplication()
        val pmReady = runCatching { installPackageManagerHooks(context) }.getOrDefault(false)
        runCatching { installActivityManagerHooks() }
        val stackReady = if (coexist) true else runCatching { installStackTraceHooks() }.getOrDefault(false)
        runCatching { installClassLoaderToStringHooks() }
        val classReady = runCatching { installClassLoadingHooks(classLoader) }.getOrDefault(false)
        val allReady = pmReady && stackReady && classReady
        frameworkHideReady.set(allReady)
        Log.i(TAG, "hide framework pm=$pmReady stack=${if (coexist) "skip" else stackReady} cls=$classReady coexist=$coexist classLoader=${classLoader.javaClass.simpleName}")
    }

    private fun currentApplication(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        at.getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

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
    private fun installPackageManagerHooks(context: Context?): Boolean {
        val pmClass = runCatching {
            context?.packageManager?.javaClass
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
                if (!true || isBypassed()) return
                runCatching {
                    val rawList = param.result as? List<*> ?: return
                    val filtered = HidePolicy.filterListCopyOnHit(rawList) { item ->
                        HidePolicy.isHiddenPackageName(extractPackageNameFromPmItem(item))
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
                if (!HidePolicy.isHiddenPackageName(pkgArg)) return
                if (!true || isBypassed()) return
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
                if (pkgArg == null || !HidePolicy.isHiddenPackageName(pkgArg)) return
                if (!true || isBypassed()) return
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
                if (!HidePolicy.isHiddenCheckSignaturesArgs(firstPkg, secondPkg)) return
                if (!true || isBypassed()) return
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
                if (targetPkg == null || !HidePolicy.isHiddenPackageName(targetPkg)) return
                if (!true || isBypassed()) return
                param.result = emptyList<ResolveInfo>()
            }

            /**
             * 在隐式 Intent（如 `ACTION_MAIN` / `CATEGORY_LAUNCHER`）组件查询返回后，
             * 二次过滤结果列表中的隐藏包 `ResolveInfo`，补齐无显式包名时的漏网查询。
             *
             * @param param Xposed 方法回调参数，返回值为 `List<ResolveInfo>`。
             */
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!true || isBypassed()) return
                runCatching {
                    val rawList = param.result as? List<*> ?: return
                    val filtered = HidePolicy.filterListCopyOnHit(rawList) { item ->
                        HidePolicy.isHiddenPackageName(extractPackageNameFromPmItem(item))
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
                if (pkgArg == null || !HidePolicy.isHiddenPackageName(pkgArg)) return
                if (!true || isBypassed()) return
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
                    if (!true || isBypassed()) return
                    runCatching {
                        val raw = param.result as? Array<*> ?: return
                        val filtered = raw.filterIsInstance<String>()
                            .filterNot { HidePolicy.isHiddenPackageName(it) }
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
                    if (!true || isBypassed()) return
                    runCatching {
                        val rawList = param.result as? List<*> ?: return
                        val filtered = HidePolicy.filterListCopyOnHit(rawList) { item ->
                            val info = item as? ActivityManager.RunningAppProcessInfo ?: return@filterListCopyOnHit false
                            HidePolicy.isHiddenPackageName(info.processName) ||
                                info.pkgList?.any { HidePolicy.isHiddenPackageName(it) } == true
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
                    if (!true || isBypassed()) return
                    runCatching {
                        val rawList = param.result as? List<*> ?: return
                        val filtered = HidePolicy.filterListCopyOnHit(rawList) { item ->
                            val info = item as? ActivityManager.RunningServiceInfo ?: return@filterListCopyOnHit false
                            val pkg = info.service?.packageName ?: info.process
                            HidePolicy.isHiddenPackageName(pkg)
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
                if (!true || isBypassed()) return
                if (stackFilterReentry.get() == true) return
                stackFilterReentry.set(true)
                try {
                    @Suppress("UNCHECKED_CAST")
                    val raw = param.result as? Array<StackTraceElement> ?: return
                    val filtered = HidePolicy.filterStackTraceElements(raw)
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
                    if (!true || isBypassed()) return
                    val raw = param.result as? String ?: return
                    val sanitized = HidePolicy.sanitizeStackTraceString(raw)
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
                if (!true || isBypassed()) return
                if (printStackTraceReentry.get() == true) return
                val writer = param.args.firstOrNull() as? PrintWriter ?: return
                printStackTraceReentry.set(true)
                try {
                    val wrapped = HidePolicy.wrapPrintWriter(writer)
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
                if (!true || isBypassed()) return
                if (printStackTraceReentry.get() == true) return
                val stream = param.args.firstOrNull() as? PrintStream ?: return
                printStackTraceReentry.set(true)
                try {
                    val wrapped = HidePolicy.wrapPrintStream(stream)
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
                    if (!true || isBypassed()) return
                    if (stackFilterReentry.get() == true) return
                    stackFilterReentry.set(true)
                    try {
                        @Suppress("UNCHECKED_CAST")
                        val rawMap = param.result as? Map<Thread, Array<StackTraceElement>> ?: return
                        var modified = false
                        val copy = HashMap<Thread, Array<StackTraceElement>>(rawMap.size)
                        for ((thread, frames) in rawMap) {
                            val filtered = HidePolicy.filterStackTraceElements(frames) ?: frames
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
                if (!true || isBypassed()) return
                val raw = param.result as? String ?: return
                val sanitized = HidePolicy.sanitizeClassLoaderString(raw)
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
                if (!true || isBypassed()) return
                val raw = param.result as? String ?: return
                val sanitized = HidePolicy.sanitizeDexPathElementString(raw)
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
            Log.d(TAG, "未找到 $BASE_DEX_CLASSLOADER_CLASS，跳过 toString 隐藏: ${it.message}")
        }

        runCatching {
            Class.forName(DEX_PATH_LIST_CLASS)
        }.onSuccess { clazz ->
            hookAllByName(clazz, "toString", classLoaderToStringHook)
        }.onFailure {
            Log.d(TAG, "未找到 $DEX_PATH_LIST_CLASS，跳过 toString 隐藏: ${it.message}")
        }

        runCatching {
            Class.forName(DEX_PATH_ELEMENT_CLASS)
        }.onSuccess { clazz ->
            hookAllByName(clazz, "toString", elementToStringHook)
        }.onFailure {
            Log.d(TAG, "未找到 $DEX_PATH_ELEMENT_CLASS，跳过 toString 隐藏: ${it.message}")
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
        // 显式触发 HidePolicy <clinit> 并预热类加载判定路径，防止首次进入 Class.forName /
        // ClassLoader.loadClass 回调时因延迟加载 HidePolicy 引发重入递归或 ClassCircularityError。
        HidePolicy.isHiddenClassName("dev.probe.normsg.Prewarm")
        HidePolicy.isHiddenClassName("[Ldev/probe/normsg/Prewarm;")
        HidePolicy.isClassLoadCallerTrusted(emptyArray())

        val classLoaderLoadClassHook = object : XC_MethodHook() {
            /**
             * 在 `ClassLoader.loadClass` 执行前拦截宿主类加载器对隐藏类名的探测。
             *
             * 性能契约：冷启动与运行期 `ClassLoader.loadClass` 调用量高达数万次，因此前置执行已预热且零分配的
             * [HidePolicy.isHiddenClassName] 判定；99.99% 正常宿主类直接短路返回，避免每次类加载都访问
             * `ThreadLocal` 与 `PrefsManager` 同步时钟检查。
             *
             * @param param Xposed 方法回调参数，兼容 `(String)`、`(String, boolean)` 及 `(Module, String)` 重载。
             */
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (classLoadReentry.get() == true) return
                val args = param.args
                val className = (if (args.isNotEmpty()) args[0] as? String else null)
                    ?: (if (args.size > 1) args[1] as? String else null)
                    ?: return
                classLoadReentry.set(true)
                val hidden = try {
                    HidePolicy.isHiddenClassName(className)
                } catch (t: Throwable) {
                    false
                } finally {
                    classLoadReentry.remove()
                }
                if (!hidden) return
                if (!true || isBypassed()) return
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

        addChain(HideFramework::class.java.classLoader)
        addChain(XposedBridge::class.java.classLoader)
        addChain(runCatching { null }.getOrNull())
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
        val moduleResLoader = runCatching { null }.getOrNull()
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
                !HidePolicy.isClassLoadCallerTrusted(rawStack)
            }
        } finally {
            classLoadReentry.remove()
        }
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
            Log.d(TAG, "Hook ${clazz.name}#$methodName 跳过: ${it.message}")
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
            Log.d(TAG, "Hook ${clazz.name}#$methodName(${parameterType.simpleName}) 跳过: ${it.message}")
        }
    }
}
