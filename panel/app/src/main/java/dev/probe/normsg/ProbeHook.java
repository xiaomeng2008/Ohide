package dev.probe.normsg;

import android.os.Bundle;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

/**
 * Lean libxposed API 101 entry focused exclusively on OPPO Phone Manager and Family Guard:
 *
 *  - AppRiskProvider.call -> ret=-3 ("no comparable data")
 *  - AntiFraud reporting silence
 *  - PhoneManagerBoost (score circle, virus counts, install risk, realtime scan)
 *  - FamilyGuardBlock (drops risky-install security events)
 *  - Optional VerifyAppResolver logging (debug.normsg.verifyapp=1)
 *
 * WeChat-specific hooks and duplicated hiding layers were removed so this module
 * pairs cleanly with unmodified upstream mfxiao wxhelper_zygisk_hide.
 */
public final class ProbeHook extends XposedModule {

    private static final String TAG = "NormsgProbe";
    private static final String PM = "com.coloros.phonemanager";
    private static final String FAMILY = "com.coloros.familyguard";
    private static final String SECURITY_GUARD = "com.coloros.securityguard";
    private static final String SECURITY_PERMISSION = "com.oplus.securitypermission";
    private static final String SAFE_CENTER = "com.oplus.safecenter";
    private static final String DIRECT_SERVICE = "com.coloros.colordirectservice";
    private static final String MARKET = "com.heytap.market";
    private static final String BATTERY = "com.oplus.battery";
    private static final String DRS = "com.oplus.framework.network.drs";
    private static final String DEEPTHINKER = "com.oplus.deepthinker";
    private static final String METIS = "com.oplus.metis";
    private static final String CLOUD = "com.heytap.cloud";
    private static final String GAMES = "com.oplus.games";
    private static final String GAME_CENTER = "com.nearme.gamecenter";
    private static final String STATISTICS_ROM = "com.oplus.statistics.rom";
    private static final String OLC = "com.oplus.olc";
    private static final String MCS = "com.heytap.mcs";
    private static final String ATHENA = "com.oplus.athena";
    private static final String PANTANAL_UMS = "com.oplus.pantanal.ums";
    private static final String GLEANER = "com.oplus.gleanerservice";
    private static final String ACCESSORY = "com.heytap.accessory";
    private static final String THIRDKIT = "com.oplus.thirdkit";
    private static final String OCS_OPEN_CAPABILITY = "com.coloros.ocs.opencapabilityservice";
    private static final String SUBSYS = "com.oplus.subsys";
    private static final String PROVIDER = "com.oplus.phonemanager.virusdetect.provider.AppRiskProvider";

