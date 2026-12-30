package dev.probe.normsg

import java.util.concurrent.TimeUnit

/**
 * 读取精简版 Ohide 的运行状态：
 *  - /data/adb/modules/normsg_guard_zygisk/module.prop  → 纯脚本属性桥接模块版本
 *  - getprop debug.normsg.*                             → 当前已转发的开关状态
 *  - 手机管家 / 家庭守护进程状态与 NormsgProbe 日志摘要
 */
object StatusProbe {

    data class Status(
        val rootOk: Boolean = false,
        val propsModuleVersion: String = "",
        val pmRunning: Boolean = false,
        val familyGuardRunning: Boolean = false,
        val propFullScore: String = "",
        val propVirusSafe: String = "",
        val propInstallRisk: String = "",
        val propFamilyGuard: String = "",
        val propProvider: String = "",
        val propAntiFraud: String = "",
        val propNoMemAlert: String = "",
        val logsFound: Boolean = false,
        val pmHookReady: Boolean = false,
        val fgHookReady: Boolean = false,
        val providerBlockedCount: Int = 0,
        val upstreamWxhVersion: String = "",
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

    private fun propVal(key: String): String = safe("getprop $key").trim()

    private fun parseVersion(moduleProp: String): String =
        Regex("""version=(\S+)""").find(moduleProp)?.groupValues?.get(1).orEmpty()

    fun fetch(): Status = try {
        val rootOk = safe("id").contains("uid=0")
        if (!rootOk) {
            return Status(rootOk = false)
        }

        val propsMod = safe("cat /data/adb/modules/normsg_guard_zygisk/module.prop 2>/dev/null")
        val propsVersion = parseVersion(propsMod)

        // 只读检查：是否同时安装了上游原版 wxhelper_zygisk_hide（不干预、不读取内部私有文件）
        val upstreamMod = safe("cat /data/adb/modules/wxhelper_zygisk_hide/module.prop 2>/dev/null")
        val upstreamVersion = parseVersion(upstreamMod)

        val pmRunning = safe("pidof com.coloros.phonemanager").any { it.isDigit() }
        val fgRunning = safe("pidof com.coloros.familyguard").any { it.isDigit() }

        val logs = safe("logcat -d -s NormsgProbe")
        val logsFound = logs.contains("NormsgProbe") || logs.contains("loaded com.coloros.")
        val pmHookReady = logs.contains("PM score circle") || logs.contains("PM install risk") ||
            logs.contains("AFB ") || logs.contains("AppRiskProvider")
        val fgHookReady = logs.contains("FG install security_event hook ready") ||
            logs.contains("FG install event dropped")
        val providerBlockedCount = Regex("""call\(\) -> ret=-3""").findAll(logs).count()

        Status(
            rootOk = true,
            propsModuleVersion = propsVersion,
            pmRunning = pmRunning,
            familyGuardRunning = fgRunning,
            propFullScore = propVal("debug.normsg.pmfullscore"),
            propVirusSafe = propVal("debug.normsg.pmvirus"),
            propInstallRisk = propVal("debug.normsg.pminstallrisk"),
            propFamilyGuard = propVal("debug.normsg.pmfamilyguard"),
            propProvider = propVal("debug.normsg.provider"),
            propAntiFraud = propVal("debug.normsg.antifraud"),
            propNoMemAlert = propVal("debug.normsg.pmnomemalert"),
            logsFound = logsFound,
            pmHookReady = pmHookReady,
            fgHookReady = fgHookReady,
            providerBlockedCount = providerBlockedCount,
            upstreamWxhVersion = upstreamVersion,
        )
    } catch (t: Throwable) {
        Status(error = t.message ?: t.toString())
    }

    /** 供用户手动执行的 adb 命令（复制到电脑上跑）。 */
    const val ADB_HINT =
        "adb shell su -c \"getprop | grep debug.normsg; logcat -d -s NormsgProbe | tail -n 80\""
}
