package dev.probe.normsg;

import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import org.json.JSONArray;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Phone manager's own scan result: the circle is always 100 and the virus pages never report a hit.
 *
 * Targets are the named 17.12.x classes. The main score's holder ({@code vo5}) is obfuscated and
 * version specific; if its name changes the circle hook still forces the displayed score.
 */
final class PhoneManagerBoost {

    private static final String TAG = "NormsgProbe";
    private static final String SCAN_CIRCLE = "com.oplus.phonemanager.common.view.ScanCircleView";
    private static final String VIRUS_VM = "com.oplus.phonemanager.virusdetect.viewmodel.VirusScanViewModel";
    private static final String VIRUS_REPO = "com.oplus.phonemanager.virusdetect.database.repository.a";
    private static final String RISK_DETECT = "com.oplus.phonemanager.virusdetect.provider.RiskDetectDataProvider";
    private static final String VIRUS_CONTENT_PROVIDER = "com.oplus.phonemanager.common.provider.VirusContentProvider";
    private static final String RISK_DATA_INTERNAL_PROVIDER = "com.oplus.phonemanager.virusdetect.provider.RiskDataInternalProvider";
    private static final String APP_RISK_PKG_PROVIDER = "com.oplus.phonemanager.virusdetect.provider.AppRiskPackageProvider";
    /** Authority com.oplus.phonemanager.RiskAppTipsCardProvider is backed by TipsCardProvider (PM 17.12.1). */
    private static final String RISK_APP_TIPS_CARD_PROVIDER = "com.oplus.phonemanager.seeding.TipsCardProvider";
    /** Authority com.oplus.phonemanager.GrayProductProvider serves riskApps to SecurityPermission. */
    private static final String GRAY_PRODUCT_PROVIDER = "com.oplus.phonemanager.grayproduct.data.GrayProductProvider";
    private static final String[] GRAY_RISK_APPS_DEFAULT_COLS = {
            "pkg_name", "risk_name", "risk_desc", "risk_level", "risk_allowed"
    };
    private static volatile long lastGrayLogMs = 0L;
    private static final String RISK_APP_TIPS_ACTIVITY = "com.oplus.phonemanager.virusdetect.riskapptips.RiskAppTipsActivity";
    private static final String RT_MONITOR = "com.oplus.phonemanager.virusdetect.receiver.RealTimeMonitorReceiver";
    private static final String[] PERM_GUIDE_CANDIDATES = {
            "com.oplus.phonemanager.virusdetect.ui.RiskPermissionControlActivity",
            "com.oplus.phonemanager.virusdetect.ui.RiskAppPermissionActivity"
    };
    private static final String[] TIPS_KEYWORDS = {
            "risk", "virus", "malware", "fake", "danger", "unsafe", "tip", "alert", "warn", "list", "count"
    };
    private static volatile long lastTipsLogMs = 0L;

    private PhoneManagerBoost() {
    }

    static void install(ClassLoader cl) {
        hookScoreCircle(cl);
        hookMainScoreAdd(cl);
        hookVirusCounts(cl);
        hookVirusRepoLists(cl);
        hookVirusViewModel(cl);
        hookVirusProviders(cl);
        hookRiskAppTipsCardProvider(cl);
        hookGrayProductProvider(cl);
        hookRiskAppTipsActivity(cl);
        hookInstallRisk(cl);
        hookRealTimeInstallScan(cl);
        hookPermissionGuide(cl);
        silenceAntiFraudReport(cl);
    }

