package dev.probe.normsg

import android.content.Context
import android.content.Intent
import java.io.PrintStream
import java.io.PrintWriter
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets

/**
 * 模块隐藏纯逻辑过滤策略。
 *
 * 将包名、类加载拦截、调用栈帧、异常栈打印流、ClassLoader/DexPathList 文本、Normsg 异步采样栈及
 * ClientCheckHook 文本过滤拆分为无 Android/Xposed 运行时依赖的纯函数与轻量包装器，
 * 便于在 JVM 单元测试中直接验证边界条件并复用同一套判定规则。
 */
internal object HidePolicy {

    /** coexist 模式（与作者模块共存）：只隐藏本模块自身，避免干扰作者模块。 */
    @Volatile
    var coexistMode: Boolean = false

    /** 本模块包名（跟随构建配置，避免硬编码包名在变体构建时漏判）。 */
    const val SELF_PACKAGE_NAME: String = "dev.probe.normsg"

    private const val MODULE_BASE_PACKAGE_PREFIX = "com.mfxiao.wxhelper."
    private const val MODULE_HIDE_HOOK_CLASS = "com.mfxiao.wxhelper.lsp.hook.hide.ModuleHideHook"
    private const val FALLBACK_CLASSLOADER_NAME = "dalvik.system.PathClassLoader"

    private val hiddenPackageNames: Set<String> = setOf(
        SELF_PACKAGE_NAME,
        "org.lsposed.manager",
        "io.github.lsposed.manager",
        "org.lsposed.corepatch",
        "me.hd.wauxv",
        "io.github.wauxv.v1",
        "io.github.qauxv",
        "top.hookvip.pro",
        "me.weishu.exp",
        "com.topjohnwu.magisk",
        "io.github.vvb2060.magisk",
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "me.bmax.apatch",
        // 我们的扩展（保留超集）
        "org.frknkrc44.hma_oss",
        "com.sukisu.ultra",
        "com.sukisu.nova",
        "have.fun",
        "com.luckyzyx.luckytool",
        "com.suqi8.oshin",
        "com.eta.afb",
        "bin.mt.plus.canary",
        "bin.mt.termex",
        "com.termux",
        "moe.shizuku.privileged.api",
        "rikka.appops"
    )

    /**
     * 调用栈帧隐藏前缀集合。
     *
     * 包含本模块、Xposed/LSPosed 框架、FrameworkBridge 及 LSPlant 动态生成的 `LSPHooker_` 代理类。
     */
    private val hiddenClassPrefixes: List<String> = listOf(
        "$SELF_PACKAGE_NAME.",
        MODULE_BASE_PACKAGE_PREFIX,
        "de.robv.android.xposed.",
        "com.zte.heartyservice.SCC.FrameworkBridge",
        "org.lsposed.",
        "io.github.lsposed.",
        "LSPHooker_",
        "org.luckypray.dexkit.",
        "org.frknkrc44.hma_oss."
    ).distinct()

    /**
     * `Class.forName` / `ClassLoader.loadClass` 拦截前缀集合。
     *
     * 不包含随机后缀的 `LSPHooker_`，避免干扰 LSPlant 在宿主中延迟生成与加载钩子代理类。
     */
    private val hiddenClassLoadPrefixes: List<String> = listOf(
        "de.robv.android.xposed.",
        "org.lsposed.",
        "io.github.lsposed.",
        "com.zte.heartyservice.SCC.FrameworkBridge",
        "$SELF_PACKAGE_NAME.",
        MODULE_BASE_PACKAGE_PREFIX
    ).distinct()

    /**
     * 允许在隐藏开启期间加载隐藏类的可信调用方前缀（仅限模块自身与 Xposed/LSPosed 框架）。
     *
     * 纯 Rust 扫描桥接类位于 `com.mfxiao.wxhelper.lsp.dexkit.` 包下，已由模块自身前缀覆盖；
     * 不将中性的原生库名加入任何拦截清单，以免误伤自身加载。
     */
    private val trustedClassLoadCallerPrefixes: List<String> = listOf(
        "$SELF_PACKAGE_NAME.",
        MODULE_BASE_PACKAGE_PREFIX,
        "de.robv.android.xposed.",
        "org.lsposed.",
        "io.github.lsposed.",
        "LSPHooker_"
    ).distinct()

    private val hiddenTextMarkers: List<String> = listOf(
        SELF_PACKAGE_NAME,
        "wxhelper",
        "de.robv.android.xposed",
        "com.zte.heartyservice.SCC.FrameworkBridge",
        "org.lsposed",
        "io.github.lsposed",
        "lsposed",
        "LSPHooker",
        "com.zte.heartyservice",
        "org.frknkrc44.hma_oss",
        "sukisu",
        "org.luckypray.dexkit"
    )

