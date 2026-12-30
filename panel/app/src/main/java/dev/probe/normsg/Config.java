package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runtime configuration of the hooked process (Phone Manager & Family Guard).
 * Hot-path getters are strictly lock-free and IPC-free: callers read an immutable
 * in-memory snapshot while resolution runs asynchronously on a lazy daemon thread
 * with Binder identity clearing, exponential backoff, and circuit-breaking.
 */
public final class Config {

    private static final long[] BACKOFF_MS = {2_000L, 5_000L, 15_000L, 30_000L, 60_000L, 120_000L};
    private static final long WARN_THROTTLE_MS = 60_000L;

    private static final class Snapshot {
        final boolean resolved;
        final boolean provider;
        final boolean antiFraud;
        final boolean noMemAlert;
        final boolean verifyApp;

        Snapshot(boolean resolved, boolean provider, boolean antiFraud, boolean noMemAlert, boolean verifyApp) {
            this.resolved = resolved;
            this.provider = provider;
            this.antiFraud = antiFraud;
            this.noMemAlert = noMemAlert;
            this.verifyApp = verifyApp;
        }
    }

    private static final AtomicReference<Snapshot> SNAPSHOT =
            new AtomicReference<>(new Snapshot(false, true, true, false, false));
    private static final AtomicBoolean REFRESH_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicLong NEXT_TRY_MS = new AtomicLong(0L);
    private static final AtomicInteger CONSECUTIVE_FAILURES = new AtomicInteger(0);
    private static final AtomicBoolean PROVIDER_UNAVAILABLE = new AtomicBoolean(false);
    private static final AtomicLong LAST_WARN_MS = new AtomicLong(0L);
    private static volatile SharedPreferences remotePrefs;
    private static final AtomicBoolean REMOTE_LISTENER_REGISTERED = new AtomicBoolean(false);
    private static final SharedPreferences.OnSharedPreferenceChangeListener REMOTE_LISTENER =
            (sp, key) -> applyRemotePrefs(sp, false);
    private static volatile ExecutorService refreshExecutor;
    private static final Object EXECUTOR_LOCK = new Object();
    private static Method propGet;

    private Config() {
    }

    public static boolean isProvider() { scheduleEnsureIfNeeded(); return SNAPSHOT.get().provider; }
    public static boolean isAntiFraud() { scheduleEnsureIfNeeded(); return SNAPSHOT.get().antiFraud; }
    public static boolean isNoMemAlert() { scheduleEnsureIfNeeded(); return SNAPSHOT.get().noMemAlert; }
    public static boolean isVerifyApp() { scheduleEnsureIfNeeded(); return SNAPSHOT.get().verifyApp; }

