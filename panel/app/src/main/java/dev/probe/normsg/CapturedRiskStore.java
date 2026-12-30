package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import de.robv.android.xposed.XposedBridge;

/**
 * Manages captured risk package records and the user-controlled hide blacklist.
 * Compatible with ContentProvider IPC and safe against any missing/corrupt prefs.
 */
public final class CapturedRiskStore {

    private static final String TAG = "NormsgProbe";
    private static final int MAX_CAPTURED = 100;
    private static final long[] REPORT_BACKOFF_MS = {5_000L, 15_000L, 60_000L, 120_000L};
    private static final long REPORT_WARN_THROTTLE_MS = 60_000L;
    private static volatile long lastReportFailMs = 0L;
    private static volatile int reportFailCount = 0;
    private static volatile long lastReportWarnMs = 0L;
    private static final Pattern PKG_PATTERN =
            Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$");

    public static final class CapturedItem {
        public final String pkg;
        public final String source;
        public final long ts;

        public CapturedItem(String pkg, String source, long ts) {
            this.pkg = pkg;
            this.source = source;
            this.ts = ts;
        }
    }

    private CapturedRiskStore() {}

    public static boolean isValidPackageName(String pkg) {
        if (pkg == null) return false;
        String s = pkg.trim();
        if (s.isEmpty() || !PKG_PATTERN.matcher(s).matches()) return false;
        if (s.contains(".permission.") || s.startsWith("permission.")) return false;
        if (s.startsWith("android.intent.")
                || s.startsWith("android.os.")
                || s.startsWith("android.provider.")
                || s.startsWith("android.settings.")
                || s.startsWith("com.oplus.permission.")
                || s.startsWith("com.coloros.permission.")) {
            return false;
        }
        return true;
    }

