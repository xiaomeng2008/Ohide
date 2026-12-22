package dev.probe.normsg;

import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Blocks the OPPO phone manager's anti-fraud *reporting* path.
 *
 * Ported from the standalone "反诈上报阻断" (com.eta.afb) module:
 *  - silences the AI voice-call detect statistics
 *  - drops nearx TrackApi.E events for app id 20092 whose names look fraud-related
 *
 * Local features (risk dialog / notification) are intentionally left alone.
 */
final class AntiFraud {

    private static final String TAG = "NormsgProbe";
    private static final String TRACK_APP_ID = "20092";

    private static final String CLS_AI_STATS =
            "com.oplus.phonemanager.aivoicecalldetect.utils.AiDetectStatistics";
    private static final String CLS_AI_DCS =
            "com.oplus.phonemanager.aivoicecalldetect.utils.AiVoiceDetectDCSUtils";
    private static final String CLS_TRACK_API = "com.oplus.nearx.track.TrackApi";

    private static final String[] BLOCK_PREFIX = {"anti_fraud", "ai_detect", "fraud"};
    private static final Set<String> BLOCK_EXACT = new HashSet<>(Arrays.asList(
            "anti_fraud_switches",
            "anti_fraud_events_count",
            "anti_fraud_master_switche",
            "anti_fraud_handle_event",
            "anti_fraud_false_report_event",
            "ai_detect_result_event",
            "ai_detect_voip_app_outside_lists"));

    private AntiFraud() {
    }

    static void install(ClassLoader cl) {
        // AI voice-call detection statistics: silence every static void
        silenceStaticVoid(cl, CLS_AI_STATS, null);
        // PM 17.9.3 upload entry points
        silenceStaticVoid(cl, CLS_AI_DCS, new HashSet<>(Arrays.asList(
                "uploadDetectInfo", "uploadDetectInfo$default",
                "uploadSwitches", "uploadSwitches$default")));
        // legacy obfuscated names used by older phone manager builds
        silenceStaticVoid(cl, CLS_AI_DCS, new HashSet<>(Arrays.asList("m", "n")));
        hookTrackSink(cl);
        // PM 17.12.x: nearx TrackApi was replaced by the obus SDK (com.oplus.drs.track)
        hookDrsTrackSink(cl);
    }

    private static void silenceStaticVoid(ClassLoader cl, String cls, Set<String> only) {
        try {
            Class<?> c = XposedHelpers.findClass(cls, cl);
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                if (m.getReturnType() != void.class) continue;
                if (only != null && !only.contains(m.getName())) continue;
                final String label = cls.substring(cls.lastIndexOf('.') + 1) + "#" + m.getName();
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!Config.isAntiFraud()) return;
                        p.setResult(null);
                        Log.w(TAG, "AFB silence " + label);
                    }
                });
                n++;
            }
            Log.i(TAG, "AFB " + cls.substring(cls.lastIndexOf('.') + 1) + " -> " + n + " silenced");
        } catch (Throwable t) {
            Log.i(TAG, "AFB skip " + cls + ": " + t);
        }
    }

    private static void hookTrackSink(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_TRACK_API, cl);
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!"E".equals(m.getName())) continue;
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length < 2 || ps[0] != String.class || ps[1] != String.class) continue;
                if (m.getReturnType() != void.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!Config.isAntiFraud()) return;
                        Object appId = p.args[0];
                        Object event = p.args[1];
                        if (!TRACK_APP_ID.equals(String.valueOf(appId))) return;
                        if (!blocked(event)) return;
                        p.setResult(null);
                        Log.w(TAG, "AFB blocked track event: " + event);
                    }
                });
                n++;
            }
            Log.i(TAG, "AFB TrackApi.E -> " + n + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, "AFB skip TrackApi: " + t);
        }
    }

    /**
     * PM 17.12.x reporting sink: com.oplus.drs.track.TrackWrapper#track(group, event, ...).
     * The old nearx TrackApi is gone; DCS/obus SDK emits the same anti-fraud events here.
     */
    private static void hookDrsTrackSink(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.drs.track.TrackWrapper", cl);
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!"track".equals(m.getName())) continue;
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length < 2 || ps[0] != String.class || ps[1] != String.class) continue;
                if (m.getReturnType() != void.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!Config.isAntiFraud()) return;
                        Object group = p.args[0];
                        Object event = p.args[1];
                        if (!blocked(event) && !blocked(group)) return;
                        p.setResult(null);
                        Log.w(TAG, "AFB blocked drs track: " + group + "/" + event);
                    }
                });
                n++;
            }
            Log.i(TAG, "AFB drs TrackWrapper.track -> " + n + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, "AFB skip drs track: " + t);
        }
    }

    private static boolean blocked(Object event) {
        if (!(event instanceof String)) return false;
        String s = (String) event;
        if (s.isEmpty()) return false;
        if (BLOCK_EXACT.contains(s)) return true;
        String lower = s.toLowerCase(Locale.ROOT);
        for (String pre : BLOCK_PREFIX) {
            if (lower.startsWith(pre)) return true;
        }
        return false;
    }
}
