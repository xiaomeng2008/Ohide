package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/** Shared preference keys used both by the UI app and by the libxposed remote prefs / property bridge. */
public final class Settings {

    public static final String PREFS = "normsg";
    public static final String PKG = "dev.probe.normsg";

    public static final String KEY_PROVIDER = "provider";
    public static final String KEY_ANTI_FRAUD = "anti_fraud";
    public static final String KEY_PM_FULL_SCORE = "pm_full_score";
    public static final String KEY_PM_VIRUS_SAFE = "pm_virus_safe";
    public static final String KEY_PM_INSTALL_RISK = "pm_install_risk";
    public static final String KEY_PM_FAMILY_GUARD = "pm_family_guard";
    public static final String KEY_PM_NO_MEM_ALERT = "pm_no_mem_alert";

    public static final String KEY_PKG_HIDE_ENABLED = "pkg_hide_enabled";
    public static final String KEY_PKG_HIDE_AUTO_ADD = "pkg_hide_auto_add";
    public static final String KEY_PKG_HIDE_BLACKLIST = "pkg_hide_blacklist";
    public static final String KEY_PKG_HIDE_CAPTURED = "pkg_hide_captured";

    public static final String KEY_TARGET_PM = "pkg_hide_target_pm";
    public static final String KEY_TARGET_FG = "pkg_hide_target_fg";
    public static final String KEY_TARGET_SG = "pkg_hide_target_sg";
    public static final String KEY_TARGET_INSTALLER = "pkg_hide_target_installer";
    public static final String KEY_TARGET_REMOTE_GUARD = "pkg_hide_target_remote_guard";
    public static final String KEY_TARGET_SECURE_PAY = "pkg_hide_target_secure_pay";

    private static final String TAG = "NormsgProbe";
    private static final AtomicBoolean SERVICE_INIT = new AtomicBoolean(false);
    private static volatile SharedPreferences sRemotePrefs;
    private static volatile Context sAppContext;

    private Settings() {}

    public static SharedPreferences of(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Register libxposed XposedService listener once from the UI process so preference writes
     * are pushed directly to remote preferences (while keeping local MODE_PRIVATE prefs synced).
     */
    public static void initRemoteService(Context ctx) {
        if (ctx == null) return;
        sAppContext = ctx.getApplicationContext();
        if (!SERVICE_INIT.compareAndSet(false, true)) return;
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService service) {
                    try {
                        SharedPreferences rp = service.getRemotePreferences(PREFS);
                        sRemotePrefs = rp;
                        Context app = sAppContext;
                        if (app != null) {
                            seedRemoteIfEmpty(of(app), rp);
                        }
                        Log.i(TAG, "libxposed XposedService bound: "
                                + service.getFrameworkName() + " " + service.getFrameworkVersion()
                                + " (api=" + service.getApiVersion() + ")");
                    } catch (Throwable t) {
                        Log.w(TAG, "libxposed getRemotePreferences failed: " + t);
                    }
                }

                @Override
                public void onServiceDied(XposedService service) {
                    sRemotePrefs = null;
                    Log.w(TAG, "libxposed XposedService died");
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "libxposed registerListener failed: " + t);
        }
    }

    private static void seedRemoteIfEmpty(SharedPreferences local, SharedPreferences remote) {
        if (local == null || remote == null) return;
        try {
            Map<String, ?> existing = remote.getAll();
            if (existing != null && !existing.isEmpty()) return;
            Map<String, ?> all = local.getAll();
            if (all == null || all.isEmpty()) return;
            SharedPreferences.Editor ed = remote.edit();
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
                else if (v instanceof String) ed.putString(k, (String) v);
                else if (v instanceof Integer) ed.putInt(k, (Integer) v);
                else if (v instanceof Long) ed.putLong(k, (Long) v);
                else if (v instanceof Float) ed.putFloat(k, (Float) v);
                else if (v instanceof Set<?>) {
                    @SuppressWarnings("unchecked")
                    Set<String> set = (Set<String>) v;
                    ed.putStringSet(k, set);
                }
            }
            ed.apply();
            Log.i(TAG, "Seeded " + all.size() + " keys into libxposed remote preferences");
        } catch (Throwable t) {
            Log.w(TAG, "seedRemoteIfEmpty failed: " + t);
        }
    }

    public static boolean get(Context ctx, String key, boolean def) {
        return of(ctx).getBoolean(key, def);
    }

    public static void set(Context ctx, String key, boolean value) {
        of(ctx).edit().putBoolean(key, value).apply();
        SharedPreferences rp = sRemotePrefs;
        if (rp != null) {
            try {
                rp.edit().putBoolean(key, value).apply();
            } catch (Throwable ignore) {
            }
        }
    }

    public static void putString(Context ctx, String key, String value) {
        of(ctx).edit().putString(key, value).apply();
        SharedPreferences rp = sRemotePrefs;
        if (rp != null) {
            try {
                rp.edit().putString(key, value).apply();
            } catch (Throwable ignore) {
            }
        }
    }
}