    public static void load() {
        ensureRemotePrefsAttached();
        scheduleEnsureIfNeeded();
    }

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
        applyRemotePrefs(rp, true);
    }

    private static boolean applyRemotePrefs(SharedPreferences rp, boolean quietIfEmpty) {
        if (rp == null) return false;
        try {
            if (rp.getAll().isEmpty()) {
                return false;
            }
            boolean prov = rp.getBoolean(Settings.KEY_PROVIDER, true);
            boolean af = rp.getBoolean(Settings.KEY_ANTI_FRAUD, true);
            boolean nma = rp.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false);
            boolean va = "1".equals(prop("debug.normsg.verifyapp", "0"));

            Boolean pProvider = propBool("debug.normsg.provider");
            Boolean pAntiFraud = propBool("debug.normsg.antifraud");
            Boolean pNoMemAlert = propBool("debug.normsg.pmnomemalert");
            if (pProvider != null) prov = pProvider;
            if (pAntiFraud != null) af = pAntiFraud;
            if (pNoMemAlert != null) nma = pNoMemAlert;

            CONSECUTIVE_FAILURES.set(0);
            SNAPSHOT.set(new Snapshot(true, prov, af, nma, va));
            if (!quietIfEmpty) {
                String msg = "config <- remote prefs update: " + summary();
                android.util.Log.i("NormsgProbe", msg);
                safeXLog(msg);
            }
            return true;
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static void scheduleEnsureIfNeeded() {
        if (SNAPSHOT.get().resolved) return;
        long now = System.currentTimeMillis();
        if (now < NEXT_TRY_MS.get()) return;
        if (!REFRESH_IN_FLIGHT.compareAndSet(false, true)) return;

        NEXT_TRY_MS.set(now + BACKOFF_MS[0]);
        try {
            getExecutor().execute(Config::ensureInBackground);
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
                    Thread t = new Thread(r, "normsg-cfg");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                });
                refreshExecutor = ex;
            }
            return ex;
        }
    }

    /** Resolve asynchronously on a daemon thread, with exponential backoff and circuit-breaker. */
    private static void ensureInBackground() {
        long now = System.currentTimeMillis();
        try {
            if (SNAPSHOT.get().resolved) return;

            Snapshot prev = SNAPSHOT.get();
            boolean prov = prev.provider;
            boolean af = prev.antiFraud;
            boolean nma = prev.noMemAlert;
            boolean va = "1".equals(prop("debug.normsg.verifyapp", "0"));
            boolean res = false;

            // ColorOS may restrict cross-app provider calls, so UI switches are forwarded
            // into debug.normsg.* system properties by the pure-script props module.
            Boolean pProvider = propBool("debug.normsg.provider");
            Boolean pAntiFraud = propBool("debug.normsg.antifraud");
            Boolean pNoMemAlert = propBool("debug.normsg.pmnomemalert");
            boolean hasPropOverride = pProvider != null || pAntiFraud != null || pNoMemAlert != null;

            // Primary modern source: libxposed remote preferences (zero ContentResolver IPC).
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
            if (rp != null && applyRemotePrefs(rp, true)) {
                String msg = "config <- remote prefs: " + summary();
                android.util.Log.i("NormsgProbe", msg);
                safeXLog(msg);
                return;
            }

            if (!PROVIDER_UNAVAILABLE.get()) {
                Context ctx = app();
                if (ctx != null) {
                    long token = -1L;
                    try {
                        token = Binder.clearCallingIdentity();
                        Bundle b = ctx.getContentResolver().call(
                                Uri.parse("content://" + ConfigProvider.AUTHORITY),
                                ConfigProvider.METHOD_GET, null, null);
                        if (b != null && b.containsKey(Settings.KEY_PROVIDER)) {
                            prov = b.getBoolean(Settings.KEY_PROVIDER, true);
                            af = b.getBoolean(Settings.KEY_ANTI_FRAUD, true);
                            nma = b.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false);
                            CONSECUTIVE_FAILURES.set(0);
                            res = true;
                            SNAPSHOT.set(new Snapshot(true, prov, af, nma, va));
                            String msg = "config <- provider: " + summary();
                            android.util.Log.i("NormsgProbe", msg);
                            safeXLog(msg);
                        } else {
                            int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                            warnThrottled(now, fails, "config provider returned null/empty (fail #" + fails + ")");
                        }
                    } catch (IllegalArgumentException iae) {
                        String msg = iae.getMessage();
                        if (msg != null && msg.contains("Unknown authority")) {
                            PROVIDER_UNAVAILABLE.set(true);
                            int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                            warnThrottled(now, 1, "config provider unavailable (Unknown authority); switching to local fallback");
                        } else {
                            int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                            warnThrottled(now, fails, "config provider failed (fail #" + fails + "): " + iae);
                        }
                    } catch (SecurityException se) {
                        PROVIDER_UNAVAILABLE.set(true);
                        int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                        warnThrottled(now, 1, "config provider denied; switching to local fallback: " + se);
                    } catch (Throwable t) {
                        int fails = CONSECUTIVE_FAILURES.incrementAndGet();
                        warnThrottled(now, fails, "config provider failed (fail #" + fails + "): " + t);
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

            if (pProvider != null) prov = pProvider;
            if (pAntiFraud != null) af = pAntiFraud;
            if (pNoMemAlert != null) nma = pNoMemAlert;

            if (hasPropOverride) {
                SNAPSHOT.set(new Snapshot(true, prov, af, nma, va));
                if (!res) {
                    String msg = "config <- system props: " + summary();
                    android.util.Log.i("NormsgProbe", msg);
                    safeXLog(msg);
                }
                res = true;
            }

            if (!res) {
                int fails = Math.max(1, CONSECUTIVE_FAILURES.get());
                NEXT_TRY_MS.set(now + BACKOFF_MS[Math.min(fails - 1, BACKOFF_MS.length - 1)]);
            }
        } finally {
            REFRESH_IN_FLIGHT.set(false);
        }
    }

    private static void warnThrottled(long now, int fails, String msg) {
        long prev = LAST_WARN_MS.get();
        if (fails > 1 && now - prev < WARN_THROTTLE_MS) return;
        if (!LAST_WARN_MS.compareAndSet(prev, now)) return;
        android.util.Log.w("NormsgProbe", msg);
        safeXLog(msg);
    }

    private static void safeXLog(String msg) {
        XposedCompat.log(msg);
    }

    /** Three-state property read: null when unset, boolean for 1/true or 0/false. */
    private static Boolean propBool(String key) {
        String v = prop(key, null);
        if (v == null || v.isEmpty()) return null;
        return "1".equals(v) || "true".equalsIgnoreCase(v);
    }

    private static Context app() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String prop(String key, String def) {
        try {
            if (propGet == null) {
                Class<?> c = Class.forName("android.os.SystemProperties");
                propGet = c.getMethod("get", String.class, String.class);
            }
            Object v = propGet.invoke(null, key, def);
            return v instanceof String ? (String) v : def;
        } catch (Throwable t) {
            return def;
        }
    }

    static String summary() {
        Snapshot s = SNAPSHOT.get();
        return "provider=" + s.provider
                + " antiFraud=" + s.antiFraud
                + " verifyApp=" + s.verifyApp;
    }
}
