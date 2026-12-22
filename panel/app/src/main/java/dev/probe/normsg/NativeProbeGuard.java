package dev.probe.normsg;

import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * B 组：微信主动探测项的 Java 层中和（复刻 WxHelper 1.4 的 B1/B2/B3 意图）。
 *
 * B1 WCProbe   —— com.tencent.mm.normsg.WCProbe$Info 的环境状态查询
 * B2 Normsg    —— com.tencent.mm.normsg.c$p 里返回 boolean/int 的环境判定
 * B3 Tinker    —— com.tencent.mm.app.j3.a(StackTraceElement[]) 的 Xposed 栈检测
 *
 * 检测到 Xposed 时 WeChat 会清理 Tinker 补丁（j3.c → sn0.n.c/a/b），
 * 这正是之前反复遇到的 Tinker 崩溃循环来源，因此 B3 必须中和。
 */
final class NativeProbeGuard {

    private static final String TAG = "NormsgProbe";

    /** c$p 中语义为"环境风险判断"的 native：返回 false 表示"未发现异常"。 */
    private static final Set<String> ENV_BOOL_NATIVES = new HashSet<>(Arrays.asList(
            "ab", "ag", "ah", "ai", "aj", "al"));

    /** c$p 中返回 int 的环境等级：归零。 */
    private static final Set<String> ENV_INT_NATIVES = new HashSet<>(Arrays.asList("ao"));

    private NativeProbeGuard() {
    }

    static void install(ClassLoader cl) {
        hookTinkerStackCheck(cl);
        hookWcProbeInfo(cl);
        hookWcProbeSpecial(cl);
        hookNormsgCallbacks(cl);
        hookNativeEnvChecks(cl);
    }

    // ------------------------------------------------------------ B3 Tinker

