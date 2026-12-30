package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared preference keys used both by the UI app and by the property-bridge scripts. */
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

    private Settings() {}

    @SuppressWarnings("deprecation")
    public static SharedPreferences of(Context ctx) {
        try {
            // Works with LSPosed New XSharedPreferences; falls back to MODE_PRIVATE otherwise.
            return ctx.getSharedPreferences(PREFS, Context.MODE_WORLD_READABLE);
        } catch (Throwable ignore) {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        }
    }

    public static boolean get(Context ctx, String key, boolean def) {
        return of(ctx).getBoolean(key, def);
    }

    public static void set(Context ctx, String key, boolean value) {
        of(ctx).edit().putBoolean(key, value).apply();
    }
}
