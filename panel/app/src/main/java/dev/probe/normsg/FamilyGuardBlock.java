package dev.probe.normsg;

import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * FamilyGuard receives "安装风险应用" security events from SecurityGuard through its provider.
 * Drop package-installer events before they are stored so installing an app does not leave a
 * risky-install record in FamilyGuard.
 */
final class FamilyGuardBlock {

    private static final String TAG = "NormsgProbe";
    private static final String PROVIDER =
            "com.coloros.familyguard.common.database.provider.FamilyGuardProvider";

    private FamilyGuardBlock() {
    }

    static void install(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(PROVIDER, cl, "insertSecurityEvent",
                    Uri.class, Bundle.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!BoostFlags.familyGuard()) return;
                            Bundle b = p.args.length > 1 && p.args[1] instanceof Bundle
                                    ? (Bundle) p.args[1] : null;
                            if (b == null) return;
                            String source = safeString(b, "source");
                            String sourceName = safeString(b, "sourceName");
                            String description = safeString(b, "description");
                            int type = b.getInt("eventType", -1);
                            int category = b.getInt("category", -1);
                            boolean install = "com.android.packageinstaller".equals(source)
                                    || "com.android.shell".equals(source)
                                    || (type == 1 && category == 2);
                            if (!install) return;
                            for (String k : new String[]{"packageName", "targetPkg", "pkgName", "pkg"}) {
                                String v = safeString(b, k);
                                if (CapturedRiskStore.isValidPackageName(v)) {
                                    CapturedRiskStore.recordFromHook(v, "FamilyGuardBlock");
                                }
                            }
                            if (CapturedRiskStore.isValidPackageName(source)
                                    && !"com.android.packageinstaller".equals(source)
                                    && !"com.android.shell".equals(source)) {
                                CapturedRiskStore.recordFromHook(source, "FamilyGuardBlock");
                            }
                            p.setResult(null);
                            Log.w(TAG, "FG install event dropped: source=" + source
                                    + " name=" + sourceName + " type=" + type
                                    + " category=" + category + " desc=" + description);
                        }
                    });
            Log.i(TAG, "FG install security_event hook ready");
        } catch (Throwable t) {
            Log.i(TAG, "FG security_event hook skip: " + t);
        }
    }

    private static String safeString(Bundle b, String key) {
        try {
            return b.getString(key);
        } catch (Throwable t) {
            return null;
        }
    }
}
