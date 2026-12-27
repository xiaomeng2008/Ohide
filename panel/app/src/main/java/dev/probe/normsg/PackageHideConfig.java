package dev.probe.normsg;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Hooked-process reader for package-hide toggles and blacklist.
 * Strictly fail-safe: any error or missing config leaves calls untouched.
 */
final class PackageHideConfig {

    static final Map<String, String> TARGETS;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("com.coloros.phonemanager", Settings.KEY_TARGET_PM);
        m.put("com.coloros.familyguard", Settings.KEY_TARGET_FG);
        m.put("com.coloros.securityguard", Settings.KEY_TARGET_SG);
        m.put("com.android.packageinstaller", Settings.KEY_TARGET_INSTALLER);
        m.put("com.coloros.remoteguardservice", Settings.KEY_TARGET_REMOTE_GUARD);
        m.put("com.coloros.securepay", Settings.KEY_TARGET_SECURE_PAY);
        TARGETS = Collections.unmodifiableMap(m);
    }

    private static final long REFRESH_INTERVAL_MS = 2000L;

    private static volatile boolean enabled = true;
    private static volatile Set<String> blacklist = Collections.emptySet();
    private static volatile Map<String, Boolean> targetEnabled = Collections.emptyMap();
    private static volatile long lastLoadMs = 0L;
    private static volatile boolean loadedOnce = false;

    private PackageHideConfig() {}

    static boolean isTarget(String pkg) {
        return pkg != null && TARGETS.containsKey(pkg);
    }

    static boolean shouldHide(Context ctx, String callerPkg, String targetPkg) {
        try {
            if (targetPkg == null || targetPkg.isEmpty()) return false;
            if ("android".equals(targetPkg) || Settings.PKG.equals(targetPkg)) return false;
            if (callerPkg != null && callerPkg.equals(targetPkg)) return false;

            refresh(ctx);
            if (!loadedOnce || !enabled) return false;

            String key = TARGETS.get(callerPkg);
            if (key == null) return false;
            Boolean tOn = targetEnabled.get(key);
            if (tOn != null && !tOn) return false;

            if (!blacklist.contains(targetPkg)) return false;
            return !CapturedRiskStore.isProtectedPackage(ctx, targetPkg, callerPkg);
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static synchronized void refresh(Context ctx) {
        long now = System.currentTimeMillis();
        if (loadedOnce && now - lastLoadMs < REFRESH_INTERVAL_MS) return;
        lastLoadMs = now;

        // Optional property kill-switch.
        String pOverride = readProp("debug.normsg.pkghide");
        if ("0".equals(pOverride) || "false".equalsIgnoreCase(pOverride)) {
            enabled = false;
            loadedOnce = true;
            return;
        }

        Context app = ctx != null ? ctx : currentApp();
        if (app == null) return;

        try {
            Bundle b = app.getContentResolver().call(
                    Uri.parse("content://" + ConfigProvider.AUTHORITY),
                    ConfigProvider.METHOD_GET,
                    null,
                    null);
            if (b != null && b.containsKey(Settings.KEY_PKG_HIDE_ENABLED)) {
                enabled = b.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true);
                blacklist = Collections.unmodifiableSet(
                        CapturedRiskStore.parseBlacklist(b.getString(Settings.KEY_PKG_HIDE_BLACKLIST, "")));
                Map<String, Boolean> t = new LinkedHashMap<>();
                for (String key : TARGETS.values()) {
                    t.put(key, b.getBoolean(key, true));
                }
                targetEnabled = Collections.unmodifiableMap(t);
                loadedOnce = true;
                return;
            }
        } catch (Throwable ignore) {
            // Fail-safe: keep previous snapshot (or stay disabled if never loaded).
        }
    }

    private static String readProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class, String.class);
            Object v = m.invoke(null, key, "");
            return v instanceof String ? (String) v : "";
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static Context currentApp() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getMethod("currentApplication");
            Object app = m.invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable ignore) {
            return null;
        }
    }
}