    private static final int MAX_BYTES = 32;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        XposedCompat.attach(this);
        Config.ensureRemotePrefsAttached();
        PackageHideConfig.ensureRemotePrefsAttached();
        Log.i(TAG, "module loaded in " + param.getProcessName()
                + " (systemServer=" + param.isSystemServer() + ")");
        XposedCompat.log("module loaded in " + param.getProcessName());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        XposedCompat.attach(this);
        Config.load();
        PackageHideConfig.ensureRemotePrefsAttached();
        Log.i(TAG, "system_server starting");
        XposedCompat.log("system_server starting");
        try {
            MemoryAlertBlock.installSystemServer(param.getClassLoader());
        } catch (Throwable t) {
            Log.e(TAG, "MemoryAlertBlock system_server install failed: " + t);
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        XposedCompat.attach(this);
        String pkg = param.getPackageName();
        ClassLoader cl = param.getClassLoader();
        Config.load();
        Log.i(TAG, "loaded " + pkg);
        XposedCompat.log("loaded " + pkg);

        if ("android".equals(pkg)) {
            return;
        }

        if (PackageHideConfig.isTarget(pkg)) {
            try {
                PackageHideHook.install(cl, pkg);
            } catch (Throwable t) {
                Log.e(TAG, "PackageHideHook install failed: " + t);
            }
        }

        if (PM.equals(pkg)) {
            logPhoneManagerVersion();
            hookAppRiskProvider(cl);
            if (Config.isVerifyApp()) hookVerifyApp(cl);
            try {
                AntiFraud.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "AntiFraud install failed: " + t);
            }
            try {
                PhoneManagerBoost.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "PhoneManagerBoost install failed: " + t);
            }
            try {
                MemoryAlertBlock.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "MemoryAlertBlock install failed: " + t);
            }
            try {
                UsbDebugHide.install(cl, pkg);
            } catch (Throwable t) {
                Log.e(TAG, "UsbDebugHide install failed: " + t);
            }
        } else if (FAMILY.equals(pkg)) {
            try {
                FamilyGuardBlock.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "FamilyGuardBlock install failed: " + t);
            }
        } else if (SECURITY_GUARD.equals(pkg)) {
            try {
                SecurityGuardBoost.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "SecurityGuardBoost install failed: " + t);
            }
            try {
                UsbDebugHide.install(cl, pkg);
            } catch (Throwable t) {
                Log.e(TAG, "UsbDebugHide install failed: " + t);
            }
        } else if (SECURITY_PERMISSION.equals(pkg)) {
            try {
                SecurityPermissionBoost.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "SecurityPermissionBoost install failed: " + t);
            }
            try {
                UsbDebugHide.install(cl, pkg);
            } catch (Throwable t) {
                Log.e(TAG, "UsbDebugHide install failed: " + t);
            }
        } else if (SAFE_CENTER.equals(pkg)) {
            try {
                SystemTelemetryHooks.installSafeCenter(cl);
            } catch (Throwable t) {
                Log.e(TAG, "SafeCenter hook install failed: " + t);
            }
            try {
                UsbDebugHide.install(cl, pkg);
            } catch (Throwable t) {
                Log.e(TAG, "UsbDebugHide install failed: " + t);
            }
        } else if (DIRECT_SERVICE.equals(pkg)) {
            try {
                SystemTelemetryHooks.installDirectService(cl);
            } catch (Throwable t) {
                Log.e(TAG, "DirectService hook install failed: " + t);
            }
        } else if (MARKET.equals(pkg)) {
            try {
                SystemTelemetryHooks.installMarket(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Market hook install failed: " + t);
            }
        } else if (BATTERY.equals(pkg)) {
            try {
                SystemTelemetryHooks.installBattery(cl);
                MemoryAlertBlock.install(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Battery hook install failed: " + t);
            }
        } else if (DRS.equals(pkg)) {
            try {
                SystemTelemetryHooks.installDrs(cl);
            } catch (Throwable t) {
                Log.e(TAG, "DRS hook install failed: " + t);
            }
        } else if (DEEPTHINKER.equals(pkg)) {
            try {
                SystemTelemetryHooks.installDeepThinker(cl);
            } catch (Throwable t) {
                Log.e(TAG, "DeepThinker hook install failed: " + t);
            }
        } else if (METIS.equals(pkg)) {
            try {
                SystemTelemetryHooks.installMetis(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Metis hook install failed: " + t);
            }
        } else if (CLOUD.equals(pkg)) {
            try {
                SystemTelemetryHooks.installCloud(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Cloud hook install failed: " + t);
            }
        } else if (GAMES.equals(pkg)) {
            try {
                SystemTelemetryHooks.installGames(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Games hook install failed: " + t);
            }
        } else if (GAME_CENTER.equals(pkg)) {
            try {
                SystemTelemetryHooks.installGameCenter(cl);
            } catch (Throwable t) {
                Log.e(TAG, "GameCenter hook install failed: " + t);
            }
        } else if (STATISTICS_ROM.equals(pkg)) {
            try {
                SystemTelemetryHooks.installStatisticsRom(cl);
            } catch (Throwable t) {
                Log.e(TAG, "StatisticsRom hook install failed: " + t);
            }
        } else if (OLC.equals(pkg)) {
            try {
                SystemTelemetryHooks.installOlc(cl);
            } catch (Throwable t) {
                Log.e(TAG, "OLC hook install failed: " + t);
            }
        } else if (MCS.equals(pkg)) {
            try {
                SystemTelemetryHooks.installMcs(cl);
            } catch (Throwable t) {
                Log.e(TAG, "MCS hook install failed: " + t);
            }
        } else if (ATHENA.equals(pkg)) {
            try {
                SystemTelemetryHooks.installAthena(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Athena hook install failed: " + t);
            }
        } else if (PANTANAL_UMS.equals(pkg)) {
            try {
                SystemTelemetryHooks.installPantanalUms(cl);
            } catch (Throwable t) {
                Log.e(TAG, "PantanalUms hook install failed: " + t);
            }
        } else if (GLEANER.equals(pkg)) {
            try {
                SystemTelemetryHooks.installGleanerService(cl);
            } catch (Throwable t) {
                Log.e(TAG, "GleanerService hook install failed: " + t);
            }
        } else if (ACCESSORY.equals(pkg)) {
            try {
                SystemTelemetryHooks.installAccessory(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Accessory hook install failed: " + t);
            }
        } else if (THIRDKIT.equals(pkg)) {
            try {
                SystemTelemetryHooks.installThirdKit(cl);
            } catch (Throwable t) {
                Log.e(TAG, "ThirdKit hook install failed: " + t);
            }
        } else if (OCS_OPEN_CAPABILITY.equals(pkg)) {
            try {
                SystemTelemetryHooks.installOcsOpenCapability(cl);
            } catch (Throwable t) {
                Log.e(TAG, "OcsOpenCapability hook install failed: " + t);
            }
        } else if (SUBSYS.equals(pkg)) {
            try {
                SystemTelemetryHooks.installSubsys(cl);
            } catch (Throwable t) {
                Log.e(TAG, "Subsys hook install failed: " + t);
            }
        }
    }

    // ------------------------------------------------------ phone manager

    private void hookAppRiskProvider(ClassLoader cl) {
        try {
            XposedCompat.hookAllMethods(
                    XposedCompat.findClass(PROVIDER, cl),
                    "call",
                    new XposedCompat.HookCallback() {
                        @Override
                        protected void before(XposedCompat.Param p) {
                            Log.i(TAG, "PM -> AppRiskProvider.call"
                                    + " | method=" + one(p.args.length > 0 ? p.args[0] : null)
                                    + " | arg=" + one(p.args.length > 1 ? p.args[1] : null)
                                    + " | pid=" + android.os.Process.myPid());

                            if (p.args.length > 1 && p.args[1] instanceof String) {
                                String maybePkg = (String) p.args[1];
                                if (CapturedRiskStore.isValidPackageName(maybePkg)) {
                                    CapturedRiskStore.recordFromHook(maybePkg, "AppRiskProvider");
                                }
                            }
                            if (p.args.length > 2 && p.args[2] instanceof Bundle) {
                                Bundle ex = (Bundle) p.args[2];
                                for (String k : new String[]{"packageName", "pkg", "pkgName"}) {
                                    String v = ex.getString(k);
                                    if (CapturedRiskStore.isValidPackageName(v)) {
                                        CapturedRiskStore.recordFromHook(v, "AppRiskProvider");
                                    }
                                }
                            }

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
            Class<?> od = XposedCompat.findClass(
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
    private void hookVerifyApp(ClassLoader cl) {
        final Set<Method> hooked = Collections.synchronizedSet(new HashSet<>());
        final kotlin.jvm.functions.Function1<Method, kotlin.Unit> installer = m -> {
            if (hooked.add(m)) {
                hookVerifyMethod(m);
                Log.i(TAG, "verifyApp hooked on " + m.getDeclaringClass().getName() + "." + m.getName());
            }
            return kotlin.Unit.INSTANCE;
        };
        Method m = VerifyAppResolver.INSTANCE.resolve(cl);
        if (m != null) installer.invoke(m);
        else Log.i(TAG, "verifyApp: not resolved yet, waiting for DexKit scan");
        // getVerifyApp is reached from the AppRisk flow in the :service process, so every PM
        // process may need the hook; the on-disk cache keeps the scan to one per host version.
        VerifyAppResolver.INSTANCE.scheduleScan(cl, installer);
    }

    private void hookVerifyMethod(final Method m) {
        final boolean isStatic = Modifier.isStatic(m.getModifiers());
        final String name = m.getName();
        XposedCompat.hookMethod(m, new XposedCompat.HookCallback() {
            @Override
            protected void before(XposedCompat.Param p) {
                Log.i(TAG, name + " <- args=" + dumpArgs(p.args));
                Object r;
                try {
                    r = XposedCompat.invokeOriginal(
                            (Method) p.executable, isStatic ? null : p.thisObject, p.args);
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
            Class<?> at = Class.forName("android.app.ActivityThread");
            android.content.Context ctx = (android.content.Context)
                    at.getMethod("currentApplication").invoke(null);
            if (ctx == null) return;
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(PM, 0);
            Log.i(TAG, "[PM] version " + pi.versionName + " (" + pi.getLongVersionCode() + ")");
        } catch (Throwable t) {
            Log.i(TAG, "[PM] version probe failed: " + t);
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
                Object pkg = XposedCompat.callMethod(o, "getPackageName");
                sb.append(pkg);
            } catch (Throwable t) {
                sb.append(one(o));
            }
            if (n >= 40) { sb.append(", ..."); break; }
        }
        Log.i(TAG, sb.append(']').toString());
    }

    // --------------------------------------------------------------- utils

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
}