    /**
     * 判断给定包名是否属于需要向微信宿主隐藏的目标包。
     *
     * @param packageName 待检查的应用包名，可为空。
     * @return 若应向宿主隐藏该包名则返回 true。
     */
    fun isHiddenPackageName(packageName: String?): Boolean {
        val normalized = packageName?.trim().orEmpty()
        if (normalized.isEmpty()) return false
        if (coexistMode) return normalized == SELF_PACKAGE_NAME
        return normalized in hiddenPackageNames
    }

    /**
     * 判断 `PackageManager.checkSignatures(String, String)` 的任一包名参数是否命中隐藏清单。
     *
     * 微信或第三方库可能以 `(com.tencent.mm, <modulePkg>)` 或 `(<modulePkg>, com.tencent.mm)`
     * 两种顺序调用 `checkSignatures`，因此两个参数位均需检查。
     *
     * @param firstPackage 第一个包名参数，可为空。
     * @param secondPackage 第二个包名参数，可为空。
     * @return 任一参数命中隐藏清单时返回 true。
     */
    fun isHiddenCheckSignaturesArgs(firstPackage: String?, secondPackage: String?): Boolean {
        return isHiddenPackageName(firstPackage) || isHiddenPackageName(secondPackage)
    }

    /**
     * 从可能包含多字段包名来源的 Intent 摘要中提取命中的首个隐藏包名。
     *
     * 依次检查 `data.schemeSpecificPart`、`intent.package` 与 `intent.component.packageName`，
     * 覆盖 `PACKAGE_ADDED` / `PACKAGE_REMOVED` / `PACKAGE_REPLACED` 及显式组件广播场景。
     *
     * @param schemeSpecificPart `intent.data?.schemeSpecificPart`，可为空。
     * @param intentPackage `intent.`package``，可为空。
     * @param componentPackage `intent.component?.packageName`，可为空。
     * @return 任一来源命中隐藏清单时返回 true。
     */
    fun isHiddenIntentTarget(
        schemeSpecificPart: String?,
        intentPackage: String?,
        componentPackage: String?
    ): Boolean {
        return isHiddenPackageName(schemeSpecificPart) ||
            isHiddenPackageName(intentPackage) ||
            isHiddenPackageName(componentPackage)
    }

    /**
     * 按复制写时策略过滤任意只读或可变列表，避免在 `Collections.unmodifiableList` / `List.of` 上
     * 调用 `Iterator.remove()` 抛出 `UnsupportedOperationException`。
     *
     * 无命中项时直接返回原列表引用，实现高频路径零分配。
     *
     * @param items 原始列表，可为空。
     * @param shouldRemove 判定单个元素是否需要移除的谓词。
     * @return 若存在需移除元素则返回新建的 `ArrayList`，否则原样返回原列表引用。
     */
    fun <T> filterListCopyOnHit(items: List<T>?, shouldRemove: (T) -> Boolean): List<T>? {
        if (items == null || items.isEmpty()) return items
        var firstHitIndex = -1
        for (i in items.indices) {
            if (shouldRemove(items[i])) {
                firstHitIndex = i
                break
            }
        }
        if (firstHitIndex < 0) return items
        val result = ArrayList<T>(items.size - 1)
        for (i in 0 until firstHitIndex) {
            result.add(items[i])
        }
        for (i in firstHitIndex + 1 until items.size) {
            val item = items[i]
            if (!shouldRemove(item)) {
                result.add(item)
            }
        }
        return result
    }

    /**
     * 判断方法签名是否匹配 `WCProbe` ClientCheckHook 探测签名 `(String, boolean) -> String`。
     *
     * @param method 待校验方法。
     * @return 参数与返回类型精确匹配时返回 true。
     */
    fun isWcProbeClientCheckSignature(method: Method): Boolean {
        val params = method.parameterTypes
        return params.size == 2 &&
            params[0] == String::class.java &&
            params[1] == Boolean::class.javaPrimitiveType &&
            method.returnType == String::class.java
    }

    /**
     * 判断方法签名是否匹配 `WCProbe` 安装广播上报签名 `(Intent) -> byte[]`。
     *
     * @param method 待校验方法。
     * @return 参数与返回类型精确匹配时返回 true。
     */
    fun isWcProbePackageAddedSignature(method: Method): Boolean {
        val params = method.parameterTypes
        return params.size == 1 &&
            params[0] == Intent::class.java &&
            method.returnType == ByteArray::class.java
    }

