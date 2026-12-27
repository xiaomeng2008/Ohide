package dev.probe.normsg;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;

/**
 * Runtime configuration of the hooked process (Phone Manager & Family Guard).
 * The UI app owns the truth; the hooked process checks ConfigProvider and falls back
 * to debug.normsg.* system properties forwarded by the pure-script props module.
 */
public final class Config {

    private static volatile boolean provider = true;
    private static volatile boolean antiFraud = true;
    private static volatile boolean verifyApp = false;

    private static volatile boolean resolved = false;
    private static volatile long lastTry = 0L;
    private static Method propGet;

    private Config() {
    }

    public static boolean isProvider() { ensure(); return provider; }
    public static boolean isAntiFraud() { ensure(); return antiFraud; }
    public static boolean isVerifyApp() { ensure(); return verifyApp; }

    public static void load() {
        ensure();
    }

    /** Resolve once, retrying (throttled) until the provider or system props answer. */
    private static synchronized void ensure() {
        if (resolved) return;
        long now = System.currentTimeMillis();
        if (now - lastTry < 800L) return;
        lastTry = now;

        verifyApp = "1".equals(prop("debug.normsg.verifyapp", "0"));

        // ColorOS may restrict cross-app provider calls, so UI switches are forwarded
        // into debug.normsg.* system properties by the pure-script props module.
        Boolean pProvider = propBool("debug.normsg.provider");
        Boolean pAntiFraud = propBool("debug.normsg.antifraud");
        boolean hasPropOverride = pProvider != null || pAntiFraud != null;

        Context ctx = app();
        if (ctx != null) {
            try {
                Bundle b = ctx.getContentResolver().call(
                        Uri.parse("content://" + ConfigProvider.AUTHORITY),
                        ConfigProvider.METHOD_GET, null, null);
                if (b != null && b.containsKey(Settings.KEY_PROVIDER)) {
                    provider = b.getBoolean(Settings.KEY_PROVIDER, true);
                    antiFraud = b.getBoolean(Settings.KEY_ANTI_FRAUD, true);
                    resolved = true;
                    android.util.Log.i("NormsgProbe", "config <- provider: " + summary());
                }
            } catch (Throwable t) {
                android.util.Log.w("NormsgProbe", "config provider failed: " + t);
            }
        }

        if (pProvider != null) provider = pProvider;
        if (pAntiFraud != null) antiFraud = pAntiFraud;

        if (hasPropOverride) {
            if (!resolved) {
                android.util.Log.i("NormsgProbe", "config <- system props: " + summary());
            }
            resolved = true;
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
