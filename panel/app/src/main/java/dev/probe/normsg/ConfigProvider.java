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

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle b = new Bundle();
        if (!METHOD_GET.equals(method)) return b;
        android.content.Context ctx = getContext();
        if (ctx == null) return b;
        android.content.SharedPreferences p =
                ctx.getSharedPreferences(Settings.PREFS, android.content.Context.MODE_PRIVATE);
        b.putBoolean(Settings.KEY_ROOT_SCAN, p.getBoolean(Settings.KEY_ROOT_SCAN, true));
        b.putBoolean(Settings.KEY_PROVIDER, p.getBoolean(Settings.KEY_PROVIDER, true));
        b.putBoolean(Settings.KEY_ORIM, p.getBoolean(Settings.KEY_ORIM, false));
        b.putBoolean(Settings.KEY_ANTI_FRAUD, p.getBoolean(Settings.KEY_ANTI_FRAUD, true));
        b.putBoolean(Settings.KEY_NATIVE_LOG, p.getBoolean(Settings.KEY_NATIVE_LOG, false));
        b.putBoolean(Settings.KEY_COEXIST, p.getBoolean(Settings.KEY_COEXIST, false));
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