    /**
     * 判断方法是否为合法的 `WCProbe` Native 探测目标（`com.tencent.mm.normsg.*` 下的静态/实例 `native` 方法
     * 且匹配 ClientCheckHook 或 PACKAGE_ADDED 签名）。
     *
     * @param method 待校验方法。
     * @param normsgPackagePrefix Normsg 包名前缀。
     * @return 校验通过返回 true。
     */
    fun isValidWcProbeNativeMethod(method: Method, normsgPackagePrefix: String): Boolean {
        if (!Modifier.isNative(method.modifiers)) return false
        if (!method.declaringClass.name.startsWith(normsgPackagePrefix)) return false
        return isWcProbeClientCheckSignature(method) || isWcProbePackageAddedSignature(method)
    }

    /**
     * 判断方法签名是否匹配 Normsg 列表/栈回调 `() -> List`。
     *
     * @param method 待校验方法。
     * @return 参数与返回类型匹配时返回 true。
     */
    fun isNormsgListCallbackSignature(method: Method): Boolean {
        return method.parameterTypes.isEmpty() && List::class.java.isAssignableFrom(method.returnType)
    }

    /**
     * 判断方法签名是否匹配 Normsg 应用标签查询回调 `(Context, String) -> String`。
     *
     * @param method 待校验方法。
     * @return 参数与返回类型匹配时返回 true。
     */
    fun isNormsgLabelCallbackSignature(method: Method): Boolean {
        val params = method.parameterTypes
        return params.size == 2 &&
            params[0] == Context::class.java &&
            params[1] == String::class.java &&
            method.returnType == String::class.java
    }

    /**
     * 判断方法是否为合法的 Normsg 回调目标。
     *
     * @param method 待校验方法。
     * @param normsgPackagePrefix Normsg 包名前缀。
     * @return 校验通过返回 true。
     */
    fun isValidNormsgCallbackMethod(method: Method, normsgPackagePrefix: String): Boolean {
        if (!method.declaringClass.name.startsWith(normsgPackagePrefix)) return false
        return isNormsgListCallbackSignature(method) || isNormsgLabelCallbackSignature(method)
    }

    /**
     * 判断方法是否为合法的 `TinkerCrashProtect` 调用栈检测方法 `(StackTraceElement[]) -> boolean`。
     *
     * @param method 待校验方法。
     * @return 参数与返回类型匹配时返回 true。
     */
    fun isValidTinkerProtectMethod(method: Method): Boolean {
        val params = method.parameterTypes
        return method.returnType == Boolean::class.javaPrimitiveType &&
            params.size == 1 &&
            params[0] == Array<StackTraceElement>::class.java
    }

    /**
     * 判断调用栈类名是否属于本模块或 Xposed/LSPosed 框架。
     *
     * @param className StackTraceElement 中的类名，可为空。
     * @return 命中隐藏前缀时返回 true。
     */
    fun isHiddenStackClassName(className: String?): Boolean {
        val normalized = className?.trim().orEmpty()
        if (normalized.isEmpty()) return false
        if (coexistMode) return normalized.startsWith("$SELF_PACKAGE_NAME.")
        return hiddenClassPrefixes.any { prefix ->
            normalized.startsWith(prefix, ignoreCase = false)
        }
    }

    /**
     * 过滤 Java StackTraceElement 数组中的本模块与框架栈帧。
     *
     * 当原始数组不包含任何需隐藏栈帧时直接返回原数组，避免在高频路径产生无谓拷贝。
     *
     * @param elements 原始调用栈数组。
     * @return 移除隐藏栈帧后的数组；若全部被过滤则返回空数组。
     */
    fun filterStackTraceElements(elements: Array<StackTraceElement>?): Array<StackTraceElement>? {
        if (elements == null || elements.isEmpty()) return elements
        var hasHidden = false
        for (element in elements) {
            if (isHiddenStackClassName(element.className)) {
                hasHidden = true
                break
            }
        }
        if (!hasHidden) return elements
        return elements.filterNot { isHiddenStackClassName(it.className) }.toTypedArray()
    }

    /**
     * 过滤 Normsg 异步采集栈（`c$q.c30()`）返回的 `ClassName.MethodName` 列表。
     *
     * @param entries 宿主采集到的调用栈字符串列表，可为空。
     * @return 剔除本模块与框架特征后的新列表；若无命中则返回原列表。
     */
    fun filterNormsgStackEntries(entries: List<String>?): List<String>? {
        if (entries == null || entries.isEmpty()) return entries
        val hasHidden = entries.any { containsHiddenMarker(it) }
        if (!hasHidden) return entries
        return entries.filterNot { containsHiddenMarker(it) }
    }

