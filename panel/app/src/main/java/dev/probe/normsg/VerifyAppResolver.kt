package dev.probe.normsg

import android.content.Context
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.Executors

/**
 * Locates the phone manager's "getVerifyApp" entry without depending on R8 names.
 *
 * Phone Manager 17.9.x kept the name `VirusCloudScanner.getVerifyApp`; 17.12.1 renamed the class
 * to `nf7` and the method to `b(Z)List`. The one thing R8 cannot rename is what the method does:
 * it is the only caller of `IScanner.verifyThirdApps` and it logs "getVerifyApp() ...".
 *
 * Resolution order (same idea as the author's DexKit guide):
 *  1. memory / on-disk result of an earlier DexKit scan (host version keyed);
 *  2. signature reflection on the known class names (only the non-obfuscated name is legit,
 *     the R8 name is a last resort kept for old builds);
 *  3. DexKit scan, started on a background thread only, result persisted for next time.
 */
object VerifyAppResolver {

    private const val TAG = "NormsgProbe"
    /** Bump whenever the query or the cache layout changes. */
    private const val SCHEMA = 1
    private const val CACHE_FILE = "normsg_dexkit_cache.json"
    private const val SCAN_DELAY_MS = 5000L
    private const val VERIFY_CALL = "verifyThirdApps"
    private const val VERIFY_LOG = "getVerifyApp()"

    private val KNOWN_CLASSES = arrayOf(
        "com.oplus.phonemanager.virusdetect.scanner.VirusCloudScanner",
        "nf7",
    )

    @Volatile
    private var resolved: Method? = null
    @Volatile
    private var scanScheduled = false

