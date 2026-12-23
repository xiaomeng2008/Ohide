package dev.probe.normsg;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Shared reflection helper for reading Android system properties. */
final class SystemProps {
    private static final String TAG = "NormsgProbe";
    private static final Set<String> WARNED_KEYS = ConcurrentHashMap.newKeySet();
    private static volatile Method propGet;

    private SystemProps() {}

    static String get(String key, String def) {
        try {
            Method m = propGet;
            if (m == null) {
                Class<?> c = Class.forName("android.os.SystemProperties");
                m = c.getMethod("get", String.class, String.class);
                propGet = m;
            }
            Object v = m.invoke(null, key, def);
            WARNED_KEYS.remove(key);
            return v instanceof String ? (String) v : def;
        } catch (Throwable t) {
            if (WARNED_KEYS.add(key)) {
                Log.w(TAG, "SystemProperties.get failed for " + key + ": " + t);
            }
            return def;
        }
    }

    static Boolean getBoolNullable(String key) {
        String v = get(key, null);
        if (v == null || v.isEmpty()) return null;
        if ("1".equals(v) || "true".equalsIgnoreCase(v)) return true;
        if ("0".equals(v) || "false".equalsIgnoreCase(v)) return false;
        return null;
    }

    static boolean getBool(String key, boolean def) {
        Boolean v = getBoolNullable(key);
        return v != null ? v : def;
    }
}