    /**
     * 过滤服务端 Expt（`clicfg_android_check_installed_pkgs` / `c$q.c29()`）下发的待检测包名列表。
     *
     * @param packages 服务端下发的包名清单，可为空。
     * @return 剔除需隐藏包名后的列表。
     */
    fun filterInstalledCheckPackages(packages: List<String>?): List<String>? {
        if (packages == null || packages.isEmpty()) return packages
        val hasHidden = packages.any { isHiddenPackageName(it) }
        if (!hasHidden) return packages
        return packages.filterNot { isHiddenPackageName(it) }
    }

    /**
     * 净化 `ClientCheckHook`（`WCProbe$Info.o` / `c$p.ac`）返回的逗号或换行分隔探测结果。
     *
     * 仅移除包含本模块或框架特征的片段，尽量保留宿主原有返回结构，避免因格式突变引起服务端异常告警。
     *
     * @param raw Native 探测返回的原始字符串。
     * @param separator 分隔符（默认 `","`）。
     * @return 过滤后的结果字符串；输入为空时原样返回。
     */
    fun sanitizeClientCheckOutput(raw: String?, separator: String = ","): String? {
        if (raw.isNullOrEmpty()) return raw
        if (!containsHiddenMarker(raw)) return raw

        val delim = separator.ifEmpty { "," }
        val lines = raw.split('\n')
        val sanitizedLines = ArrayList<String>(lines.size)
        for (line in lines) {
            if (line.isEmpty()) continue
            val tokens = line.split(delim)
            val keptTokens = tokens.filterNot { token ->
                token.isNotBlank() && containsHiddenMarker(token)
            }
            if (keptTokens.isNotEmpty()) {
                sanitizedLines.add(keptTokens.joinToString(delim))
            }
        }
        return sanitizedLines.joinToString("\n")
    }

    /**
     * 判断请求加载的类名是否属于应向宿主隐藏的模块或 Xposed/LSPosed 类。
     *
     * 为避免在 `Class.forName` / `ClassLoader.loadClass` 高频路径产生堆分配，对普通点分类名走零分配快速前缀匹配，
     * 仅在出现数组 `[` 或内部斜杠 `/` 描述符时才执行归一化处理。
     *
     * @param className 待加载的类名或 JVM 数组/内部描述符，可为空。
     * @return 命中需拦截的类前缀时返回 true。
     */
    fun isHiddenClassName(className: String?): Boolean {
        if (className == null || className.length == 0) return false
        val normalized = if (className[0] == '[' || className.indexOf("/") >= 0) {
            normalizeClassNameForMatch(className)
        } else {
            className
        }
        if (normalized.length == 0) return false
        if (coexistMode) return normalized.startsWith("dev.probe.normsg.")
        for (i in hiddenClassLoadPrefixes.indices) {
            if (normalized.startsWith(hiddenClassLoadPrefixes[i])) {
                return true
            }
        }
        return false
    }

    /**
     * 判断当前 `Class.forName` / `ClassLoader.loadClass` 的直接调用方是否来自本模块或 Xposed/LSPosed 框架。
     *
     * 仅检查紧邻 `Class.forName` / `ClassLoader.loadClass`（及钩子派发桥接栈帧）之下的首个真实业务调用帧，
     * 防止微信在被本模块 Hook 过的宿主方法（如 `LauncherUI.onResume`）内部发起反射探测时因更外层存在
     * `LSPHooker_` 帧而被误放行。
     *
     * @param stackTrace 未经过滤的原始调用栈数组，可为空。
     * @return 确认直接调用方属于本模块、DexKit 或 Xposed/LSPosed 框架时返回 true；其余情况一律返回 false。
     */
    fun isClassLoadCallerTrusted(stackTrace: Array<StackTraceElement>?): Boolean {
        if (stackTrace == null || stackTrace.isEmpty()) return false
        var passedClassLoadBoundary = false
        for (frame in stackTrace) {
            val className = frame.className
            val methodName = frame.methodName
            if (isClassLoadApiFrame(className)) {
                passedClassLoadBoundary = true
                continue
            }
            if (isReflectionPlumbingFrame(className)) {
                continue
            }
            if (!passedClassLoadBoundary) {
                if (isStackCaptureFrame(className) || isHookDispatchPlumbingFrame(className, methodName)) {
                    continue
                }
            }
            return isTrustedCallerClassName(className)
        }
        return false
    }

    /**
     * 净化单个 `dalvik.system.DexPathList$Element.toString()` 字符串。
     *
     * 命中隐藏特征（如 `wxhelper`、`lsposed`、`xposed` 等）时返回空串，未命中时原样返回原引用以避免拷贝。
     *
     * @param raw `DexPathList$Element.toString()` 的原始输出，可为空。
     * @return 净化后的元素字符串；未命中特征时返回原引用。
     */
    fun sanitizeDexPathElementString(raw: String?): String? {
        if (raw.isNullOrEmpty()) return raw
        if (!containsClassLoaderHiddenMarker(raw)) return raw
        return ""
    }

