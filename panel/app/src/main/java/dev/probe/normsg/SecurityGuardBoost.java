package dev.probe.normsg;

import android.app.Activity;
import android.content.Intent;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Defensive hooks for com.coloros.securityguard (17.8.0) risk query providers and PermissionGuideActivity.
 * Returns empty results only for risk/virus/fake-app queries when virusSafe/installRisk/PackageHideConfig applies.
 */
final class SecurityGuardBoost {

    private static final String TAG = "NormsgProbe";

    private static final String[] PROVIDER_CANDIDATES = {
            "com.oplus.securityguard.pvm.PvmContentProvider",
            "com.oplus.securityguard.database.SecurityGuardProvider",
            "com.oplus.securityguard.data.SecurityEventProvider"
    };

    private static final String PERMISSION_GUIDE_ACTIVITY = "com.oplus.securityguard.views.PermissionGuideActivity";

    private static final String[] RISK_KEYWORDS = {
            "risk", "virus", "malware", "fake", "danger", "unsafe", "trojan", "suspicious", "event", "intercept", "warn", "alert"
    };

    private static volatile long lastLogMs = 0L;

    private SecurityGuardBoost() {
    }

    static void install(ClassLoader cl) {
        for (String clsName : PROVIDER_CANDIDATES) {
            hookProvider(cl, clsName);
        }
        hookPermissionGuide(cl);
    }

    private static boolean shouldFilter() {
        return BoostFlags.virusSafe()
                || BoostFlags.installRisk()
                || PackageHideConfig.isEnabledFor("com.coloros.securityguard");
    }

    private static void hookProvider(ClassLoader cl, final String clsName) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(clsName, cl);
        } catch (Throwable t) {
            Log.i(TAG, "SG skip " + clsName + ": " + t);
            return;
        }
        try {
            XposedBridge.hookAllMethods(cls, "query", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    Uri uri = p.args != null && p.args.length > 0 && p.args[0] instanceof Uri
                            ? (Uri) p.args[0] : null;
                    String uriStr = uri != null ? uri.toString().toLowerCase(Locale.ROOT) : "";
                    if (!matchesAny(uriStr, RISK_KEYWORDS)) return;
                    String[] proj = p.args.length > 1 && p.args[1] instanceof String[]
                            ? (String[]) p.args[1] : new String[0];
                    p.setResult(new MatrixCursor(proj));
                    safeXLogThrottled("SG query -> empty cursor: " + uriStr);
                }
            });
            XposedBridge.hookAllMethods(cls, "call", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String method = p.args != null && p.args.length > 0 && p.args[0] instanceof String
                            ? ((String) p.args[0]).toLowerCase(Locale.ROOT) : "";
                    if (!matchesAny(method, RISK_KEYWORDS)) return;
                    p.setResult(new Bundle());
                    safeXLogThrottled("SG call -> empty bundle: " + method);
                }
            });
            Log.i(TAG, "SG provider hooked: " + clsName);
            safeXLog("SG provider hooked: " + clsName);
        } catch (Throwable t) {
            Log.i(TAG, "SG provider hook failed on " + clsName + ": " + t);
        }
    }

    /** Diagnostic hook for PermissionGuideActivity (moved from PhoneManagerBoost). */
    private static void hookPermissionGuide(ClassLoader cl) {
        try {
            Class<?> act = XposedHelpers.findClass(PERMISSION_GUIDE_ACTIVITY, cl);
            XposedHelpers.findAndHookMethod(act, "onCreate", Bundle.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        String action = null;
                        if (p.thisObject instanceof Activity) {
                            Intent it = ((Activity) p.thisObject).getIntent();
                            if (it != null) {
                                action = it.getAction();
                                Bundle ex = it.getExtras();
                                if (ex != null) {
                                    for (String k : ex.keySet()) {
                                        Object v = ex.get(k);
                                        if (v instanceof String && CapturedRiskStore.isValidPackageName((String) v)) {
                                            CapturedRiskStore.recordFromHook((String) v, "PermissionGuideActivity");
                                        }
                                    }
                                }
                            }
                        }
                        safeXLogThrottled("SG perm guide opened: " + PERMISSION_GUIDE_ACTIVITY + " action=" + action);
                    } catch (Throwable ignore) {
                    }
                }
            });
            Log.i(TAG, "SG perm guide hooked: " + PERMISSION_GUIDE_ACTIVITY);
            safeXLog("SG perm guide hooked: " + PERMISSION_GUIDE_ACTIVITY);
        } catch (Throwable t) {
            Log.i(TAG, "SG perm guide skip " + PERMISSION_GUIDE_ACTIVITY + ": " + t);
        }
    }

    private static boolean matchesAny(String text, String[] keywords) {
        if (text == null || text.isEmpty()) return false;
        for (String kw : keywords) {
            if (text.contains(kw)) return true;
        }
        return false;
    }

    private static void safeXLogThrottled(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastLogMs < 15_000L) return;
        lastLogMs = now;
        safeXLog(msg);
    }

    private static void safeXLog(String msg) {
        try {
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
        }
    }
}
