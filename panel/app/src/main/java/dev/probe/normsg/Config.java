package dev.probe.normsg;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

/**
 * Runtime configuration of the hooked process (Phone Manager & Family Guard).
 * The UI app owns the truth; the hooked process checks ConfigProvider with exponential
 * backoff and falls back to debug.normsg.* system properties forwarded by the props module.
 */
public final class Config {

    private static final long[] BACKOFF_MS = {2_000L, 5_000L, 15_000L, 30_000L, 60_000L};
    private static final long WARN_THROTTLE_MS = 60_000L;

    private static volatile boolean provider = true;
    private static volatile boolean antiFraud = true;
    private static volatile boolean noMemAlert = false;
    private static volatile boolean verifyApp = false;

    private static volatile boolean resolved = false;
    private static volatile long lastTry = 0L;
    private static volatile int consecutiveFailures = 0;
    private static volatile long lastWarnMs = 0L;
    private static Method propGet;

    private Config() {
    }

    public static boolean isProvider() { ensure(); return provider; }
    public static boolean isAntiFraud() { ensure(); return antiFraud; }
    public static boolean isNoMemAlert() { ensure(); return noMemAlert; }
    public static boolean isVerifyApp() { ensure(); return verifyApp; }

    public static void load() {
        ensure();
    }

    /** Resolve once, with exponential backoff until the provider or system props answer. */
    private static synchronized void ensure() {
        if (resolved) return;
        long now = System.currentTimeMillis();
        long waitMs = consecutiveFailures == 0
                ? 0L
                : BACKOFF_MS[Math.min(consecutiveFailures - 1, BACKOFF_MS.length - 1)];
        if (lastTry > 0L && now - lastTry < waitMs) return;
        lastTry = now;

        verifyApp = "1".equals(prop("debug.normsg.verifyapp", "0"));

        // ColorOS may restrict cross-app provider calls, so UI switches are forwarded
        // into debug.normsg.* system properties by the pure-script props module.
        Boolean pProvider = propBool("debug.normsg.provider");
        Boolean pAntiFraud = propBool("debug.normsg.antifraud");
        Boolean pNoMemAlert = propBool("debug.normsg.pmnomemalert");
        boolean hasPropOverride = pProvider != null || pAntiFraud != null || pNoMemAlert != null;

        Context ctx = app();
        if (ctx != null) {
            try {
                Bundle b = ctx.getContentResolver().call(
                        Uri.parse("content://" + ConfigProvider.AUTHORITY),
                        ConfigProvider.METHOD_GET, null, null);
                if (b != null && b.containsKey(Settings.KEY_PROVIDER)) {
                    provider = b.getBoolean(Settings.KEY_PROVIDER, true);
                    antiFraud = b.getBoolean(Settings.KEY_ANTI_FRAUD, true);
                    noMemAlert = b.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false);
                    consecutiveFailures = 0;
                    resolved = true;
                    String msg = "config <- provider: " + summary();
                    android.util.Log.i("NormsgProbe", msg);
                    safeXLog(msg);
                } else {
                    consecutiveFailures++;
                    warnThrottled(now, "config provider returned null/empty (fail #" + consecutiveFailures + ")");
                }
            } catch (Throwable t) {
                consecutiveFailures++;
                warnThrottled(now, "config provider failed (fail #" + consecutiveFailures + "): " + t);
            }
        }

        if (pProvider != null) provider = pProvider;
        if (pAntiFraud != null) antiFraud = pAntiFraud;
        if (pNoMemAlert != null) noMemAlert = pNoMemAlert;

        // Fallback: LSPosed New XSharedPreferences when ConfigProvider is unreachable.
        if (!resolved && !hasPropOverride) {
            try {
                XSharedPreferences xsp = new XSharedPreferences(Settings.PKG, Settings.PREFS);
                xsp.reload();
                if (xsp.getFile() != null && xsp.getFile().canRead()) {
                    provider = xsp.getBoolean(Settings.KEY_PROVIDER, true);
                    antiFraud = xsp.getBoolean(Settings.KEY_ANTI_FRAUD, true);
                    noMemAlert = xsp.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false);
                    consecutiveFailures = 0;
                    resolved = true;
                    String msg = "config <- XSharedPreferences: " + summary();
                    android.util.Log.i("NormsgProbe", msg);
                    safeXLog(msg);
                }
            } catch (Throwable t) {
                warnThrottled(now, "config XSharedPreferences failed: " + t);
            }
        }

        if (hasPropOverride) {
            if (!resolved) {
                String msg = "config <- system props: " + summary();
                android.util.Log.i("NormsgProbe", msg);
                safeXLog(msg);
            }
            resolved = true;
        }
    }

    private static void warnThrottled(long now, String msg) {
        if (now - lastWarnMs < WARN_THROTTLE_MS && consecutiveFailures > 1) return;
        lastWarnMs = now;
        android.util.Log.w("NormsgProbe", msg);
        safeXLog(msg);
    }

    private static void safeXLog(String msg) {
        try {
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
        }
    }

    /** Three-state property read: null when unset, boolean for 1/true or 0/false. */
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
        return "provider=" + provider
                + " antiFraud=" + antiFraud
                + " verifyApp=" + verifyApp;
    }
}