    private static void hookTinkerStackCheck(ClassLoader cl) {
        try {
            Class<?> j3 = XposedHelpers.findClassIfExists("com.tencent.mm.app.j3", cl);
            if (j3 == null) {
                Log.w(TAG, "B3 skip: com.tencent.mm.app.j3 not found");
                return;
            }
            int n = 0;
            for (Method m : j3.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                if (!m.getName().equals("a")) continue;
                if (m.getParameterCount() != 1) continue;
                if (m.getParameterTypes()[0] != StackTraceElement[].class) continue;
                if (m.getReturnType() != boolean.class) continue;
                XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                    @Override
                    protected Object replaceHookedMethod(MethodHookParam p) {
                        // 始终认为"栈里没有 Xposed"，避免 WeChat 清理 Tinker 补丁
                        return false;
                    }
                });
                n++;
            }
            Log.i(TAG, "B3 Tinker stack check hooked: " + n);
        } catch (Throwable t) {
            Log.w(TAG, "B3 skip: " + t);
        }
    }

    // ------------------------------------------------------------ B1 WCProbe

    private static void hookWcProbeInfo(ClassLoader cl) {
        try {
            Class<?> info = XposedHelpers.findClassIfExists(
                    "com.tencent.mm.normsg.WCProbe$Info", cl);
            if (info == null) {
                Log.w(TAG, "B1 skip: WCProbe$Info not found");
                return;
            }
            int n = 0;
            for (Method m : info.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                String name = m.getName();
                Class<?> ret = m.getReturnType();
                if (ret == boolean.class && m.getParameterCount() == 0) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return false;
                        }
                    });
                    n++;
                } else if (ret == int.class && m.getParameterCount() == 0) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return 0;
                        }
                    });
                    n++;
                }
            }
            Log.i(TAG, "B1 WCProbe$Info neutralized: " + n);
        } catch (Throwable t) {
            Log.w(TAG, "B1 skip: " + t);
        }
    }

    // ------------------------------------------------------------ B1 WCProbe 特殊签名

    /**
     * 他的 wd1(8)/wd1(9) 两个专用 hook：
     *  - g(Intent) -> byte[]          PACKAGE_ADDED 广播拦截（返回空 payload）
     *  - o(String, boolean) -> String ClientCheck 净化（抹掉模块痕迹）
     */
    private static void hookWcProbeSpecial(ClassLoader cl) {
        try {
            Class<?> info = XposedHelpers.findClassIfExists(
                    "com.tencent.mm.normsg.WCProbe$Info", cl);
            if (info == null) return;
            int n = 0;
            for (Method m : info.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] ps = m.getParameterTypes();
                Class<?> ret = m.getReturnType();
                if (ps.length == 1 && ps[0] == android.content.Intent.class
                        && ret == byte[].class) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return new byte[0];
                        }
                    });
                    n++;
                } else if (ps.length == 2 && ps[0] == String.class
                        && ps[1] == boolean.class && ret == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object r = p.getResult();
                            if (r instanceof String) {
                                String s = scrubString((String) r);
                                if (s != r) p.setResult(s);
                            }
                        }
                    });
                    n++;
                }
            }
            Log.i(TAG, "B1 WCProbe special hooked: " + n);
        } catch (Throwable t) {
            Log.w(TAG, "B1 special skip: " + t);
        }
    }

    // ------------------------------------------------------------ B2 Normsg 回调

    /**
     * 对应他的 ku(25)/ku(26)：
     *  - 无参且返回 List 的静态方法（回调列表）→ 返回空列表
     *  - (Context, String) -> String（应用标签探测）→ 净化返回值
     */
    private static void hookNormsgCallbacks(ClassLoader cl) {
        try {
            Class<?> q = XposedHelpers.findClassIfExists("com.tencent.mm.normsg.c$q", cl);
            if (q == null) {
                Log.w(TAG, "B2 skip: c$q not found");
                return;
            }
            int n = 0;
            for (Method m : q.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] ps = m.getParameterTypes();
                Class<?> ret = m.getReturnType();
                if (ps.length == 0 && java.util.List.class.isAssignableFrom(ret)) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return new java.util.ArrayList<>(0);
                        }
                    });
                    n++;
                } else if (ps.length == 2 && ps[0] == android.content.Context.class
                        && ps[1] == String.class && ret == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object r = p.getResult();
                            if (r instanceof String) {
                                String s = scrubString((String) r);
                                if (s != r) p.setResult(s);
                            }
                        }
                    });
                    n++;
                }
            }
            Log.i(TAG, "B2 normsg callbacks hooked: " + n);
        } catch (Throwable t) {
            Log.w(TAG, "B2 callbacks skip: " + t);
        }
    }

    private static String scrubString(String s) {
        if (s == null || s.isEmpty()) return s;
        String out = s;
        for (String marker : new String[]{
                "dev.probe.normsg", "de.robv.android.xposed", "org.lsposed",
                "io.github.lsposed", "lsposed", "LSPHooker", "wxhelper"}) {
            if (out.toLowerCase().contains(marker.toLowerCase())) {
                out = out.replace(marker, "");
            }
        }
        return out;
    }

    // ------------------------------------------------------------ B2 Normsg natives

    private static void hookNativeEnvChecks(ClassLoader cl) {
        try {
            Class<?> bridge = XposedHelpers.findClassIfExists("com.tencent.mm.normsg.c$p", cl);
            if (bridge == null) {
                Log.w(TAG, "B2 skip: c$p not found");
                return;
            }
            int n = 0;
            for (Method m : bridge.getDeclaredMethods()) {
                if (!Modifier.isNative(m.getModifiers()) || !Modifier.isStatic(m.getModifiers())) continue;
                String name = m.getName();
                Class<?> ret = m.getReturnType();
                if (ret == boolean.class && ENV_BOOL_NATIVES.contains(name)) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return false;
                        }
                    });
                    n++;
                } else if (ret == int.class && ENV_INT_NATIVES.contains(name)) {
                    XposedBridge.hookMethod(m, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            return 0;
                        }
                    });
                    n++;
                }
            }
            Log.i(TAG, "B2 normsg env natives neutralized: " + n);
        } catch (Throwable t) {
            Log.w(TAG, "B2 skip: " + t);
        }
    }
}