    /**
     * 净化 `BaseDexClassLoader.toString()` 与 `DexPathList.toString()` 输出中的隐藏路径特征。
     *
     * 在保留合法宿主 APK 与系统库路径结构的前提下，剔除 `dexElements` 与
     * `nativeLibraryDirectories` 列表中包含本模块/Xposed/LSPosed 特征的条目，并清理因
     * `DexPathList$Element.toString()` 返回空串而遗留的空白分隔槽位。
     *
     * @param raw 原始 ClassLoader 或 DexPathList 字符串表示，可为空。
     * @return 净化后的字符串；既无隐藏特征也无空槽位时直接返回原引用。
     */
    fun sanitizeClassLoaderString(raw: String?): String? {
        if (raw.isNullOrEmpty()) return raw
        val hasMarker = containsClassLoaderHiddenMarker(raw)
        val hasEmptySlot = hasEmptyBracketListSlots(raw)
        if (!hasMarker && !hasEmptySlot) return raw

        val dexPathListIndex = raw.indexOf("DexPathList[")
        if (dexPathListIndex < 0) {
            return sanitizeCommaSeparatedFallback(raw)
        }

        val sb = StringBuilder(raw.length)
        // 先净化 DexPathList[ 之前的前缀（例如 LSPosed 自定义 ClassLoader 名称）。
        val prefix = raw.substring(0, dexPathListIndex)
        if (prefix.isNotEmpty()) {
            if (containsClassLoaderHiddenMarker(prefix)) {
                val openBracket = prefix.indexOf('[')
                if (openBracket >= 0) {
                    sb.append(FALLBACK_CLASSLOADER_NAME)
                    sb.append(prefix, openBracket, prefix.length)
                } else {
                    sb.append(FALLBACK_CLASSLOADER_NAME)
                    sb.append('[')
                }
            } else {
                sb.append(prefix)
            }
        }

        // 扫描 DexPathList[...] 内部，仅重写顶层元素列表 `[...]` 与 `=[...]` 路径列表，保留嵌套结构。
        val dexListContentStart = dexPathListIndex + "DexPathList[".length
        sb.append("DexPathList[")
        var i = dexListContentStart
        while (i < raw.length) {
            val ch = raw[i]
            val isListStart = ch == '[' && (
                i == dexListContentStart || (i > 0 && raw[i - 1] == '=')
            )
            if (isListStart) {
                val closeIdx = findMatchingClosingBracket(raw, i)
                if (closeIdx > i) {
                    val inner = raw.substring(i + 1, closeIdx)
                    val cleanedItems = splitTopLevelCommaItems(inner)
                        .map { it.trim() }
                        .filter { item ->
                            item.isNotEmpty() && !containsClassLoaderHiddenMarker(item)
                        }
                    sb.append('[')
                    sb.append(cleanedItems.joinToString(", "))
                    sb.append(']')
                    i = closeIdx + 1
                    continue
                }
            }
            sb.append(ch)
            i++
        }

        val result = sb.toString()
        // 兜底处理非标准 ROM 格式，确保输出中不残留隐藏标记。
        return if (containsClassLoaderHiddenMarker(result)) {
            sanitizeCommaSeparatedFallback(result)
        } else {
            result
        }
    }

    /**
     * 过滤多行异常栈文本（如 `Log.getStackTraceString` 或多行异常消息）中的本模块与框架栈帧行。
     *
     * @param stackText 原始异常栈字符串，可为空。
     * @return 移除隐藏特征行后的异常栈文本；无命中时原样返回原引用。
     */
    fun sanitizeStackTraceString(stackText: String?): String? {
        if (stackText.isNullOrEmpty() || !isHiddenStackTraceLine(stackText)) return stackText
        return stackText.split('\n')
            .filterNot { line -> isHiddenStackTraceLine(line) }
            .joinToString("\n")
    }

    /**
     * 判断单行异常栈输出是否包含需隐藏的模块或 Xposed/LSPosed 特征。
     *
     * @param line 单行异常栈文本，可为空。
     * @return 命中隐藏标记或独立 `xposed` 关键词时返回 true。
     */
    fun isHiddenStackTraceLine(line: String?): Boolean {
        return containsClassLoaderHiddenMarker(line)
    }

    /**
     * 使用过滤包装器包装 `PrintWriter`，拦截 `Throwable.printStackTrace(PrintWriter)` 中的隐藏栈帧。
     *
     * 包装操作具有幂等性，已包装实例直接返回，避免嵌套 `printStackTrace` 调用产生重复包装。
     *
     * @param delegate 宿主传入的原始 `PrintWriter`。
     * @return 具备栈帧过滤能力的 `PrintWriter`。
     */
    fun wrapPrintWriter(delegate: PrintWriter): PrintWriter {
        if (delegate is FilteringPrintWriter) return delegate
        return FilteringPrintWriter(delegate)
    }