    /**
     * ScanCircleView.m(int score, boolean animate, Long delay, boolean ...) draws the score.
     * Forcing the first argument covers both the main 手机管家 score and the virus scan circle.
     */
    private static void hookScoreCircle(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(SCAN_CIRCLE, cl, "m",
                    int.class, boolean.class, Long.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!BoostFlags.fullScore()) return;
                            p.args[0] = 100;
                        }
                    });
            Log.i(TAG, "PM score circle -> 100 hooked");
        } catch (Throwable t) {
            Log.i(TAG, "PM score circle skip: " + t);
        }
    }

    /** vo5.k(int) adds a negative module score to the displayed total; zero it so the total stays 100. */
    private static void hookMainScoreAdd(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("vo5", cl, "k", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!BoostFlags.fullScore()) return;
                    p.args[0] = 0;
                }
            });
            Log.i(TAG, "PM main score add -> 0 hooked");
        } catch (Throwable t) {
            Log.i(TAG, "PM main score add skip: " + t);
        }
    }

    /** Repository counts g()/h()/i() drive the virus card and the virus scan header. */
    private static void hookVirusCounts(ClassLoader cl) {
        for (String name : new String[]{"g", "h", "i"}) {
            try {
                XposedHelpers.findAndHookMethod(VIRUS_REPO, cl, name, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (!BoostFlags.virusSafe()) return;
                        p.setResult(0);
                    }
                });
                Log.i(TAG, "PM virus repo #" + name + " -> 0 hooked");
            } catch (Throwable t) {
                Log.i(TAG, "PM virus repo #" + name + " skip: " + t);
            }
        }
    }

    /**
     * Resilient signature-based hook for list/map-returning methods on the virus repository.
     * Covers home card subtitles and risk-app permission lists even if R8 renames methods.
     */
    private static void hookVirusRepoLists(ClassLoader cl) {
        try {
            Class<?> repo = XposedHelpers.findClass(VIRUS_REPO, cl);
            int n = 0;
            for (Method m : repo.getDeclaredMethods()) {
                if (m.getParameterCount() != 0) continue;
                Class<?> rt = m.getReturnType();
                if (!List.class.isAssignableFrom(rt) && !Map.class.isAssignableFrom(rt)) continue;
                final Class<?> retType = rt;
                final String label = "repo#" + m.getName();
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (!BoostFlags.virusSafe()) return;
                        p.setResult(emptyCollectionFor(retType));
                    }
                });
                n++;
                safeXLog("PM virus " + label + " -> empty collection hooked");
            }
            Log.i(TAG, "PM virus repo list methods hooked: " + n);
        } catch (Throwable t) {
            Log.i(TAG, "PM virus repo lists skip: " + t);
        }
    }

    /** Hook VirusContentProvider / RiskDataInternalProvider / AppRiskPackageProvider query & call. */
    private static void hookVirusProviders(ClassLoader cl) {
        for (final String clsName : new String[]{
                VIRUS_CONTENT_PROVIDER,
                RISK_DATA_INTERNAL_PROVIDER,
                APP_RISK_PKG_PROVIDER}) {
            Class<?> cls;
            try {
                cls = XposedHelpers.findClass(clsName, cl);
            } catch (Throwable t) {
                Log.i(TAG, "PM provider skip " + clsName + ": " + t);
                continue;
            }
            try {
                XposedBridge.hookAllMethods(cls, "query", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!shouldFilterPmRisk()) return;
                        String[] proj = p.args != null && p.args.length > 1 && p.args[1] instanceof String[]
                                ? (String[]) p.args[1] : new String[0];
                        p.setResult(new MatrixCursor(proj));
                    }
                });
                XposedBridge.hookAllMethods(cls, "call", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!shouldFilterPmRisk()) return;
                        String method = p.args != null && p.args.length > 0 && p.args[0] instanceof String
                                ? ((String) p.args[0]).toLowerCase(Locale.ROOT) : "";
                        if (method.contains("risk") || method.contains("virus") || method.contains("fake")
                                || method.contains("list") || method.contains("count")) {
                            p.setResult(new Bundle());
                        }
                    }
                });
                Log.i(TAG, "PM provider hooked: " + clsName);
                safeXLog("PM provider hooked: " + clsName);
            } catch (Throwable t) {
                Log.i(TAG, "PM provider hook failed " + clsName + ": " + t);
            }
        }
    }

    /**
     * Hook RiskAppTipsCardProvider (class: com.oplus.phonemanager.seeding.TipsCardProvider).
     * Returns an empty cursor / bundle when risk/virusSafe/PackageHideConfig applies.
     */
    private static void hookRiskAppTipsCardProvider(ClassLoader cl) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(RISK_APP_TIPS_CARD_PROVIDER, cl);
        } catch (Throwable t) {
            Log.i(TAG, "PM RiskAppTipsCardProvider skip: " + t);
            return;
        }
        try {
            XposedBridge.hookAllMethods(cls, "query", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilterPmRisk()) return;
                    Uri uri = p.args != null && p.args.length > 0 && p.args[0] instanceof Uri
                            ? (Uri) p.args[0] : null;
                    String uriStr = uri != null ? uri.toString().toLowerCase(Locale.ROOT) : "";
                    if (!uriStr.isEmpty() && !matchesTipsKeyword(uriStr)) return;
                    String[] proj = p.args != null && p.args.length > 1 && p.args[1] instanceof String[]
                            ? (String[]) p.args[1] : new String[0];
                    p.setResult(new MatrixCursor(proj));
                    safeXLogThrottled("PM RiskAppTipsCardProvider.query -> empty: " + uriStr);
                }
            });
            XposedBridge.hookAllMethods(cls, "call", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!shouldFilterPmRisk()) return;
                    String method = p.args != null && p.args.length > 0 && p.args[0] instanceof String
                            ? ((String) p.args[0]).toLowerCase(Locale.ROOT) : "";
                    if (!matchesTipsKeyword(method)) return;
                    p.setResult(new Bundle());
                    safeXLogThrottled("PM RiskAppTipsCardProvider.call -> empty: " + method);
                }
            });
            Log.i(TAG, "PM RiskAppTipsCardProvider hooked: " + RISK_APP_TIPS_CARD_PROVIDER);
            safeXLog("PM RiskAppTipsCardProvider hooked: " + RISK_APP_TIPS_CARD_PROVIDER);
        } catch (Throwable t) {
            Log.i(TAG, "PM RiskAppTipsCardProvider hook failed: " + t);
        }
    }

    /**
     * Hook GrayProductProvider (content://com.oplus.phonemanager.GrayProductProvider/riskApps).
     * Returns an empty MatrixCursor preserving projection (or default riskApps columns) when
     * shouldFilterPmRisk() applies. Hooks both query() and queryInternal() defensively.
     */
    private static void hookGrayProductProvider(ClassLoader cl) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(GRAY_PRODUCT_PROVIDER, cl);
        } catch (Throwable t) {
            Log.i(TAG, "PM GrayProductProvider skip: " + t);
            return;
        }
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof Uri)) return;
                if (!shouldFilterPmRisk()) return;
                String uriStr = ((Uri) p.args[0]).toString().toLowerCase(Locale.ROOT);
                if (!uriStr.contains("riskapps")) return;
                String[] proj = p.args.length > 1 && p.args[1] instanceof String[] && ((String[]) p.args[1]).length > 0
                        ? (String[]) p.args[1] : GRAY_RISK_APPS_DEFAULT_COLS;
                p.setResult(new MatrixCursor(proj));
                long now = System.currentTimeMillis();
                if (now - lastGrayLogMs >= 15_000L) {
                    lastGrayLogMs = now;
                    safeXLog("PM GrayProductProvider.riskApps -> empty cursor");
                }
            }
        };
        int hooked = 0;
        for (String methodName : new String[]{"query", "queryInternal"}) {
            try {
                hooked += XposedBridge.hookAllMethods(cls, methodName, hook).size();
            } catch (Throwable t) {
                Log.i(TAG, "PM GrayProductProvider." + methodName + " hook skip: " + t);
            }
        }
        Log.i(TAG, "PM GrayProductProvider hooked (" + hooked + " methods): " + GRAY_PRODUCT_PROVIDER);
        safeXLog("PM GrayProductProvider hooked (" + hooked + " methods): " + GRAY_PRODUCT_PROVIDER);
    }

    /** Safe diagnostic & interception hook on RiskAppTipsActivity (PM 17.12.1). */
    private static void hookRiskAppTipsActivity(ClassLoader cl) {
        try {
            Class<?> act = XposedHelpers.findClass(RISK_APP_TIPS_ACTIVITY, cl);
            XposedHelpers.findAndHookMethod(act, "onCreate", Bundle.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!(p.thisObject instanceof android.app.Activity)) return;
                        android.app.Activity a = (android.app.Activity) p.thisObject;
                        android.content.Intent it = a.getIntent();
                        String action = it != null ? it.getAction() : null;
                        Bundle ex = it != null ? it.getExtras() : null;
                        if (ex != null) {
                            for (String k : ex.keySet()) {
                                Object v = ex.get(k);
                                if (v instanceof String && CapturedRiskStore.isValidPackageName((String) v)) {
                                    CapturedRiskStore.recordFromHook((String) v, "RiskAppTipsActivity");
                                }
                            }
                        }
                        boolean intercept = shouldFilterPmRisk();
                        safeXLogThrottled("PM RiskAppTipsActivity onCreate action=" + action
                                + " intercept=" + intercept);
                        if (intercept && !a.isFinishing()) {
                            a.finish();
                        }
                    } catch (Throwable t) {
                        Log.i(TAG, "PM RiskAppTipsActivity hook err: " + t);
                    }
                }
            });
            Log.i(TAG, "PM RiskAppTipsActivity hooked: " + RISK_APP_TIPS_ACTIVITY);
            safeXLog("PM RiskAppTipsActivity hooked: " + RISK_APP_TIPS_ACTIVITY);
        } catch (Throwable t) {
            Log.i(TAG, "PM RiskAppTipsActivity skip: " + t);
        }
    }

    private static boolean matchesTipsKeyword(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String kw : TIPS_KEYWORDS) {
            if (text.contains(kw)) return true;
        }
        return false;
    }

    private static void safeXLogThrottled(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastTipsLogMs < 15_000L) return;
        lastTipsLogMs = now;
        safeXLog(msg);
    }

    private static boolean shouldFilterPmRisk() {
        return BoostFlags.virusSafe()
                || BoostFlags.installRisk()
                || PackageHideConfig.isEnabledFor("com.coloros.phonemanager");
    }

    /** Diagnostic/defensive hook for risk permission control guide activities if present. */
    private static void hookPermissionGuide(ClassLoader cl) {
        for (final String clsName : PERM_GUIDE_CANDIDATES) {
            try {
                Class<?> act = XposedHelpers.findClass(clsName, cl);
                XposedHelpers.findAndHookMethod(act, "onCreate", Bundle.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        safeXLog("PM perm guide opened: " + clsName);
                    }
                });
                safeXLog("PM perm guide hooked: " + clsName);
            } catch (Throwable t) {
                Log.i(TAG, "PM perm guide skip " + clsName);
            }
        }
    }

    private static Object emptyCollectionFor(Class<?> rt) {
        if (CopyOnWriteArrayList.class.isAssignableFrom(rt)) return new CopyOnWriteArrayList<>();
        if (ArrayList.class.isAssignableFrom(rt)) return new ArrayList<>();
        if (List.class.isAssignableFrom(rt)) return Collections.emptyList();
        if (Map.class.isAssignableFrom(rt)) return Collections.emptyMap();
        return null;
    }

    private static void safeXLog(String msg) {
        try {
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
        }
    }

    /** Empty the virus result lists and zero the view model's counts. */
    private static void hookVirusViewModel(ClassLoader cl) {
        for (String name : new String[]{"r", "n"}) {
            try {
                XposedHelpers.findAndHookMethod(VIRUS_VM, cl, name, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (!BoostFlags.virusSafe()) return;
                        p.setResult(0);
                    }
                });
            } catch (Throwable t) {
                Log.i(TAG, "PM virus vm #" + name + " skip: " + t);
            }
        }
        hookEmptyList("s", CopyOnWriteArrayList.class, cl);
        hookEmptyList("m", CopyOnWriteArrayList.class, cl);
        hookEmptyList("o", ArrayList.class, cl);
    }

    private static void hookEmptyList(String name, Class<?> type, ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(VIRUS_VM, cl, name, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (!BoostFlags.virusSafe()) return;
                    try {
                        p.setResult(type.getDeclaredConstructor().newInstance());
                    } catch (Throwable t) {
                        Log.i(TAG, "PM virus vm #" + name + " result: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            Log.i(TAG, "PM virus vm #" + name + " skip: " + t);
        }
    }

    /**
     * 安装时系统会查询 RiskDetectDataProvider 的 getEnvInstallAppRiskResult；这个结果由本地病毒库
     * 和 TEE/云端风险数组组成。把三个风险数组入口都清空，安装时就不会出现“风险应用”。
     */
    private static void hookInstallRisk(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(RISK_DETECT, cl, "getRiskArrayFromVirusList",
                    List.class, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            recordRiskList(p.args.length > 0 ? p.args[0] : null, "RiskDetectDataProvider");
                            if (!BoostFlags.installRisk()) return;
                            p.setResult(new JSONArray());
                        }
                    });
            XposedHelpers.findAndHookMethod(RISK_DETECT, cl, "getRiskJsonArrayFromTypeMap",
                    Map.class, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            recordRiskMap(p.args.length > 0 ? p.args[0] : null, "RiskDetectDataProvider");
                            if (!BoostFlags.installRisk()) return;
                            p.setResult(new JSONArray());
                        }
                    });
            Class<?> teeResult = XposedHelpers.findClass("gk5", cl);
            XposedHelpers.findAndHookMethod(RISK_DETECT, cl, "getRiskArrayFromTeeData",
                    List.class, teeResult, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            recordRiskList(p.args.length > 0 ? p.args[0] : null, "RiskDetectDataProvider");
                            if (!BoostFlags.installRisk()) return;
                            p.setResult(new JSONArray());
                        }
                    });
            Log.i(TAG, "PM install risk arrays -> empty hooked");
        } catch (Throwable t) {
            Log.i(TAG, "PM install risk arrays skip: " + t);
        }
    }

    /**
     * 安装完成后 RealTimeMonitorReceiver 会把新包加入实时扫描队列；病毒安全开关打开时直接不排队，
     * 避免安装完成后还被识别成风险应用。手动“病毒查杀”仍走 VirusScanViewModel 的空结果。
     */
    private static void hookRealTimeInstallScan(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(RT_MONITOR, cl, "a",
                    android.content.Context.class, String.class, boolean.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (p.args.length > 1 && p.args[1] instanceof String) {
                                String pkg = (String) p.args[1];
                                if (CapturedRiskStore.isValidPackageName(pkg)) {
                                    CapturedRiskStore.recordFromHook(pkg, "RealTimeMonitorReceiver");
                                }
                            }
                            if (!BoostFlags.installRisk()) return;
                            p.setResult(null);
                            Log.i(TAG, "PM realtime install scan skipped");
                        }
                    });
            Log.i(TAG, "PM realtime install scan hook ready");
        } catch (Throwable t) {
            Log.i(TAG, "PM realtime install scan skip: " + t);
        }
    }

    private static void recordRiskList(Object arg, String source) {
        try {
            if (!(arg instanceof List<?>)) return;
            for (Object item : (List<?>) arg) {
                if (item instanceof String && CapturedRiskStore.isValidPackageName((String) item)) {
                    CapturedRiskStore.recordFromHook((String) item, source);
                } else if (item != null) {
                    try {
                        Object pkg = XposedHelpers.callMethod(item, "getPackageName");
                        if (pkg instanceof String && CapturedRiskStore.isValidPackageName((String) pkg)) {
                            CapturedRiskStore.recordFromHook((String) pkg, source);
                        }
                    } catch (Throwable ignore) {
                    }
                }
            }
        } catch (Throwable ignore) {
        }
    }

    private static void recordRiskMap(Object arg, String source) {
        try {
            if (!(arg instanceof Map<?, ?>)) return;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) arg).entrySet()) {
                if (e.getKey() instanceof String && CapturedRiskStore.isValidPackageName((String) e.getKey())) {
                    CapturedRiskStore.recordFromHook((String) e.getKey(), source);
                }
                recordRiskList(e.getValue(), source);
            }
        } catch (Throwable ignore) {
        }
    }

    /**
     * PM 17.12.1 renamed AiDetectStatistics / AiVoiceDetectDCSUtils to utils.a / utils.b.
     * Their static void methods are the AI anti-fraud telemetry and upload entries; silence
     * them here when 反诈事件静默 is enabled (older builds keep AntiFraud's own hooks).
     */
    private static void silenceAntiFraudReport(ClassLoader cl) {
        for (String cls : new String[]{
                "com.oplus.phonemanager.aivoicecalldetect.utils.a",
                "com.oplus.phonemanager.aivoicecalldetect.utils.b"}) {
            try {
                Class<?> c = XposedHelpers.findClass(cls, cl);
                int n = 0;
                for (Method m : c.getDeclaredMethods()) {
                    if (!Modifier.isStatic(m.getModifiers())) continue;
                    if (m.getReturnType() != void.class) continue;
                    final String label = cls.substring(cls.lastIndexOf('.') + 1) + "#" + m.getName();
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!Config.isAntiFraud()) return;
                            p.setResult(null);
                            Log.w(TAG, "AFB silence " + label);
                        }
                    });
                    n++;
                }
                Log.i(TAG, "AFB " + cls.substring(cls.lastIndexOf('.') + 1) + " -> " + n + " silenced");
            } catch (Throwable t) {
                Log.i(TAG, "AFB skip " + cls + ": " + t);
            }
        }
    }
}
