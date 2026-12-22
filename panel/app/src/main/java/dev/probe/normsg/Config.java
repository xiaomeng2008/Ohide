package dev.probe.normsg;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;

/**
 * Runtime configuration of the hooked process.
 * The UI app owns the truth; the hooked process asks it through ConfigProvider.
 * Debug-only switches stay on system properties and are never exposed in the UI.
 */
public final class Config {

    private static boolean rootScan = true;
    private static boolean provider = true;
    private static boolean orim = false;
    private static boolean antiFraud = true;
    private static boolean nativeLog = false;
    private static boolean coexist = false;

    private static boolean dump = false;
    private static boolean traceDex = false;
    private static boolean artDump = false;
    private static boolean envProbe = false;
    private static boolean verifyApp = false;

    private static volatile boolean resolved = false;
    private static volatile long lastTry = 0L;
    private static Method propGet;

    private Config() {
    }

    public static boolean isRootScan() { ensure(); return rootScan; }
    public static boolean isProvider() { ensure(); return provider; }
    public static boolean isOrim() { ensure(); return orim; }
    public static boolean isAntiFraud() { ensure(); return antiFraud; }
    public static boolean isNativeLog() { ensure(); return nativeLog; }
    /** 共存模式：与原作者模块同时使用时关闭冲突的隐藏项。 */
    public static boolean isCoexist() { ensure(); return coexist; }
    public static boolean isDump() { ensure(); return dump; }
    public static boolean isTraceDex() { ensure(); return traceDex; }
    public static boolean isArtDump() { ensure(); return artDump; }
    public static boolean isEnvProbe() { ensure(); return envProbe; }
    public static boolean isVerifyApp() { ensure(); return verifyApp; }

    public static void load() {
        ensure();
    }

    /** Resolve once, retrying (throttled) until the provider answers. */
    private static synchronized void ensure() {
        if (resolved) return;
        long now = System.currentTimeMillis();
        if (now - lastTry < 800L) return;
        lastTry = now;

        dump = "1".equals(prop("debug.normsg.dump", "0"));
        traceDex = "1".equals(prop("debug.normsg.dextrace", "0"));
        artDump = "1".equals(prop("debug.normsg.artdump", "0"));
        envProbe = "1".equals(prop("debug.normsg.envprobe", "0"));
        verifyApp = "1".equals(prop("debug.normsg.verifyapp", "0"));

        // 系统属性兜底：ColorOS 会拦截跨应用 provider，且我们自己也隐藏了本模块包名，
        // 因此 UI 的开关由 Zygisk 的 post-fs-data 读取 SharedPreferences 后转发到属性。
        Boolean pRoot = propBool("debug.normsg.rootscan");
        Boolean pProvider = propBool("debug.normsg.provider");
        Boolean pOrim = propBool("debug.normsg.orim");
        Boolean pAntiFraud = propBool("debug.normsg.antifraud");
        Boolean pNativeLog = propBool("debug.normsg.nativelog");
        Boolean pCoexist = propBool("debug.normsg.coexist");
        boolean hasPropOverride = pRoot != null || pProvider != null || pOrim != null
                || pAntiFraud != null || pNativeLog != null || pCoexist != null;

        Context ctx = app();
        if (ctx != null) {
            try {
                Bundle b = ctx.getContentResolver().call(
                        Uri.parse("content://" + ConfigProvider.AUTHORITY), ConfigProvider.METHOD_GET, null, null);
                if (b != null && b.containsKey(Settings.KEY_ROOT_SCAN)) {
                    rootScan = b.getBoolean(Settings.KEY_ROOT_SCAN, true);
                    provider = b.getBoolean(Settings.KEY_PROVIDER, true);
                    orim = b.getBoolean(Settings.KEY_ORIM, true);
                    antiFraud = b.getBoolean(Settings.KEY_ANTI_FRAUD, true);
                    nativeLog = b.getBoolean(Settings.KEY_NATIVE_LOG, false);
                    coexist = b.getBoolean(Settings.KEY_COEXIST, false);
                    resolved = true;
                    android.util.Log.i("NormsgProbe", "config <- provider: " + summary());
                }
            } catch (Throwable t) {
                android.util.Log.w("NormsgProbe", "config provider failed: " + t);
            }
        }

        if (pRoot != null) rootScan = pRoot;
        if (pProvider != null) provider = pProvider;
        if (pOrim != null) orim = pOrim;
        if (pAntiFraud != null) antiFraud = pAntiFraud;
        if (pNativeLog != null) nativeLog = pNativeLog;
        if (pCoexist != null) coexist = pCoexist;

        if (hasPropOverride) {
            if (!resolved) {
                android.util.Log.i("NormsgProbe", "config <- system props: " + summary());
            }
            resolved = true;
        }
    }

    /** 三态属性读取：未设置返回 null，否则 "0"/"1" 对应布尔值。 */
    private static Boolean propBool(String key) {
        String v = prop(key, null);
        if (v == null || v.isEmpty()) return null;
        return "1".equals(v) || "true".equalsIgnoreCase(v);
    }

    private static Context app() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String prop(String key, String def) {
        try {
            if (propGet == null) {
                Class<?> c = Class.forName("android.os.SystemProperties");
                propGet = c.getMethod("get", String.class, String.class);
            }
            Object v = propGet.invoke(null, key, def);
            return v instanceof String ? (String) v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    static String summary() {
        return "rootScan=" + rootScan
                + " provider=" + provider
                + " orim=" + orim
                + " antiFraud=" + antiFraud
                + " nativeLog=" + nativeLog
                + " coexist=" + coexist
                + " dump=" + dump
                + " dexTrace=" + traceDex
                + " envProbe=" + envProbe;
    }
}
