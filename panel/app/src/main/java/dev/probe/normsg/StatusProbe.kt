package dev.probe.normsg

import java.util.concurrent.TimeUnit

/** Phone-manager-only status probe. Keeps the original field names for the panel UI. */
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
        val buf = StringBuffer()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().use { r ->
                    buf.append(r.readText())
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) {
            p.destroyForcibly()
            runCatching { p.inputStream.close() }
        }
        reader.join(500)
        return buf.toString()
    }

    private fun safe(cmd: String): String = runCatching { sh(cmd) }.getOrDefault("")

    fun fetch(): Status = try {
        val rootOk = safe("id").contains("uid=0")
        val prop = safe("cat /data/adb/modules/normsg_guard_zygisk/module.prop")
        val version = Regex("version=(\\S+)").find(prop)?.groupValues?.get(1).orEmpty()
        Status(rootOk = rootOk, moduleVersion = version)
    } catch (t: Throwable) {
        Status(error = t.message ?: t.toString())
    }

    const val ADB_HINT = "adb shell su -c \"cat /data/adb/modules/normsg_guard_zygisk/module.prop\""
}