    /**
     * Hard protection: never hide android, self, caller, or any system package.
     * On any lookup error, fails safe only for well-known system prefixes.
     */
    public static boolean isProtectedPackage(Context ctx, String pkg, String callerPkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if ("android".equals(pkg) || Settings.PKG.equals(pkg)) return true;
        if (callerPkg != null && callerPkg.equals(pkg)) return true;

        if (ctx != null) {
            try {
                ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
                int flags = ai.flags;
                if ((flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) {
                    return true;
                }
                return false;
            } catch (Throwable ignore) {
                // Fall through to prefix check when package is not installed or lookup fails.
            }
        }
        return pkg.startsWith("com.android.")
                || pkg.startsWith("com.oplus.")
                || pkg.startsWith("com.coloros.")
                || pkg.startsWith("com.heytap.")
                || pkg.startsWith("android.");
    }

    public static Set<String> parseBlacklist(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String[] parts = raw.split("[,\\n\\r;\\s]+");
        for (String p : parts) {
            String trimmed = p.trim();
            if (isValidPackageName(trimmed)
                    && !"android".equals(trimmed)
                    && !Settings.PKG.equals(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    public static String serializeBlacklist(Set<String> set) {
        if (set == null || set.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    public static List<String> getBlacklist(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        try {
            String raw = Settings.of(ctx).getString(Settings.KEY_PKG_HIDE_BLACKLIST, "");
            return new ArrayList<>(parseBlacklist(raw));
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    public static synchronized boolean addToBlacklist(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return false;
        String clean = pkg.trim();
        if (!isValidPackageName(clean)) return false;
        if (isProtectedPackage(ctx, clean, null)) return false;
        try {
            SharedPreferences p = Settings.of(ctx);
            Set<String> set = parseBlacklist(p.getString(Settings.KEY_PKG_HIDE_BLACKLIST, ""));
            boolean added = set.add(clean);
            if (added) {
                p.edit().putString(Settings.KEY_PKG_HIDE_BLACKLIST, serializeBlacklist(set)).apply();
            }
            return added;
        } catch (Throwable t) {
            Log.w(TAG, "addToBlacklist failed: " + t);
            return false;
        }
    }

    public static synchronized boolean removeFromBlacklist(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return false;
        try {
            SharedPreferences p = Settings.of(ctx);
            Set<String> set = parseBlacklist(p.getString(Settings.KEY_PKG_HIDE_BLACKLIST, ""));
            boolean removed = set.remove(pkg.trim());
            if (removed) {
                p.edit().putString(Settings.KEY_PKG_HIDE_BLACKLIST, serializeBlacklist(set)).apply();
            }
            return removed;
        } catch (Throwable t) {
            Log.w(TAG, "removeFromBlacklist failed: " + t);
            return false;
        }
    }

    public static List<CapturedItem> getCaptured(Context ctx) {
        List<CapturedItem> list = new ArrayList<>();
        if (ctx == null) return list;
        try {
            String raw = Settings.of(ctx).getString(Settings.KEY_PKG_HIDE_CAPTURED, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("pkg", "");
                if (!isValidPackageName(pkg)) continue;
                String source = o.optString("source", "unknown");
                long ts = o.optLong("ts", 0L);
                list.add(new CapturedItem(pkg, source, ts));
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static synchronized void clearCaptured(Context ctx) {
        if (ctx == null) return;
        try {
            Settings.of(ctx).edit().putString(Settings.KEY_PKG_HIDE_CAPTURED, "[]").apply();
        } catch (Throwable ignore) {
        }
    }

    public static synchronized void recordCaptured(Context ctx, String pkg, String source) {
        if (ctx == null || pkg == null) return;
        String clean = pkg.trim();
        if (!isValidPackageName(clean)) return;
        if ("android".equals(clean) || Settings.PKG.equals(clean)) return;
        try {
            SharedPreferences p = Settings.of(ctx);
            List<CapturedItem> current = getCaptured(ctx);
            List<CapturedItem> updated = new ArrayList<>();
            updated.add(new CapturedItem(clean, source == null ? "unknown" : source, System.currentTimeMillis()));
            for (CapturedItem item : current) {
                if (clean.equals(item.pkg)) continue;
                updated.add(item);
                if (updated.size() >= MAX_CAPTURED) break;
            }
            JSONArray arr = new JSONArray();
            for (CapturedItem item : updated) {
                JSONObject o = new JSONObject();
                o.put("pkg", item.pkg);
                o.put("source", item.source);
                o.put("ts", item.ts);
                arr.put(o);
            }
            p.edit().putString(Settings.KEY_PKG_HIDE_CAPTURED, arr.toString()).apply();

            boolean autoAdd = p.getBoolean(Settings.KEY_PKG_HIDE_AUTO_ADD, false);
            if (autoAdd && !isProtectedPackage(ctx, clean, null)) {
                addToBlacklist(ctx, clean);
            }
        } catch (Throwable t) {
            Log.w(TAG, "recordCaptured failed: " + t);
        }
    }

    /** Best-effort IPC from hooked process to ConfigProvider with backoff; never throws. */
    public static void recordFromHook(String pkg, String source) {
        if (!isValidPackageName(pkg)) return;
        if ("android".equals(pkg) || Settings.PKG.equals(pkg)) return;
        long now = System.currentTimeMillis();
        if (reportFailCount > 0) {
            long waitMs = REPORT_BACKOFF_MS[Math.min(reportFailCount - 1, REPORT_BACKOFF_MS.length - 1)];
            if (now - lastReportFailMs < waitMs) return;
        }
        try {
            Context ctx = currentApp();
            if (ctx == null) return;
            Bundle extras = new Bundle();
            extras.putString("pkg", pkg.trim());
            extras.putString("source", source == null ? "hook" : source);
            Bundle res = ctx.getContentResolver().call(
                    Uri.parse("content://" + ConfigProvider.AUTHORITY),
                    ConfigProvider.METHOD_REPORT_RISK,
                    pkg.trim(),
                    extras);
            if (res != null && res.getBoolean("ok", false)) {
                reportFailCount = 0;
            } else {
                recordReportFailure(now, "report_risk returned null/false");
            }
        } catch (Throwable t) {
            recordReportFailure(now, "report_risk provider failed: " + t);
        }
    }

    private static void recordReportFailure(long now, String msg) {
        lastReportFailMs = now;
        reportFailCount++;
        if (now - lastReportWarnMs < REPORT_WARN_THROTTLE_MS && reportFailCount > 1) return;
        lastReportWarnMs = now;
        try {
            Log.w(TAG, msg + " (fail #" + reportFailCount + ")");
            XposedBridge.log("NormsgProbe: " + msg + " (fail #" + reportFailCount + ")");
        } catch (Throwable ignore) {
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
