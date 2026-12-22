package dev.probe.normsg;

import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Phone manager hooks only. */
public final class ProbeHook implements IXposedHookLoadPackage {

    private static final String TAG = "NormsgProbe";
    private static final String PM = "com.coloros.phonemanager";
    private static final String FAMILY = "com.coloros.familyguard";
    private static final String PROVIDER = "com.oplus.phonemanager.virusdetect.provider.AppRiskProvider";

    private static final int MAX_BYTES = 32;
    private static final int STACK_DEPTH = 6;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        Config.load();
        Log.i(TAG, "loaded " + lp.packageName);

        if (PM.equals(lp.packageName)) {
            logPhoneManagerVersion();
            hookAppRiskProvider(lp);
            if (Config.isVerifyApp()) hookVerifyApp(lp);
            try {
                AntiFraud.install(lp.classLoader);
            } catch (Throwable t) {
                Log.e(TAG, "AntiFraud install failed: " + t);
            }
            try {
                PhoneManagerBoost.install(lp.classLoader);
            } catch (Throwable t) {
                Log.e(TAG, "PhoneManagerBoost install failed: " + t);
            }
        } else if (FAMILY.equals(lp.packageName)) {
            try {
                FamilyGuardBlock.install(lp.classLoader);
            } catch (Throwable t) {
                Log.e(TAG, "FamilyGuardBlock install failed: " + t);
            }
        }
    }

    // ------------------------------------------------------------ natives

    // ------------------------------------------------------ phone manager

    private void hookAppRiskProvider(XC_LoadPackage.LoadPackageParam lp) {
        try {
            XposedBridge.hookAllMethods(
                    XposedHelpers.findClass(PROVIDER, lp.classLoader),
                    "call",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            Log.i(TAG, "PM -> AppRiskProvider.call"
                                    + " | method=" + one(p.args.length > 0 ? p.args[0] : null)
                                    + " | arg=" + one(p.args.length > 1 ? p.args[1] : null)
                                    + " | pid=" + android.os.Process.myPid());

                            if (!Config.isProvider()) return;

                            // Replace in `before` so the original never runs: an after-hook on a
                            // ContentProvider#call does not fire reliably across providers.
                            Object clean = buildNotCompared(p.thisObject, one(p.args.length > 0 ? p.args[0] : null));
                            if (clean == null) {
                                Log.e(TAG, "PM !! could not build ret=-3 bundle, letting original run");
                                return;
                            }
                            p.setResult(clean);
                            Log.w(TAG, "PM !! call() -> ret=-3 (no comparable data)");
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "[PM] hook failed: " + t);
        }
    }

    /**
     * Builds the provider's "no comparable data" reply (ret = -3).
     *
     * PM 17.12.1 re-obfuscated protobuf-lite entry points (newBuilder -> m76toBuilder,
     * setRet -> i, build -> m105build), so nothing here may rely on method names:
     * the builder is located by return type, the int setter by its single int
     * parameter, and build() by its OutputData return type.
     */
    private static Object buildNotCompared(Object provider, String method) {
        try {
            ClassLoader cl = provider != null ? provider.getClass().getClassLoader() : null;
            Class<?> od = XposedHelpers.findClass(
                    "com.oplus.phonemanager.virusdetect.proto.AppRiskResult$OutputData", cl);

            Object builder = null;
            Class<?> builderCls = null;

            // Pattern A (PM 17.9.x): OutputData has a static zero-arg factory returning its Builder.
            for (Method m : od.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                Class<?> rt = m.getReturnType();
                if (rt != od && rt.getName().startsWith(od.getName() + "$")) {
                    builderCls = rt;
                    builder = m.invoke(null);
                    break;
                }
            }

            // Pattern B (PM 17.12.x): static default instance + instance toBuilder() -> nested $b.
            if (builder == null) {
                for (Class<?> c : od.getDeclaredClasses()) {
                    boolean hasBuild = false;
                    for (Method m : c.getDeclaredMethods()) {
                        if (m.getParameterCount() == 0 && od.isAssignableFrom(m.getReturnType())) {
                            hasBuild = true;
                            break;
                        }
                    }
                    if (hasBuild) {
                        builderCls = c;
                        break;
                    }
                }
                if (builderCls != null) {
                    Object defInst = null;
                    for (java.lang.reflect.Field f : od.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers()) && f.getType() == od) {
                            defInst = f.get(null);
                            break;
                        }
                    }
                    if (defInst != null) {
                        for (Method m : od.getDeclaredMethods()) {
                            if (m.getParameterCount() == 0 && m.getReturnType() == builderCls) {
                                builder = m.invoke(defInst);
                                break;
                            }
                        }
                    }
                }
            }

            if (builder == null || builderCls == null) {
                Log.e(TAG, "buildNotCompared: builder not found on " + od.getName());
                return null;
            }

            Method setRet = null;
            for (Method m : builderCls.getDeclaredMethods()) {
                if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == int.class) {
                    setRet = m;
                    break;
                }
            }
            if (setRet == null) {
                Log.e(TAG, "buildNotCompared: int setter not found on " + builderCls.getName());
                return null;
            }
            setRet.invoke(builder, -3);

            Method build = null;
            for (Method m : builderCls.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && od.isAssignableFrom(m.getReturnType())) {
                    build = m;
                    break;
                }
            }
            if (build == null) {
                Log.e(TAG, "buildNotCompared: build() not found on " + builderCls.getName());
                return null;
            }
            Object msg = build.invoke(builder);

            Method toBytes = null;
            for (Method m : msg.getClass().getMethods()) {
                if ("toByteArray".equals(m.getName()) && m.getParameterCount() == 0
                        && m.getReturnType() == byte[].class) {
                    toBytes = m;
                    break;
                }
            }
            if (toBytes == null) {
                Log.e(TAG, "buildNotCompared: toByteArray not found on " + msg.getClass().getName());
                return null;
            }
            byte[] bytes = (byte[]) toBytes.invoke(msg);

            Bundle b = new Bundle();
            b.putByteArray("outputData", bytes);
            Log.i(TAG, "buildNotCompared: ret=-3 via " + builderCls.getSimpleName()
                    + "/" + setRet.getName() + "/" + build.getName());
            return b;
        } catch (Throwable t) {
            Log.e(TAG, "buildNotCompared failed: " + t);
            return null;
        }
    }

    /**
     * Log the cloud-delivered caller whitelist (getVerifyApp). The target is located by
     * VerifyAppResolver (cached DexKit result -> signature reflection -> known names); a background
     * DexKit scan installs the hook as soon as it has found the method.
     */
    private void hookVerifyApp(XC_LoadPackage.LoadPackageParam lp) {
        final Set<Method> hooked = Collections.synchronizedSet(new HashSet<>());
        final kotlin.jvm.functions.Function1<Method, kotlin.Unit> installer = m -> {
            if (hooked.add(m)) {
                hookVerifyMethod(m);
                Log.i(TAG, "verifyApp hooked on " + m.getDeclaringClass().getName() + "." + m.getName());
            }
            return kotlin.Unit.INSTANCE;
        };
        Method m = VerifyAppResolver.INSTANCE.resolve(lp.classLoader);
        if (m != null) installer.invoke(m);
        else Log.i(TAG, "verifyApp: not resolved yet, waiting for DexKit scan");
        // getVerifyApp is reached from the AppRisk flow in the :service process, so every PM
        // process may need the hook; the on-disk cache keeps the scan to one per host version.
        VerifyAppResolver.INSTANCE.scheduleScan(lp.classLoader, installer);
    }

    private void hookVerifyMethod(final Method m) {
        final boolean isStatic = Modifier.isStatic(m.getModifiers());
        final String name = m.getName();
        XposedBridge.hookMethod(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Log.i(TAG, name + " <- args=" + dumpArgs(p.args));
                Object r;
                try {
                    r = XposedBridge.invokeOriginalMethod(
                            p.method, isStatic ? null : p.thisObject, p.args);
                } catch (Throwable t) {
                    Log.e(TAG, name + " invokeOriginal failed: " + t);
                    return;
                }
                logWhitelist(name, r);
                p.setResult(r);
            }
        });
    }

    /** Log the phone manager version so PM-side hook behaviour can be correlated. */
    private static void logPhoneManagerVersion() {
        try {
            Class<?> at = XposedHelpers.findClass("android.app.ActivityThread", null);
            android.content.Context ctx = (android.content.Context)
                    XposedHelpers.callStaticMethod(at, "currentApplication");
            if (ctx == null) return;
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(PM, 0);
            Log.i(TAG, "[PM] version " + pi.versionName + " (" + pi.getLongVersionCode() + ")");
        } catch (Throwable t) {
            Log.i(TAG, "[PM] version probe failed: " + t);
        }
    }

    /** Chunked hex dump so a 8+ KB payload can be reassembled from logcat. */
    private static void dumpPayload(String name, byte[] data) {
        if (data.length == 0 || data.length > 256 * 1024) return;
        final int chunk = 480;              // 480 bytes -> 960 hex chars per line
        int total = (data.length + chunk - 1) / chunk;
        long seqBase = System.currentTimeMillis();
        for (int i = 0; i < total; i++) {
            int from = i * chunk;
            int to = Math.min(data.length, from + chunk);
            StringBuilder sb = new StringBuilder(1024);
            for (int j = from; j < to; j++) sb.append(String.format(Locale.US, "%02x", data[j]));
            Log.i(TAG, "DUMP " + name + " " + seqBase + " " + (i + 1) + "/" + total
                    + " " + data.length + " " + sb);
        }
    }

    private static void logWhitelist(String tag, Object list) {
        if (!(list instanceof java.util.List)) {
            Log.i(TAG, tag + " -> " + one(list));
            return;
        }
        java.util.List<?> l = (java.util.List<?>) list;
        StringBuilder sb = new StringBuilder(tag).append(" size=").append(l.size()).append(" [");
        int n = 0;
        for (Object o : l) {
            if (n++ > 0) sb.append(", ");
            try {
                Object pkg = XposedHelpers.callMethod(o, "getPackageName");
                sb.append(pkg);
            } catch (Throwable t) {
                sb.append(one(o));
            }
            if (n >= 40) { sb.append(", ..."); break; }
        }
        Log.i(TAG, sb.append(']').toString());
    }

    // --------------------------------------------------------------- utils

    private static String summarizeBundle(Object ret) {
        if (!(ret instanceof Bundle)) return one(ret);
        Bundle b = (Bundle) ret;
        StringBuilder sb = new StringBuilder("{");
        for (String k : b.keySet()) {
            Object v = b.get(k);
            sb.append(k).append('=').append(one(v)).append(' ');
        }
        return sb.append('}').toString();
    }

    private static String describe(Method m) {
        StringBuilder sb = new StringBuilder(m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(shortName(ps[i]));
        }
        return sb.append("):").append(shortName(m.getReturnType())).toString();
    }

    private static String shortName(Class<?> c) {
        if (c.isArray()) return shortName(c.getComponentType()) + "[]";
        String n = c.getName();
        int dot = n.lastIndexOf('.');
        return dot < 0 ? n : n.substring(dot + 1);
    }

    private static String dumpArgs(Object[] args) {
        if (args == null || args.length == 0) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(one(args[i]));
        }
        return sb.append(']').toString();
    }

    private static String one(Object v) {
        if (v == null) return "null";
        if (v instanceof byte[]) {
            byte[] b = (byte[]) v;
            StringBuilder sb = new StringBuilder("byte[").append(b.length).append("]=");
            int n = Math.min(b.length, MAX_BYTES);
            for (int i = 0; i < n; i++) sb.append(String.format(Locale.US, "%02x", b[i]));
            if (b.length > n) sb.append("..");
            return sb.toString();
        }
        if (v instanceof android.content.Intent) {
            android.content.Intent it = (android.content.Intent) v;
            return "Intent{" + it.getAction() + ", " + it.getDataString() + "}";
        }
        String s = String.valueOf(v);
        return s.length() > 80 ? s.substring(0, 80) + ".." : s;
    }

    private static String stack() {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        StringBuilder sb = new StringBuilder("| stack:");
        int printed = 0;
        for (StackTraceElement e : st) {
            String cn = e.getClassName();
            if (cn.equals(Thread.class.getName()) || cn.equals(ProbeHook.class.getName())) continue;
            sb.append(' ').append(cn).append('#').append(e.getMethodName());
            if (++printed >= STACK_DEPTH) break;
        }
        return sb.toString();
    }
}
