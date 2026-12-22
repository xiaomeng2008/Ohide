# -*- coding: utf-8 -*-
import os

src = r"D:\deepseekharrnes\work\mm\session_20261222-merge\wxh\WEIXINDAOCHU-master\app\src\main\java\com\mfxiao\wxhelper\lsp\hook\hide\ModuleHideHook.kt"
dst = r"D:\deepseekharrnes\work\mm\module\app\src\main\java\dev\probe\normsg\HideFramework.kt"
L = open(src, encoding="utf-8").read().splitlines()

header = '''package dev.probe.normsg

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
 * 微信宿主模块隐藏 Hook（框架层部分，移植自 WxHelper 4.0/4.1 ModuleHideHook）。
 *
 * 覆盖 PackageManager（含 checkSignatures / VersionedPackage / Intent 解析）、ActivityManager、
 * 调用栈与异常打印、ClassLoader/DexPathList 文本净化与 ClassLoader.loadClass 拦截。
 * WCProbe / normsg / Tinker 的规则定位仍由本模块既有 NativeProbeGuard 与 ProbeHook 负责。
 */
internal object HideFramework {

    private const val TAG = "NormsgProbe"
    private const val BASE_DEX_CLASSLOADER_CLASS = "dalvik.system.BaseDexClassLoader"
    private const val DEX_PATH_LIST_CLASS = "dalvik.system.DexPathList"
    private const val DEX_PATH_ELEMENT_CLASS = "dalvik.system.DexPathList\\$Element"
    private const val MAX_CLASSLOADER_PARENT_DEPTH = 5

'''

state = "\n".join(L[55:57]) + "\n" + "\n".join(L[61:117])  # frameworkInstalled..frameworkHideReady + bypass/reentry
wrapper = '''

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
        Log.i(TAG, "hide framework pm=$pmReady stack=$stackReady cls=$classReady coexist=$coexist classLoader=${classLoader.javaClass.simpleName}")
    }

    private fun currentApplication(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        at.getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

'''
body = "\n".join(L[339:961])  # 340..961 (PM through shouldBlockClassLoad)
helpers = "\n".join(L[1658:1694])  # 1659..1694

t = header + state + wrapper + body + "\n\n" + helpers + "\n}\n"
repl = {
    "ModuleSettings.moduleHideEnabled": "true",
    "ModuleHidePolicy": "HidePolicy",
    "ModuleHideHook": "HideFramework",
    "ModuleResourceManager.getContext()?.classLoader": "null",
    "WxLog.d(": "Log.d(",
    "WxLog.e(": "Log.e(",
    "private fun installPackageManagerHooks(context: Context): Boolean {": "private fun installPackageManagerHooks(context: Context?): Boolean {",
    "context.packageManager?.javaClass": "context?.packageManager?.javaClass",
}
for a, b in repl.items():
    t = t.replace(a, b)
open(dst, "w", encoding="utf-8", newline="\n").write(t)
print("wrote", len(t), "bytes", dst)