    private val executor by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "normsg-dexkit").apply { priority = Thread.MIN_PRIORITY }
        }
    }

    /** Fast path, safe on any thread: memory -> disk cache -> signature reflection. Never scans. */
    fun resolve(classLoader: ClassLoader): Method? {
        resolved?.let { return it }
        readCache(classLoader)?.let { resolved = it; return it }
        return bySignature(classLoader)?.also { resolved = it }
    }

    /**
     * Runs the DexKit scan on a background thread (delayed so the host finishes starting up) and
     * reports the located method to [onFound] on that thread. Scans once per process.
     * The Application does not exist yet during package load, so the context is resolved here.
     */
    fun scheduleScan(classLoader: ClassLoader, onFound: (Method) -> Unit) {
        if (scanScheduled) return
        scanScheduled = true
        executor.execute {
            try {
                SystemClock.sleep(SCAN_DELAY_MS)
                var context: Context? = null
                var tries = 0
                while (context == null && tries++ < 10) {
                    context = appContext()
                    if (context == null) SystemClock.sleep(1000L)
                }
                if (context == null) {
                    Log.i(TAG, "[PM] dexkit verifyApp: scan skipped, no application context")
                    return@execute
                }
                readCache(classLoader)?.let { cached ->
                    Log.i(TAG, "[PM] dexkit verifyApp: cache hit $cached")
                    resolved = cached
                    onFound(cached)
                    return@execute
                }
                val found = scan(context, classLoader) ?: run {
                    Log.i(TAG, "[PM] dexkit verifyApp: not found (verifyThirdApps caller missing)")
                    return@execute
                }
                resolved = found
                writeCache(context, found)
                onFound(found)
            } catch (t: Throwable) {
                Log.e(TAG, "[PM] dexkit verifyApp failed: $t")
            }
        }
    }

    private fun scan(context: Context, classLoader: ClassLoader): Method? {
        val apkPath = context.applicationInfo.sourceDir ?: return null
        val t0 = SystemClock.elapsedRealtime()
        System.loadLibrary("dexkit")
        val bridge = DexKitBridge.create(apkPath)
        try {
            // Level 1 (strict): calls IScanner.verifyThirdApps, returns List, takes a boolean.
            var hits = bridge.findMethod {
                matcher {
                    invokeMethods { add { name = VERIFY_CALL } }
                    returnType("java.util.List")
                    paramTypes("boolean")
                }
            }
            var level = "strict"
            // Level 2 (medium): same call, signature may have changed.
            if (hits.isEmpty()) {
                hits = bridge.findMethod { matcher { invokeMethods { add { name = VERIFY_CALL } } } }
                level = "medium"
            }
            // Level 3 (loose): log string only; every candidate is validated by reflection.
            if (hits.isEmpty()) {
                hits = bridge.findMethod {
                    matcher { usingStrings { add(VERIFY_LOG, StringMatchType.Contains) } }
                }
                level = "loose"
            }
            val ms = SystemClock.elapsedRealtime() - t0
            val method = pick(hits, classLoader)
            if (method == null) {
                Log.i(TAG, "[PM] dexkit verifyApp: $level hits=${hits.size} but none validated ($ms ms)")
                return null
            }
            Log.i(TAG, "[PM] dexkit verifyApp: $level hits=${hits.size} -> $method ($ms ms)")
            return method
        } finally {
            runCatching { bridge.close() }
        }
    }

    /** Validates candidates by reflection; distinct, static ones first (the hook handles both). */
    private fun pick(hits: List<MethodData>, classLoader: ClassLoader): Method? {
        val methods = hits.mapNotNull { data ->
            runCatching { data.getMethodInstance(classLoader) }.getOrNull()
        }.filter { isVerifyShape(it) }.distinct()
        return methods.sortedByDescending { Modifier.isStatic(it.modifiers) }.firstOrNull()
    }

    /** The hook only makes sense on a method taking a boolean and returning a List. */
    private fun isVerifyShape(m: Method): Boolean {
        if (m.parameterTypes.size != 1 || m.parameterTypes[0] != Boolean::class.javaPrimitiveType) return false
        return List::class.java.isAssignableFrom(m.returnType)
    }

    private fun bySignature(classLoader: ClassLoader): Method? {
        for (cls in KNOWN_CLASSES) {
            val c = runCatching { Class.forName(cls, false, classLoader) }.getOrNull() ?: continue
            for (m in c.declaredMethods) {
                if (isVerifyShape(m)) {
                    m.isAccessible = true
                    return m
                }
            }
        }
        return null
    }

    private fun cacheFile(context: Context) = File(context.cacheDir, CACHE_FILE)

    private fun readCache(classLoader: ClassLoader): Method? {
        return try {
            val file = cacheFile(appContext() ?: return null)
            if (!file.exists()) return null
            val o = JSONObject(file.readText())
            if (o.optInt("schema") != SCHEMA) return null
            if (o.optLong("pmVc") != hostVersionCode(appContext() ?: return null)) return null
            val c = Class.forName(o.getString("class"), false, classLoader)
            c.getDeclaredMethod(o.getString("method"), *paramTypes(o.optString("desc")))
                .takeIf { isVerifyShape(it) }
                ?.also { it.isAccessible = true }
        } catch (t: Throwable) {
            null
        }
    }

    private fun writeCache(context: Context, m: Method) {
        runCatching {
            val o = JSONObject()
                .put("schema", SCHEMA)
                .put("pmVc", hostVersionCode(context))
                .put("class", m.declaringClass.name)
                .put("method", m.name)
                .put("desc", "@${m.parameterTypes.joinToString(",") { it.name }}")
            cacheFile(context).writeText(o.toString())
        }
    }

    private fun paramTypes(desc: String): Array<Class<*>> {
        val list = desc.removePrefix("@")
        if (list.isBlank()) return emptyArray()
        return list.split(",").map { name ->
            when (name) {
                "boolean" -> Boolean::class.javaPrimitiveType!!
                "int" -> Int::class.javaPrimitiveType!!
                "long" -> Long::class.javaPrimitiveType!!
                else -> Class.forName(name, false, VerifyAppResolver::class.java.classLoader)
            }
        }.toTypedArray()
    }

    private fun hostVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    private fun appContext(): Context? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        (at.getMethod("currentApplication").invoke(null) as? Context)
    }.getOrNull()
}
