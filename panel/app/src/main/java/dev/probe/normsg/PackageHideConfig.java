package dev.probe.normsg;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;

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
        m.put("com.oplus.securitypermission", Settings.KEY_TARGET_SG);
        m.put("com.oplus.safecenter", Settings.KEY_TARGET_SG);
        m.put("com.coloros.colordirectservice", Settings.KEY_TARGET_SG);
        m.put("com.heytap.market", Settings.KEY_TARGET_INSTALLER);
        m.put("com.oplus.battery", Settings.KEY_TARGET_PM);
        m.put("com.oplus.framework.network.drs", Settings.KEY_TARGET_SG);
        m.put("com.android.packageinstaller", Settings.KEY_TARGET_INSTALLER);
        m.put("com.coloros.securepay", Settings.KEY_TARGET_SECURE_PAY);
        m.put("com.oplus.deepthinker", Settings.KEY_TARGET_SG);
        m.put("com.oplus.metis", Settings.KEY_TARGET_SG);
        m.put("com.heytap.cloud", Settings.KEY_TARGET_SG);
        m.put("com.oplus.games", Settings.KEY_TARGET_INSTALLER);
        m.put("com.nearme.gamecenter", Settings.KEY_TARGET_INSTALLER);
        m.put("com.oplus.statistics.rom", Settings.KEY_TARGET_SG);
        m.put("com.oplus.olc", Settings.KEY_TARGET_SG);
        m.put("com.heytap.mcs", Settings.KEY_TARGET_SG);
        m.put("com.oplus.athena", Settings.KEY_TARGET_SG);
        m.put("com.heytap.htms", Settings.KEY_TARGET_SECURE_PAY);
        m.put("com.oplus.pantanal.ums", Settings.KEY_TARGET_SG);
        m.put("com.oplus.gleanerservice", Settings.KEY_TARGET_SG);
        m.put("com.heytap.accessory", Settings.KEY_TARGET_SG);
        m.put("com.oplus.thirdkit", Settings.KEY_TARGET_SG);
        m.put("com.coloros.ocs.opencapabilityservice", Settings.KEY_TARGET_SG);
        m.put("com.oplus.subsys", Settings.KEY_TARGET_SG);
        TARGETS = Collections.unmodifiableMap(m);
    }

    private static final long REFRESH_INTERVAL_MS = 2000L;
    private static final long[] FAIL_BACKOFF_MS = {5_000L, 15_000L, 30_000L, 60_000L};
    private static final long WARN_THROTTLE_MS = 60_000L;

    private static volatile boolean enabled = true;
    private static volatile Set<String> blacklist = Collections.emptySet();
    private static volatile Map<String, Boolean> targetEnabled = Collections.emptyMap();
    private static volatile long lastLoadMs = 0L;
    private static volatile int consecutiveFailures = 0;
    private static volatile long lastWarnMs = 0L;
    private static volatile boolean loadedOnce = false;

    private PackageHideConfig() {}

    static boolean isTarget(String pkg) {
        return pkg != null && TARGETS.containsKey(pkg);
    }

    /** True when package-hide master switch and target toggle are enabled (unified risk filter check). */
    static boolean isEnabledFor(String callerPkg) {
        try {
            if (!isTarget(callerPkg)) return false;
            refresh(currentApp());
            if (!loadedOnce || !enabled) return false;
            String key = TARGETS.get(callerPkg);
            Boolean tOn = key != null ? targetEnabled.get(key) : null;
            return tOn == null || tOn;
        } catch (Throwable ignore) {
            return false;
        }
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
        long waitMs = consecutiveFailures == 0
                ? REFRESH_INTERVAL_MS
                : FAIL_BACKOFF_MS[Math.min(consecutiveFailures - 1, FAIL_BACKOFF_MS.length - 1)];
        if (lastLoadMs > 0L && now - lastLoadMs < waitMs) return;
        lastLoadMs = now;

        // Property kill-switch / optional override.
        String pOverride = readProp("debug.normsg.pkghide");
        if ("0".equals(pOverride) || "false".equalsIgnoreCase(pOverride)) {
            enabled = false;
            consecutiveFailures = 0;
            loadedOnce = true;
            return;
        }

        // 1) Primary source: ConfigProvider IPC.
        Context app = ctx != null ? ctx : currentApp();
        if (app != null) {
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
                    consecutiveFailures = 0;
                    loadedOnce = true;
                    return;
                }
                consecutiveFailures++;
                warnThrottled(now, "PkgHide ConfigProvider returned empty (fail #" + consecutiveFailures + ")");
            } catch (Throwable t) {
                consecutiveFailures++;
                warnThrottled(now, "PkgHide ConfigProvider failed (fail #" + consecutiveFailures + "): " + t);
            }
        }

        // 2) Fallback A: XSharedPreferences (works on LSPosed New XSharedPreferences even if provider is blocked).
        try {
            XSharedPreferences xsp = new XSharedPreferences(Settings.PKG, Settings.PREFS);
            xsp.reload();
            if (xsp.getFile() != null && xsp.getFile().canRead()) {
                enabled = xsp.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true);
                blacklist = Collections.unmodifiableSet(
                        CapturedRiskStore.parseBlacklist(xsp.getString(Settings.KEY_PKG_HIDE_BLACKLIST, "")));
                Map<String, Boolean> t = new LinkedHashMap<>();
                for (String key : TARGETS.values()) {
                    t.put(key, xsp.getBoolean(key, true));
                }
                targetEnabled = Collections.unmodifiableMap(t);
                loadedOnce = true;
                warnThrottled(now, "PkgHide <- XSharedPreferences fallback (blacklist=" + blacklist.size() + ")");
                return;
            }
        } catch (Throwable t) {
            warnThrottled(now, "PkgHide XSharedPreferences fallback failed: " + t);
        }

        // 3) Fallback B: system property blacklist (debug.normsg.blacklist) if forwarded by script.
        String pList = readProp("debug.normsg.blacklist");
        if (!pList.isEmpty()) {
            enabled = true;
            blacklist = Collections.unmodifiableSet(CapturedRiskStore.parseBlacklist(pList));
            Map<String, Boolean> t = new LinkedHashMap<>();
            for (String key : TARGETS.values()) {
                t.put(key, true);
            }
            targetEnabled = Collections.unmodifiableMap(t);
            loadedOnce = true;
            warnThrottled(now, "PkgHide <- system prop blacklist fallback (count=" + blacklist.size() + ")");
        }
    }

    private static void warnThrottled(long now, String msg) {
        if (now - lastWarnMs < WARN_THROTTLE_MS && consecutiveFailures > 1) return;
        lastWarnMs = now;
        try {
            android.util.Log.w("NormsgProbe", msg);
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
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
