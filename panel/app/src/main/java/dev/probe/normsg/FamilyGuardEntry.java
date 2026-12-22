package dev.probe.normsg;

import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Extra xposed_init entry used by the current injected test APK. */
public final class FamilyGuardEntry implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!"com.coloros.familyguard".equals(lp.packageName)) return;
        Log.i("NormsgProbe", "FG entry loaded " + lp.packageName);
        FamilyGuardBlock.install(lp.classLoader);
    }
}
