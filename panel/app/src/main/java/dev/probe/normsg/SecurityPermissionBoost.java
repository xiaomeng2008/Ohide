package dev.probe.normsg;

import android.app.Activity;
import android.content.Intent;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Hooks for com.oplus.securitypermission (17.02.002) which owns 風險應用程式權限管控
 * (RiskAppsControlActivity & AppControlCenterProvider).
 *
 * Linked cleanly with BoostFlags (virusSafe / installRisk) and PackageHideConfig.
 */
final class SecurityPermissionBoost {

    private static final String TAG = "NormsgProbe";
    private static final String PKG = "com.oplus.securitypermission";
    private static final String PROVIDER =
            "com.oplusos.securitypermission.appcontrolcenter.provider.AppControlCenterProvider";
    private static final String RISK_APPS_ACTIVITY =
            "com.oplusos.securitypermission.appcontrolcenter.view.RiskAppsControlActivity";

    private static final String[] CONTROL_PREF_FILES = {
            "lift_control_apps.xml",
            "controlled_apps.xml",
            "controlled_app_info.xml"
    };

    private static final String[] CONTROL_KEYWORDS = {
            "controlled", "control", "risk", "lift", "virus", "malware", "fake", "intercept"
    };

    private static volatile long lastLogMs = 0L;
    private static Field sPrefsFileField;

    private SecurityPermissionBoost() {
    }

    static void install(ClassLoader cl) {
        hookProvider(cl);
        hookControlSharedPrefs(cl);
        hookRiskAppPreference(cl);
        hookRiskAppsActivity(cl);
    }

    private static boolean shouldFilter() {
        return BoostFlags.virusSafe()
                || BoostFlags.installRisk()
                || PackageHideConfig.isEnabledFor(PKG);
    }

    /** Hook AppControlCenterProvider query() & call(). */
    private static void hookProvider(ClassLoader cl) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(PROVIDER, cl);
        } catch (Throwable t) {
            Log.i(TAG, "SP provider skip: " + t);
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
                    if (!uriStr.isEmpty() && !matchesControlKeyword(uriStr)) return;
                    String[] proj = p.args != null && p.args.length > 1 && p.args[1] instanceof String[]
                            ? (String[]) p.args[1] : new String[0];
                    p.setResult(new MatrixCursor(proj));
                    safeXLogThrottled("SP AppControlCenterProvider.query -> empty: " + uriStr);
                }
            });
            XposedBridge.hookAllMethods(cls, "call", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String method = p.args != null && p.args.length > 0 && p.args[0] instanceof String
                            ? ((String) p.args[0]) : "";
                    String lower = method.toLowerCase(Locale.ROOT);
                    // Preserve version/metadata queries; intercept control/risk list & write methods.
                    if (lower.contains("version") || !matchesControlKeyword(lower)) return;
                    p.setResult(new Bundle());
                    safeXLogThrottled("SP AppControlCenterProvider.call -> empty: " + method);
                }
            });
            Log.i(TAG, "SP provider hooked: " + PROVIDER);
            safeXLog("SP provider hooked: " + PROVIDER);
        } catch (Throwable t) {
            Log.i(TAG, "SP provider hook failed: " + t);
        }
    }

    /**
     * R8-proof filter on SharedPreferencesImpl for lift_control_apps.xml / controlled_apps.xml /
     * controlled_app_info.xml, which store the exact rows shown in RiskAppsControlActivity.
     */
    private static void hookControlSharedPrefs(ClassLoader cl) {
        Class<?> impl;
        try {
            impl = XposedHelpers.findClass("android.app.SharedPreferencesImpl", cl);
            sPrefsFileField = impl.getDeclaredField("mFile");
            sPrefsFileField.setAccessible(true);
        } catch (Throwable t) {
            Log.i(TAG, "SP prefs hook skip: " + t);
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(impl, "getAll", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String name = prefFileName(p.thisObject);
                    if (name == null) return;
                    p.setResult(Collections.emptyMap());
                    safeXLogThrottled("SP prefs getAll -> empty: " + name);
                }
            });
            XposedHelpers.findAndHookMethod(impl, "contains", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String name = prefFileName(p.thisObject);
                    if (name == null) return;
                    p.setResult(false);
                    safeXLogThrottled("SP prefs contains -> false: " + name);
                }
            });
            XposedHelpers.findAndHookMethod(impl, "getString", String.class, String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String name = prefFileName(p.thisObject);
                    if (name == null) return;
                    p.setResult(p.args != null && p.args.length > 1 ? p.args[1] : null);
                    safeXLogThrottled("SP prefs getString -> def: " + name);
                }
            });
            XposedHelpers.findAndHookMethod(impl, "getStringSet", String.class, java.util.Set.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    String name = prefFileName(p.thisObject);
                    if (name == null) return;
                    p.setResult(Collections.emptySet());
                    safeXLogThrottled("SP prefs getStringSet -> empty: " + name);
                }
            });
            Log.i(TAG, "SP control prefs hooked");
            safeXLog("SP control prefs hooked");
        } catch (Throwable t) {
            Log.i(TAG, "SP prefs hook failed: " + t);
        }
    }

    /** Hide RiskAppPreference rows cleanly in RiskAppsControlActivity (:ui) when filter is active. */
    private static void hookRiskAppPreference(ClassLoader cl) {
        final String prefClsName = "com.oplusos.securitypermission.appcontrolcenter.widget.RiskAppPreference";
        try {
            final Class<?> riskPref = XposedHelpers.findClass(prefClsName, cl);
            Class<?> pg = XposedHelpers.findClass("androidx.preference.PreferenceGroup", cl);
            XposedBridge.hookAllMethods(pg, "addPreference", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilter()) return;
                    if (p.args != null && p.args.length > 0 && p.args[0] != null
                            && riskPref.isInstance(p.args[0])) {
                        p.setResult(false);
                        safeXLogThrottled("SP RiskAppPreference suppressed");
                    }
                }
            });
            Log.i(TAG, "SP RiskAppPreference filter hooked");
            safeXLog("SP RiskAppPreference filter hooked");
        } catch (Throwable t) {
            Log.i(TAG, "SP RiskAppPreference skip: " + t);
        }
    }

    /** Diagnostic hook on RiskAppsControlActivity.onCreate(Bundle). */
    private static void hookRiskAppsActivity(ClassLoader cl) {
        try {
            Class<?> act = XposedHelpers.findClass(RISK_APPS_ACTIVITY, cl);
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
                                            CapturedRiskStore.recordFromHook((String) v, "RiskAppsControlActivity");
                                        }
                                    }
                                }
                            }
                        }
                        safeXLogThrottled("SP RiskAppsControlActivity opened action=" + action
                                + " filter=" + shouldFilter());
                    } catch (Throwable ignore) {
                    }
                }
            });
            Log.i(TAG, "SP RiskAppsControlActivity hooked: " + RISK_APPS_ACTIVITY);
            safeXLog("SP RiskAppsControlActivity hooked: " + RISK_APPS_ACTIVITY);
        } catch (Throwable t) {
            Log.i(TAG, "SP RiskAppsControlActivity skip: " + t);
        }
    }

    private static String prefFileName(Object prefsObj) {
        try {
            if (sPrefsFileField == null || prefsObj == null) return null;
            Object f = sPrefsFileField.get(prefsObj);
            if (!(f instanceof File)) return null;
            String n = ((File) f).getName();
            for (String target : CONTROL_PREF_FILES) {
                if (target.equals(n)) return n;
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    private static boolean matchesControlKeyword(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String kw : CONTROL_KEYWORDS) {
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
