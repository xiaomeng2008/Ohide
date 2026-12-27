package dev.probe.normsg;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Filters PackageManager queries inside scoped OPPO/ColorOS security processes
 * according to the user's blacklist. Strictly fail-safe and re-entrancy guarded.
 */
final class PackageHideHook {

    private static final String TAG = "NormsgProbe";
    private static final String APM = "android.app.ApplicationPackageManager";
    private static final ThreadLocal<Boolean> IN_HOOK = new ThreadLocal<>();

    private PackageHideHook() {}

    static void install(ClassLoader cl, final String callerPkg) {
        if (!PackageHideConfig.isTarget(callerPkg)) return;
        Class<?> apm;
        try {
            apm = XposedHelpers.findClass(APM, cl);
        } catch (Throwable t) {
            Log.i(TAG, "PkgHide skip class " + APM + ": " + t);
            return;
        }

        hookList(apm, "getInstalledPackages", callerPkg, ListKind.PACKAGE_INFO);
        hookList(apm, "getInstalledApplications", callerPkg, ListKind.APP_INFO);
        hookList(apm, "queryIntentActivities", callerPkg, ListKind.RESOLVE_INFO);
        hookSingle(apm, "getPackageInfo", callerPkg);
        hookSingle(apm, "getApplicationInfo", callerPkg);
        Log.i(TAG, "PkgHide hooked for " + callerPkg);
    }

    private enum ListKind {
        PACKAGE_INFO,
        APP_INFO,
        RESOLVE_INFO
    }

    private static void hookList(Class<?> apm, String methodName, final String callerPkg, final ListKind kind) {
        try {
            XposedBridge.hookAllMethods(apm, methodName, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (Boolean.TRUE.equals(IN_HOOK.get())) return;
                    if (p.hasThrowable()) return;
                    Object res = p.getResult();
                    if (!(res instanceof List<?>)) return;
                    List<?> list = (List<?>) res;
                    if (list.isEmpty()) return;

                    IN_HOOK.set(Boolean.TRUE);
                    try {
                        Context ctx = extractContext(p.thisObject);
                        List<Object> filtered = null;
                        for (int i = 0; i < list.size(); i++) {
                            Object item = list.get(i);
                            String pkg = extractPkg(item, kind);
                            boolean hide = pkg != null && PackageHideConfig.shouldHide(ctx, callerPkg, pkg);
                            if (hide) {
                                if (filtered == null) {
                                    filtered = new ArrayList<>(list.size());
                                    for (int j = 0; j < i; j++) filtered.add(list.get(j));
                                }
                            } else if (filtered != null) {
                                filtered.add(item);
                            }
                        }
                        if (filtered != null) {
                            p.setResult(filtered);
                        }
                    } catch (Throwable ignore) {
                        // Fail-safe: leave original list untouched.
                    } finally {
                        IN_HOOK.remove();
                    }
                }
            });
        } catch (Throwable t) {
            Log.i(TAG, "PkgHide skip " + methodName + ": " + t);
        }
    }

    private static void hookSingle(Class<?> apm, String methodName, final String callerPkg) {
        try {
            XposedBridge.hookAllMethods(apm, methodName, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (Boolean.TRUE.equals(IN_HOOK.get())) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String pkg = (String) p.args[0];

                    IN_HOOK.set(Boolean.TRUE);
                    try {
                        Context ctx = extractContext(p.thisObject);
                        if (PackageHideConfig.shouldHide(ctx, callerPkg, pkg)) {
                            p.setThrowable(new PackageManager.NameNotFoundException(pkg));
                        }
                    } catch (Throwable ignore) {
                        // Fail-safe: allow original lookup to run.
                    } finally {
                        IN_HOOK.remove();
                    }
                }
            });
        } catch (Throwable t) {
            Log.i(TAG, "PkgHide skip " + methodName + ": " + t);
        }
    }

    private static String extractPkg(Object item, ListKind kind) {
        if (item == null) return null;
        switch (kind) {
            case PACKAGE_INFO:
                return item instanceof PackageInfo ? ((PackageInfo) item).packageName : null;
            case APP_INFO:
                return item instanceof ApplicationInfo ? ((ApplicationInfo) item).packageName : null;
            case RESOLVE_INFO:
                if (item instanceof ResolveInfo) {
                    ResolveInfo ri = (ResolveInfo) item;
                    if (ri.activityInfo != null) return ri.activityInfo.packageName;
                    if (ri.serviceInfo != null) return ri.serviceInfo.packageName;
                    if (ri.providerInfo != null) return ri.providerInfo.packageName;
                }
                return null;
            default:
                return null;
        }
    }

    private static Context extractContext(Object apmInstance) {
        if (apmInstance == null) return null;
        try {
            Field f = XposedHelpers.findField(apmInstance.getClass(), "mContext");
            Object c = f.get(apmInstance);
            return c instanceof Context ? (Context) c : null;
        } catch (Throwable ignore) {
            return null;
        }
    }
}
