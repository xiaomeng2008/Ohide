package dev.probe.normsg

import java.util.concurrent.TimeUnit

/**
 * 从设备上采集反检测各层的实际状态。
 *
 * 数据来源：
 *  - /data/adb/modules/normsg_guard_zygisk/module.prop   → Zygisk 组件版本
 *  - logcat 里 WxHelper.ZygiskHide / NormsgProbe / PerfCache 的日志
 *
 * 注意：
 *  1. 本面板需要 root 权限（通过 su 读取），首次使用要在 KernelSU 里授权。
 *  2. statfs / fstatfs / getdents64 的过滤日志只在微信真正执行风控检测时出现，
 *     平时显示“未触发”属正常。
 *  3. 钩子日志只在微信启动时产生；系统日志滚动很快，必要时重启微信再看。
 */
object StatusProbe {

    data class Status(
        val rootOk: Boolean = false,
        val wechatRunning: Boolean = false,
        val logsFound: Boolean = false,
        val moduleVersion: String = "",
        val nativeActive: Boolean = false,
        val svcPatched: Int = 0,
        val svcTotal: Int = 0,
        val statfsHit: Boolean = false,
        val direntsHit: Boolean = false,
        val stealthPm: Boolean = false,
        val stealthAm: Boolean = false,
        val stealthStack: Boolean = false,
        val stealthStream: Boolean = false,
        val stealthCl: Boolean = false,
        val b1: Boolean = false,
        val b2: Boolean = false,
        val b3: Boolean = false,
        val error: String? = null,
    )

    private fun sh(cmd: String, timeoutSec: Long = 10): String {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroy()
        }
        return out
    }

    private fun safe(cmd: String): String = runCatching { sh(cmd) }.getOrDefault("")

    fun fetch(): Status = try {
        // 1) root 是否可用（su 能否真正提权）
        val idOut = safe("id")
        val rootOk = idOut.contains("uid=0")

        // 2) 微信是否在运行
        val pidOut = safe("pidof com.tencent.mm")
        val wechatRunning = pidOut.any { it.isDigit() }

        // 3) Zygisk 组件版本
        val prop = safe("cat /data/adb/modules/normsg_guard_zygisk/module.prop")
        val version = Regex("version=(\\S+)").find(prop)?.groupValues?.get(1).orEmpty()

        // 3.5) 原生模块是否真的映射进了微信进程（不依赖调试日志开关）
        val maps = safe("for p in \$(pidof com.tencent.mm); do grep -c normsg_guard_zygisk /proc/\$p/maps; done")
        val mapsActive = maps.lineSequence().mapNotNull { it.trim().toIntOrNull() }.any { it > 0 }

        // 4) 钩子日志（整段缓冲，避免 -t 截断）
        val logs = safe("logcat -d -s WxHelper.ZygiskHide NormsgProbe PerfCache")
        val logsFound = logs.contains("ZygiskHide") || logs.contains("NormsgProbe")

        val svc = Regex("新增修补=(\\d+) 累计=(\\d+)").find(logs)
        // 新版合并隐藏（HideFramework）日志：pm/stack/cls/coexist
        val hide = Regex("hide framework pm=(\\w+) stack=(\\w+) cls=(\\w+) coexist=(\\w+)")
            .find(logs)?.groupValues
        val hideOk = hide != null
        val hidePm = hide?.getOrNull(1) == "true"
        val hideStack = hide?.getOrNull(2) == "true"
        val hideCl = hide?.getOrNull(3) == "true"

        Status(
            rootOk = rootOk,
            wechatRunning = wechatRunning,
            logsFound = logsFound,
            moduleVersion = version,
            nativeActive = mapsActive || logs.contains("隐藏已激活") || logs.contains("隐藏组件就绪") ||
                logs.contains("Zygisk 伴生模块就绪") || logs.contains("CFI shadow 自登记完成"),
            svcPatched = svc?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            svcTotal = svc?.groupValues?.get(2)?.toIntOrNull() ?: 0,
            statfsHit = logs.contains("statfs 拦截"),
            direntsHit = logs.contains("getdents64 过滤已启用"),
            stealthPm = hidePm || logs.contains("Stealth PM hooked"),
            stealthAm = hideOk || logs.contains("Stealth AM hooked"),
            stealthStack = hideStack || logs.contains("Stealth stack hooked"),
            stealthStream = hideStack || logs.contains("print streams hooked"),
            stealthCl = hideCl || logs.contains("Stealth classLoader hooked"),
            b1 = logs.contains("B1 WCProbe"),
            b2 = logs.contains("B2 normsg"),
            b3 = logs.contains("B3 Tinker"),
        )
    } catch (t: Throwable) {
        Status(error = t.message ?: t.toString())
    }

    /** 供用户手动执行的 adb 命令（复制到电脑上跑）。 */
    const val ADB_HINT =
        "adb shell su -c \"logcat -d | grep -E 'ZygiskHide|NormsgProbe|PerfCache'\""
}
