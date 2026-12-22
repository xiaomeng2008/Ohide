package dev.probe.normsg;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared preference keys used both by the UI app and by the hooked process. */
public final class Settings {

    public static final String PREFS = "normsg";
    public static final String PKG = "dev.probe.normsg";

    public static final String KEY_ROOT_SCAN = "root_scan";
    public static final String KEY_PROVIDER  = "provider";
    public static final String KEY_ORIM      = "orim";
    public static final String KEY_ANTI_FRAUD = "anti_fraud";
    public static final String KEY_NATIVE_LOG = "native_log";
    /** 共存模式：与原作者模块同时使用时，关闭会冲突的隐藏项。 */
    public static final String KEY_COEXIST = "coexist";
    public static final String KEY_PM_FULL_SCORE = "pm_full_score";
    public static final String KEY_PM_VIRUS_SAFE = "pm_virus_safe";
    public static final String KEY_PM_INSTALL_RISK = "pm_install_risk";
    public static final String KEY_PM_FAMILY_GUARD = "pm_family_guard";

    private Settings() {}

    public static SharedPreferences of(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean get(Context ctx, String key, boolean def) {
        return of(ctx).getBoolean(key, def);
    }

    public static void set(Context ctx, String key, boolean value) {
        of(ctx).edit().putBoolean(key, value).apply();
    }
}