    /**
     * 使用过滤包装器包装 `PrintStream`，拦截 `Throwable.printStackTrace(PrintStream)` 中的隐藏栈帧。
     *
     * 包装操作具有幂等性，已包装实例直接返回，避免嵌套 `printStackTrace` 调用产生重复包装。
     *
     * @param delegate 宿主传入的原始 `PrintStream`。
     * @return 具备栈帧过滤能力的 `PrintStream`。
     */
    fun wrapPrintStream(delegate: PrintStream): PrintStream {
        if (delegate is FilteringPrintStream) return delegate
        return FilteringPrintStream(delegate)
    }

    /**
     * 判断文本是否包含本模块或 Xposed/LSPosed 框架特征标记。
     *
     * @param text 待检查文本，可为空。
     * @return 命中任一特征标记返回 true。
     */
    fun containsHiddenMarker(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (coexistMode) return text.contains(SELF_PACKAGE_NAME, ignoreCase = true)
        for (i in hiddenTextMarkers.indices) {
            if (text.contains(hiddenTextMarkers[i], ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    /**
     * 判断 ClassLoader、路径或异常栈文本是否包含需隐藏的特征（含独立 `xposed` 关键词）。
     *
     * 匹配 `xposed` 时显式排除 `exposed` 英文单词（前一位为 `e`/`E`），避免误伤合法业务名称。
     *
     * @param text 待检查文本，可为空。
     * @return 命中任意隐藏标记返回 true。
     */
    fun containsClassLoaderHiddenMarker(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (coexistMode) return containsHiddenMarker(text)
        return containsHiddenMarker(text) || containsStandaloneXposedKeyword(text)
    }

    /**
     * 将可能带有 JVM 数组前缀 `[`、对象描述符 `L...;` 或斜杠分隔符 `/` 的类名归一化为标准点分类名。
     *
     * @param raw 原始类名字符串。
     * @return 归一化后的点分类名；输入非法时返回空串。
     */
    private fun normalizeClassNameForMatch(raw: String): String {
        var start = 0
        while (start < raw.length && raw[start] == '[') {
            start++
        }
        var end = raw.length
        if (start < end && raw[start] == 'L' && raw[end - 1] == ';') {
            start++
            end--
        }
        if (start >= end) return ""
        val sliced = raw.substring(start, end)
        return if (sliced.indexOf("/") >= 0) sliced.replace("/", ".") else sliced
    }

    /**
     * 判断文本是否包含非 `exposed` 形态的 `xposed` 关键词（忽略大小写）。
     *
     * @param text 待检查非空文本。
     * @return 存在独立 `xposed` 命中时返回 true。
     */
    private fun containsStandaloneXposedKeyword(text: String): Boolean {
        var searchFrom = 0
        while (searchFrom < text.length) {
            val idx = text.indexOf("xposed", startIndex = searchFrom, ignoreCase = true)
            if (idx < 0) return false
            val prev = if (idx > 0) text[idx - 1] else '\u0000'
            if (prev != 'e' && prev != 'E') {
                return true
            }
            searchFrom = idx + 6
        }
        return false
    }

    /**
     * 判断字符串是否包含因 `DexPathList$Element.toString()` 置空产生的空白列表槽位。
     *
     * @param text 待检测文本。
     * @return 包含 `, ,`、`[, ` 或 `, ]` 时返回 true。
     */
    private fun hasEmptyBracketListSlots(text: String): Boolean {
        return text.contains(", ,") || text.contains("[, ") || text.contains(", ]")
    }

    /**
     * 查找与指定位置 `[` 匹配的闭合 `]` 下标，忽略双引号内部字符并统计嵌套方括号深度。
     *
     * @param text 待扫描文本。
     * @param openIndex 起始 `[` 的下标。
     * @return 匹配的 `]` 下标；括号不配对时返回 -1。
     */
    private fun findMatchingClosingBracket(text: String, openIndex: Int): Int {
        var depth = 0
        var inQuote = false
        for (i in openIndex until text.length) {
            val ch = text[i]
            if (ch == '"' && (i == 0 || text[i - 1] != '\\')) {
                inQuote = !inQuote
                continue
            }
            if (inQuote) continue
            if (ch == '[') {
                depth++
            } else if (ch == ']') {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    /**
     * 按顶层逗号拆分括号内部列表文本，跳过双引号与嵌套方括号内部的逗号。
     *
     * @param content 括号内部的原始列表内容。
     * @return 拆分后的列表条目集合。
     */
    private fun splitTopLevelCommaItems(content: String): List<String> {
        if (content.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        var start = 0
        var depth = 0
        var inQuote = false
        for (i in content.indices) {
            val ch = content[i]
            if (ch == '"' && (i == 0 || content[i - 1] != '\\')) {
                inQuote = !inQuote
                continue
            }
            if (inQuote) continue
            when (ch) {
                '[' -> depth++
                ']' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    result.add(content.substring(start, i))
                    start = i + 1
                }
            }
        }
        result.add(content.substring(start))
        return result
    }

    /**
     * 对非标准 `DexPathList[...]` 格式的文本执行逗号级兜底净化。
     *
     * @param raw 含隐藏标记的文本。
     * @return 剔除命中隐藏标记片段后的文本；若整段命中则返回空串。
     */
    private fun sanitizeCommaSeparatedFallback(raw: String): String {
        if (raw.indexOf(',') < 0) {
            return if (containsClassLoaderHiddenMarker(raw)) "" else raw
        }
        return raw.split(',')
            .map { it.trim() }
            .filter { token -> token.isNotEmpty() && !containsClassLoaderHiddenMarker(token) }
            .joinToString(", ")
    }

    /**
     * 判断栈帧是否属于抓取当前调用栈的系统框架类。
     *
     * @param className 栈帧类名。
     * @return 属于栈抓取内部类时返回 true。
     */
    private fun isStackCaptureFrame(className: String): Boolean {
        return className == "java.lang.Throwable" ||
            className == "java.lang.Thread" ||
            className == "dalvik.system.VMStack"
    }

    /**
     * 判断栈帧是否属于 Java/ART 类加载 API 自身。
     *
     * @param className 栈帧类名。
     * @return 属于 `Class`/`ClassLoader` 等类加载边界类时返回 true。
     */
    private fun isClassLoadApiFrame(className: String): Boolean {
        return className == "java.lang.Class" ||
            className == "java.lang.ClassLoader" ||
            className == "java.lang.BootClassLoader" ||
            className == "dalvik.system.BaseDexClassLoader" ||
            className == "dalvik.system.PathClassLoader" ||
            className == "dalvik.system.DexClassLoader" ||
            className == "dalvik.system.InMemoryDexClassLoader" ||
            className == "dalvik.system.DelegateLastClassLoader"
    }

    /**
     * 判断栈帧是否属于反射或方法句柄转发帧。
     *
     * @param className 栈帧类名。
     * @return 属于反射调用桥接类时返回 true。
     */
    private fun isReflectionPlumbingFrame(className: String): Boolean {
        return className == "java.lang.reflect.Method" ||
            className == "java.lang.reflect.Constructor" ||
            className.startsWith("java.lang.invoke.")
    }

    /**
     * 判断栈帧是否属于当前 Hook 回调派发链路（位于被 Hook 的 `Class.forName`/`loadClass` 之上）。
     *
     * 仅跳过 `ModuleHideHook` 与 Xposed/LSPosed 钩子派发桥接帧，不跳过普通的 `XposedHelpers` 等调用方，
     * 从而在 LSPlant 替换目标栈帧的场景下依然能准确识别框架自身发起的类加载。
     *
     * @param className 栈帧类名。
     * @param methodName 栈帧方法名。
     * @return 属于钩子派发桥接帧时返回 true。
     */
    private fun isHookDispatchPlumbingFrame(className: String, methodName: String): Boolean {
        if (className == MODULE_HIDE_HOOK_CLASS || className.startsWith("$MODULE_HIDE_HOOK_CLASS\$")) {
            return true
        }
        if (className.startsWith("LSPHooker_")) return true
        if (className == "de.robv.android.xposed.XC_MethodHook" ||
            className.startsWith("de.robv.android.xposed.XC_MethodHook\$")
        ) {
            return true
        }
        if (className == "de.robv.android.xposed.XposedBridge" ||
            className.startsWith("de.robv.android.xposed.XposedBridge\$")
        ) {
            return methodName.contains("Hook", ignoreCase = true) ||
                methodName.contains("callback", ignoreCase = true)
        }
        if (className.startsWith("org.lsposed.lspd.hooker.") ||
            className.startsWith("org.lsposed.lspd.nativebridge.")
        ) {
            return true
        }
        if (className.startsWith("org.lsposed.") || className.startsWith("io.github.lsposed.")) {
            return methodName == "callback" ||
                methodName.contains("Hook", ignoreCase = true) ||
                className.contains("Hook", ignoreCase = false)
        }
        // 兼容部分 LSPosed 构建中混淆后的短类名回调入口（如 J.callback）。
        if (className.indexOf('.') < 0 && className.length <= 2 && methodName == "callback") {
            return true
        }
        return false
    }

    /**
     * 判断直接调用方类名是否属于可信的本模块或 Xposed/LSPosed 框架。
     *
     * @param className 直接调用方类名。
     * @return 命中可信前缀时返回 true。
     */
    private fun isTrustedCallerClassName(className: String): Boolean {
        for (i in trustedClassLoadCallerPrefixes.indices) {
            if (className.startsWith(trustedClassLoadCallerPrefixes[i], ignoreCase = false)) {
                return true
            }
        }
        return false
    }

    /**
     * 过滤隐藏栈帧的 `PrintWriter` 代理包装器。
     *
     * 用于拦截 `Throwable.printStackTrace(PrintWriter)` 逐行输出的栈帧内容，所有未被过滤的行均直接
     * 转发给原始 `delegate`，不在本包装器内部额外缓存，避免遗漏未刷新的输出。
     *
     * @property delegate 宿主传入的原始 `PrintWriter` 实例。
     */
    private class FilteringPrintWriter(
        private val delegate: PrintWriter
    ) : PrintWriter(delegate) {

        /**
         * 拦截 `println(Object)` 输出，过滤单行或多行中的本模块与框架栈帧后转发给底层写入器。
         *
         * @param x 待打印对象，可为空。
         */
        override fun println(x: Any?) {
            if (x == null) {
                delegate.println(null as Any?)
                return
            }
            val text = x.toString()
            writeFilteredLine(text)
        }

        /**
         * 拦截 `println(String)` 输出，过滤单行或多行中的本模块与框架栈帧后转发给底层写入器。
         *
         * @param x 待打印字符串，可为空。
         */
        override fun println(x: String?) {
            if (x == null) {
                delegate.println(null as String?)
                return
            }
            writeFilteredLine(x)
        }

        /**
         * 将刷新请求直接转发至底层 `PrintWriter`。
         */
        override fun flush() {
            delegate.flush()
        }

        /**
         * 将错误状态查询直接转发至底层 `PrintWriter`。
         *
         * @return 底层写入器是否发生错误。
         */
        override fun checkError(): Boolean {
            return delegate.checkError()
        }

        /**
         * 对单行或多行文本执行栈帧过滤，并在存在可保留内容时输出至底层写入器。
         *
         * @param text 待过滤文本。
         */
        private fun writeFilteredLine(text: String) {
            if (text.indexOf('\n') >= 0) {
                val sanitized = sanitizeStackTraceString(text)
                if (!sanitized.isNullOrEmpty()) {
                    delegate.println(sanitized)
                }
                return
            }
            if (isHiddenStackTraceLine(text)) return
            delegate.println(text)
        }
    }

    /**
     * 过滤隐藏栈帧的 `PrintStream` 代理包装器。
     *
     * 用于拦截 `Throwable.printStackTrace(PrintStream)`（含无参 `printStackTrace()` 转发至 `System.err`）
     * 的栈帧输出，将放行的文本直接转发至原始 `delegate`。
     *
     * @property delegate 宿主传入的原始 `PrintStream` 实例。
     */
    private class FilteringPrintStream(
        private val delegate: PrintStream
    ) : PrintStream(delegate, false, StandardCharsets.UTF_8.name()) {

        /**
         * 拦截 `println(Object)` 输出，过滤本模块与框架栈帧后转发给底层打印流。
         *
         * @param x 待打印对象，可为空。
         */
        override fun println(x: Any?) {
            if (x == null) {
                delegate.println(null as Any?)
                return
            }
            val text = x.toString()
            writeFilteredLine(text)
        }

        /**
         * 拦截 `println(String)` 输出，过滤本模块与框架栈帧后转发给底层打印流。
         *
         * @param x 待打印字符串，可为空。
         */
        override fun println(x: String?) {
            if (x == null) {
                delegate.println(null as String?)
                return
            }
            writeFilteredLine(x)
        }

        /**
         * 将刷新请求直接转发至底层 `PrintStream`。
         */
        override fun flush() {
            delegate.flush()
        }

        /**
         * 将错误状态查询直接转发至底层 `PrintStream`。
         *
         * @return 底层打印流是否发生错误。
         */
        override fun checkError(): Boolean {
            return delegate.checkError()
        }

        /**
         * 对单行或多行文本执行栈帧过滤，并在存在可保留内容时输出至底层打印流。
         *
         * @param text 待过滤文本。
         */
        private fun writeFilteredLine(text: String) {
            if (text.indexOf('\n') >= 0) {
                val sanitized = sanitizeStackTraceString(text)
                if (!sanitized.isNullOrEmpty()) {
                    delegate.println(sanitized)
                }
                return
            }
            if (isHiddenStackTraceLine(text)) return
            delegate.println(text)
        }
    }
}
