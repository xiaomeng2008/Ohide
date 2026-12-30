package dev.probe.normsg;

import java.lang.reflect.Method;

/** Phone-manager-only feature switches, forwarded from SharedPreferences by the Zygisk module. */
final class BoostFlags {

    private static Method propGet;

    private BoostFlags() {
    }

    static boolean fullScore() {
        return bool("debug.normsg.pmfullscore", true);
    }

    static boolean virusSafe() {
        return bool("debug.normsg.pmvirus", true);
    }

    static boolean installRisk() {
        return bool("debug.normsg.pminstallrisk", true);
    }

    static boolean familyGuard() {
        return bool("debug.normsg.pmfamilyguard", true);
    }

    static boolean noMemAlert() {
        return bool("debug.normsg.pmnomemalert", false);
    }

    private static boolean bool(String key, boolean def) {
        try {
            if (propGet == null) {
                Class<?> c = Class.forName("android.os.SystemProperties");
                propGet = c.getMethod("get", String.class, String.class);
            }
            Object v = propGet.invoke(null, key, def ? "1" : "0");
            if (v instanceof String) {
                String s = (String) v;
                if ("1".equals(s) || "true".equalsIgnoreCase(s)) return true;
                if ("0".equals(s) || "false".equalsIgnoreCase(s)) return false;
            }
        } catch (Throwable ignore) {
        }
        return def;
    }
}
