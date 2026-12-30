package dev.probe.normsg;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * Tiny read-only bridge so the hooked process can obtain the module settings
 * without XSharedPreferences (which is unreliable on recent LSPosed builds).
 */
public class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "dev.probe.normsg.config";
    public static final String METHOD_GET = "get";
    public static final String METHOD_REPORT_RISK = "report_risk";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle b = new Bundle();
        if (METHOD_REPORT_RISK.equals(method)) {
            try {
                String pkg = extras != null ? extras.getString("pkg", arg) : arg;
                String source = extras != null ? extras.getString("source", "hook") : "hook";
                CapturedRiskStore.recordCaptured(getContext(), pkg, source);
                b.putBoolean("ok", true);
            } catch (Throwable ignore) {
                b.putBoolean("ok", false);
            }
            return b;
        }
        if (!METHOD_GET.equals(method)) return b;
        android.content.SharedPreferences p = Settings.of(getContext());
        b.putBoolean(Settings.KEY_PROVIDER, p.getBoolean(Settings.KEY_PROVIDER, true));
        b.putBoolean(Settings.KEY_ANTI_FRAUD, p.getBoolean(Settings.KEY_ANTI_FRAUD, true));
        b.putBoolean(Settings.KEY_PM_FULL_SCORE, p.getBoolean(Settings.KEY_PM_FULL_SCORE, true));
        b.putBoolean(Settings.KEY_PM_VIRUS_SAFE, p.getBoolean(Settings.KEY_PM_VIRUS_SAFE, true));
        b.putBoolean(Settings.KEY_PM_INSTALL_RISK, p.getBoolean(Settings.KEY_PM_INSTALL_RISK, true));
        b.putBoolean(Settings.KEY_PM_FAMILY_GUARD, p.getBoolean(Settings.KEY_PM_FAMILY_GUARD, true));
        b.putBoolean(Settings.KEY_PM_NO_MEM_ALERT, p.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false));

        b.putBoolean(Settings.KEY_PKG_HIDE_ENABLED, p.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true));
        b.putBoolean(Settings.KEY_PKG_HIDE_AUTO_ADD, p.getBoolean(Settings.KEY_PKG_HIDE_AUTO_ADD, false));
        b.putString(Settings.KEY_PKG_HIDE_BLACKLIST, p.getString(Settings.KEY_PKG_HIDE_BLACKLIST, ""));
        b.putBoolean(Settings.KEY_TARGET_PM, p.getBoolean(Settings.KEY_TARGET_PM, true));
        b.putBoolean(Settings.KEY_TARGET_FG, p.getBoolean(Settings.KEY_TARGET_FG, true));
        b.putBoolean(Settings.KEY_TARGET_SG, p.getBoolean(Settings.KEY_TARGET_SG, true));
        b.putBoolean(Settings.KEY_TARGET_INSTALLER, p.getBoolean(Settings.KEY_TARGET_INSTALLER, true));
        b.putBoolean(Settings.KEY_TARGET_REMOTE_GUARD, p.getBoolean(Settings.KEY_TARGET_REMOTE_GUARD, true));
        b.putBoolean(Settings.KEY_TARGET_SECURE_PAY, p.getBoolean(Settings.KEY_TARGET_SECURE_PAY, true));
        return b;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
