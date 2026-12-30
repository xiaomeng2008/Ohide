package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hooked-process reader for package-hide toggles and blacklist.
 * Strictly fail-safe, lock-free and IPC-free on hooked call paths:
 * callers read an immutable in-memory snapshot while refreshes run asynchronously
 * on a lazy daemon thread with Binder identity clearing and circuit-breaking.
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
    private static final long[] FAIL_BACKOFF_MS = {5_000L, 15_000L, 30_000L, 60_000L, 120_000L};
    private static final long WARN_THROTTLE_MS = 60_000L;

    private static final class Snapshot {
        final boolean loaded;
        final boolean enabled;
        final Set<String> blacklist;
        final Map<String, Boolean> targetEnabled;

        Snapshot(boolean loaded, boolean enabled, Set<String> blacklist, Map<String, Boolean> targetEnabled) {
            this.loaded = loaded;
            this.enabled = enabled;
            this.blacklist = blacklist;
            this.targetEnabled = targetEnabled;
        }
    }

    private static final Snapshot EMPTY_SNAPSHOT =
            new Snapshot(false, true, Collections.emptySet(), Collections.emptyMap());

    private static final AtomicReference<Snapshot> SNAPSHOT = new AtomicReference<>(EMPTY_SNAPSHOT);
    private static final AtomicBoolean REFRESH_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicLong NEXT_REFRESH_MS = new AtomicLong(0L);
    private static final AtomicInteger CONSECUTIVE_FAILURES = new AtomicInteger(0);
    private static final AtomicBoolean PROVIDER_UNAVAILABLE = new AtomicBoolean(false);
    private static final AtomicLong LAST_WARN_MS = new AtomicLong(0L);
    private static volatile WeakReference<Context> lastContextRef;
    private static volatile SharedPreferences remotePrefs;
    private static final AtomicBoolean REMOTE_LISTENER_REGISTERED = new AtomicBoolean(false);
    private static final SharedPreferences.OnSharedPreferenceChangeListener REMOTE_LISTENER =
            (sp, key) -> applyRemotePrefs(sp);
    private static volatile ExecutorService refreshExecutor;
    private static final Object EXECUTOR_LOCK = new Object();

    private PackageHideConfig() {}

    static void ensureRemotePrefsAttached() {
        SharedPreferences rp = remotePrefs;
        if (rp == null) {
            rp = XposedCompat.getRemotePreferences(Settings.PREFS);
            if (rp == null) return;
            remotePrefs = rp;
        }
        if (REMOTE_LISTENER_REGISTERED.compareAndSet(false, true)) {
            try {
                rp.registerOnSharedPreferenceChangeListener(REMOTE_LISTENER);
            } catch (Throwable ignore) {
                REMOTE_LISTENER_REGISTERED.set(false);
            }
        }
        applyRemotePrefs(rp);
    }

    private static boolean applyRemotePrefs(SharedPreferences rp) {
        if (rp == null) return false;
        try {
            if (rp.getAll().isEmpty()) {
                return false;
            }
            boolean en = rp.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true);
            Set<String> bl = Collections.unmodifiableSet(
                    CapturedRiskStore.parseBlacklist(rp.getString(Settings.KEY_PKG_HIDE_BLACKLIST, "")));
            Map<String, Boolean> t = new LinkedHashMap<>();
            for (String key : TARGETS.values()) {
                t.put(key, rp.getBoolean(key, true));
            }
            SNAPSHOT.set(new Snapshot(true, en, bl, Collections.unmodifiableMap(t)));
            CONSECUTIVE_FAILURES.set(0);
            return true;
        } catch (Throwable ignore) {
            return false;
        }
    }

    static boolean isTarget(String pkg) {
        return pkg != null && TARGETS.containsKey(pkg);
    }

    /** True when package-hide master switch and target toggle are enabled (unified risk filter check). */
    static boolean isEnabledFor(String callerPkg) {
        try {
            if (!isTarget(callerPkg)) return false;
            scheduleRefreshIfNeeded(null);
            Snapshot snap = SNAPSHOT.get();
            if (!snap.loaded || !snap.enabled) return false;
            String key = TARGETS.get(callerPkg);
            Boolean tOn = key != null ? snap.targetEnabled.get(key) : null;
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

            scheduleRefreshIfNeeded(ctx);
            Snapshot snap = SNAPSHOT.get();
            if (!snap.loaded || !snap.enabled) return false;

            String key = TARGETS.get(callerPkg);
            if (key == null) return false;
            Boolean tOn = snap.targetEnabled.get(key);
            if (tOn != null && !tOn) return false;

            if (!snap.blacklist.contains(targetPkg)) return false;
            return !CapturedRiskStore.isProtectedPackage(ctx, targetPkg, callerPkg);
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static void scheduleRefreshIfNeeded(Context ctx) {
        if (ctx != null) {
            WeakReference<Context> cur = lastContextRef;
            if (cur == null || cur.get() != ctx) {
                lastContextRef = new WeakReference<>(ctx);
            }
        }
        long now = System.currentTimeMillis();
        if (now < NEXT_REFRESH_MS.get()) return;
        if (!REFRESH_IN_FLIGHT.compareAndSet(false, true)) return;

        // Reserve the next window immediately so hot-path callers do not spin.
        NEXT_REFRESH_MS.set(now + REFRESH_INTERVAL_MS);
        try {
            getExecutor().execute(PackageHideConfig::refreshInBackground);
        } catch (Throwable ignore) {
            REFRESH_IN_FLIGHT.set(false);
        }
    }

    private static ExecutorService getExecutor() {
        ExecutorService ex = refreshExecutor;
        if (ex != null) return ex;
        synchronized (EXECUTOR_LOCK) {
            ex = refreshExecutor;
            if (ex == null) {
                ex = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "normsg-pkghide-cfg");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                });
                refreshExecutor = ex;
            }
            return ex;
        }
    }

    private static void refreshInBackground() {
        long now = System.currentTimeMillis();
        try {
            // Property kill-switch / optional override.
            String pOverride = readProp("debug.normsg.pkghide");
            if ("0".equals(pOverride) || "false".equalsIgnoreCase(pOverride)) {
                Snapshot prev = SNAPSHOT.get();
                SNAPSHOT.set(new Snapshot(true, false, prev.blacklist, prev.targetEnabled));
                CONSECUTIVE_FAILURES.set(0);
                NEXT_REFRESH_MS.set(now + REFRESH_INTERVAL_MS);
                return;
            }

            // 1) Primary modern source: libxposed remote preferences (zero ContentResolver IPC).
            SharedPreferences rp = remotePrefs;
            if (rp == null) {
                rp = XposedCompat.getRemotePreferences(Settings.PREFS);
                if (rp != null) {
                    remotePrefs = rp;
                    if (REMOTE_LISTENER_REGISTERED.compareAndSet(false, true)) {
                        try {
                            rp.registerOnSharedPreferenceChangeListener(REMOTE_LISTENER);
                        } catch (Throwable ignore) {
                            REMOTE_LISTENER_REGISTERED.set(false);
                        }
                    }
                }
            }
            if (rp != null && applyRemotePrefs(rp)) {
                NEXT_REFRESH_MS.set(now + REFRESH_INTERVAL_MS * 2);
                return;
            }

            // 2) Fallback A: ConfigProvider IPC (only when remote prefs are empty/unavailable).
            if (!PROVIDER_UNAVAILABLE.get()) {
                Context app = resolveContext();
                if (app != null) {
                    long token = -1L;
                    try {
                        token = Binder.clearCallingIdentity();
                        Bundle b = app.getContentResolver().call(
                                Uri.parse("content://" + ConfigProvider.AUTHORITY),
                                ConfigProvider.METHOD_GET,
                                null,
                                null);
                        if (b != null && b.containsKey(Settings.KEY_PKG_HIDE_ENABLED)) {
                            boolean en = b.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true);
                            Set<String> bl = Collections.unmodifiableSet(
                                    CapturedRiskStore.parseBlacklist(b.getString(Settings.KEY_PKG_HIDE_BLACKLIST, "")));
                            Map<String, Boolean> t = new LinkedHashMap<>();
                            for (String key : TARGETS.values()) {
                                t.put(key, b.getBoolean(key, true));
                            }
                            SNAPSHOT.set(new Snapshot(true, en, bl, Collections.unmodifiableMap(t)));
                            CONSECUTIVE_FAILURES.set(0);
                            NEXT_REFRESH_MS.set(now + REFRESH_INTERVAL_MS);
                            return;
                        }
                        int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                        NEXT_REFRESH_MS.set(now + backoffFor(fails));
                        warnThrottled(now, fails, "PkgHide ConfigProvider returned empty (fail #" + fails + ")");
                    } catch (IllegalArgumentException iae) {
                        String msg = iae.getMessage();
                        if (msg != null && msg.contains("Unknown authority")) {
                            PROVIDER_UNAVAILABLE.set(true);
                            int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                            NEXT_REFRESH_MS.set(now + backoffFor(fails));
                            warnThrottled(now, 1, "PkgHide ConfigProvider unavailable (Unknown authority); switching to local fallback");
                        } else {
                            int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                            NEXT_REFRESH_MS.set(now + backoffFor(fails));
                            warnThrottled(now, fails, "PkgHide ConfigProvider failed (fail #" + fails + "): " + iae);
                        }
                    } catch (SecurityException se) {
                        PROVIDER_UNAVAILABLE.set(true);
                        int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                        NEXT_REFRESH_MS.set(now + backoffFor(fails));
                        warnThrottled(now, 1, "PkgHide ConfigProvider denied; switching to local fallback: " + se);
                    } catch (Throwable t) {
                        int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                        NEXT_REFRESH_MS.set(now + backoffFor(fails));
                        warnThrottled(now, fails, "PkgHide ConfigProvider failed (fail #" + fails + "): " + t);
                    } finally {
                        if (token != -1L) {
                            try {
                                Binder.restoreCallingIdentity(token);
                            } catch (Throwable ignore) {
                            }
                        }
                    }
                }
            }

            // 3) Fallback B: system property blacklist (debug.normsg.blacklist) if forwarded by script.
            String pList = readProp("debug.normsg.blacklist");
            if (!pList.isEmpty()) {
                Set<String> bl = Collections.unmodifiableSet(CapturedRiskStore.parseBlacklist(pList));
                Map<String, Boolean> t = new LinkedHashMap<>();
                for (String key : TARGETS.values()) {
                    t.put(key, true);
                }
                SNAPSHOT.set(new Snapshot(true, true, bl, Collections.unmodifiableMap(t)));
                warnThrottled(now, CONSECUTIVE_FAILURES.get(), "PkgHide <- system prop blacklist fallback (count=" + bl.size() + ")");
            }

            int fails = Math.max(1, CONSECUTIVE_FAILURES.get());
            NEXT_REFRESH_MS.set(now + backoffFor(fails));
        } finally {
            REFRESH_IN_FLIGHT.set(false);
        }
    }

    private static long backoffFor(int fails) {
        if (fails <= 0) return REFRESH_INTERVAL_MS;
        return FAIL_BACKOFF_MS[Math.min(fails - 1, FAIL_BACKOFF_MS.length - 1)];
    }

    private static Context resolveContext() {
        WeakReference<Context> ref = lastContextRef;
        if (ref != null) {
            Context c = ref.get();
            if (c != null) return c;
        }
        return currentApp();
    }

    private static void warnThrottled(long now, int fails, String msg) {
        long prev = LAST_WARN_MS.get();
        if (fails > 1 && now - prev < WARN_THROTTLE_MS) return;
        if (!LAST_WARN_MS.compareAndSet(prev, now)) return;
        try {
            android.util.Log.w("NormsgProbe", msg);
            XposedCompat.log(msg);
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
