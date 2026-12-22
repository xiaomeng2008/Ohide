package dev.probe.normsg;

import java.lang.reflect.Method;

/** Phone-manager-only runtime configuration (system-property bridge). */
public final class Config {
    private static boolean provider = true;
    private static boolean antiFraud = true;
    private static boolean verifyApp = false;
    private static volatile boolean resolved = false;
    private static volatile long lastTry = 0L;
    private static Method propGet;

    private Config() {}

    public static boolean isProvider() { ensure(); return provider; }
    public static boolean isAntiFraud() { ensure(); return antiFraud; }
    public static boolean isVerifyApp() { ensure(); return verifyApp; }
    public static void load() { ensure(); }

    private static synchronized void ensure() {
        if (resolved) return;
        long now = System.currentTimeMillis();
        if (now - lastTry < 800L) return;
        lastTry = now;
        Boolean pProvider = propBool("debug.normsg.provider");
        Boolean pAntiFraud = propBool("debug.normsg.antifraud");
        Boolean pVerifyApp = propBool("debug.normsg.verifyapp");
        if (pProvider != null) provider = pProvider;
        if (pAntiFraud != null) antiFraud = pAntiFraud;
        if (pVerifyApp != null) verifyApp = pVerifyApp;
        if (pProvider != null || pAntiFraud != null || pVerifyApp != null) resolved = true;
    }

    private static Boolean propBool(String key) {
        String v = prop(key, null);
        if (v == null || v.isEmpty()) return null;
        return "1".equals(v) || "true".equalsIgnoreCase(v);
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
}
