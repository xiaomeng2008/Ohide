package dev.probe.normsg;

import android.app.Dialog;
import android.app.Notification;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Suppresses low-storage / low-RAM / memory-critical notifications and popups inside
 * com.coloros.phonemanager when the user enables "禁止提醒手机内存告急通知/弹窗".
 *
 * Strictly scoped behind BoostFlags.noMemAlert() || Config.isNoMemAlert().
 */
final class MemoryAlertBlock {

    private static final String TAG = "NormsgProbe";
    private static final long LOG_THROTTLE_MS = 10_000L;
    private static volatile long lastLogMs = 0L;

    private static final String[] ALERT_KEYWORDS = {
            "内存告急", "記憶體告急",
            "内存不足", "記憶體不足",
            "运行内存", "隨機存取記憶體", "随机存取内存",
            "空间不足", "空間不足",
            "存储空间", "儲存空間",
            "存储已满", "儲存已滿",
            "可用空间", "可用空間",
            "清理加速", "空間清理", "空间清理",
            "占用超过", "佔用超過",
            "low storage", "storage full", "storage running out",
            "low memory", "memory critical", "memory full", "out of space"
    };

    private static final String[] CHANNEL_KEYWORDS = {
            "storage", "space", "memory", "ram", "clean", "clear", "junk", "lowmem"
    };

    private MemoryAlertBlock() {
    }

    static void install(ClassLoader cl) {
        hookNotificationManager(cl, "android.app.NotificationManager");
        hookNotificationManager(cl, "androidx.core.app.NotificationManagerCompat");
        hookDialogShow(cl);
    }

    /**
     * Minimal, fail-safe hook for android (system_server) to suppress the system
     * low-storage notification (pkg="android", id=23, channel="ALERTS": "可用空間不足，手機效能下降。").
     * Requires user to enable "系统框架" (android) in LSPosed scope and reboot once.
     */
    static void installSystemServer(ClassLoader cl) {
        try {
            Class<?> nms = XposedHelpers.findClass(
                    "com.android.server.notification.NotificationManagerService", cl);
            XposedBridge.hookAllMethods(nms, "enqueueNotificationInternal", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isEnabled()) return;
                        Object[] args = p.args;
                        if (args == null || args.length < 5) return;
                        String pkg = args[0] instanceof String ? (String) args[0] : "";
                        if (!"android".equals(pkg)) return;
                        Integer id = null;
                        for (Object a : args) {
                            if (a instanceof Integer) {
                                id = (Integer) a;
                                break;
                            }
                        }
                        Notification n = findNotification(args);
                        if (n == null) return;
                        String ch = safeChannel(n);
                        boolean isLowStorageId = id != null && id == 23;
                        boolean isAlertsLowStorage = "ALERTS".equals(ch)
                                && isMemoryAlertNotification(findTag(args), n);
                        if (isLowStorageId || isAlertsLowStorage) {
                            p.setResult(null);
                            logThrottled("MemAlert [system_server] suppressed pkg=android id="
                                    + id + " ch=" + ch);
                        }
                    } catch (Throwable ignore) {
                        // Never destabilize system_server.
                    }
                }
            });
            safeXLog("MemAlert [system_server] NotificationManagerService hook ready");
        } catch (Throwable t) {
            safeXLog("MemAlert [system_server] skip: " + t);
        }
    }

    private static boolean isEnabled() {
        return BoostFlags.noMemAlert() || Config.isNoMemAlert();
    }

    private static void hookNotificationManager(ClassLoader cl, final String clsName) {
        try {
            Class<?> nm = XposedHelpers.findClass(clsName, cl);
            XposedBridge.hookAllMethods(nm, "notify", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isEnabled()) return;
                    Notification n = findNotification(p.args);
                    if (n == null) return;
                    String tag = findTag(p.args);
                    if (isMemoryAlertNotification(tag, n)) {
                        p.setResult(null);
                        logThrottled("MemAlert suppressed notification via " + clsName
                                + " | ch=" + safeChannel(n) + " | tag=" + tag);
                    }
                }
            });
            XposedBridge.hookAllMethods(nm, "notifyAsUser", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isEnabled()) return;
                    Notification n = findNotification(p.args);
                    if (n == null) return;
                    String tag = findTag(p.args);
                    if (isMemoryAlertNotification(tag, n)) {
                        p.setResult(null);
                        logThrottled("MemAlert suppressed notifyAsUser via " + clsName
                                + " | ch=" + safeChannel(n) + " | tag=" + tag);
                    }
                }
            });
            Log.i(TAG, "MemAlert notification hook ready: " + clsName);
            safeXLog("MemAlert notification hook ready: " + clsName);
        } catch (Throwable t) {
            Log.i(TAG, "MemAlert skip " + clsName + ": " + t);
        }
    }

    private static void hookDialogShow(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Dialog.class, "show", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isEnabled()) return;
                    if (!(p.thisObject instanceof Dialog)) return;
                    Dialog d = (Dialog) p.thisObject;
                    Window w = d.getWindow();
                    View decor = w != null ? w.getDecorView() : null;
                    if (decor == null) return;
                    String text = collectText(decor, new StringBuilder(), 0).toString();
                    if (matchesKeyword(text, ALERT_KEYWORDS)) {
                        p.setResult(null);
                        logThrottled("MemAlert suppressed dialog: " + d.getClass().getSimpleName());
                    }
                }
            });
            Log.i(TAG, "MemAlert dialog hook ready");
            safeXLog("MemAlert dialog hook ready");
        } catch (Throwable t) {
            Log.i(TAG, "MemAlert dialog skip: " + t);
        }
    }

    private static Notification findNotification(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof Notification) return (Notification) a;
        }
        return null;
    }

    private static String findTag(Object[] args) {
        if (args == null) return "";
        for (Object a : args) {
            if (a instanceof String) return (String) a;
        }
        return "";
    }

    private static String safeChannel(Notification n) {
        try {
            String ch = n.getChannelId();
            return ch == null ? "" : ch;
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static boolean isMemoryAlertNotification(String tag, Notification n) {
        StringBuilder sb = new StringBuilder();
        if (tag != null) sb.append(tag).append(' ');
        String ch = safeChannel(n);
        Bundle ex = n.extras;
        if (ex != null) {
            appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_TITLE));
            appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_TEXT));
            appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
            appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }
        String text = sb.toString();
        if (matchesKeyword(text, ALERT_KEYWORDS)) return true;
        String chLow = ch.toLowerCase(Locale.ROOT);
        if (!chLow.isEmpty() && matchesKeyword(chLow, CHANNEL_KEYWORDS)) {
            return matchesKeyword(text, new String[]{"提醒", "警告", "不足", "告急", "佔用", "占用", "清理", "full", "low", "alert", "warn"});
        }
        return false;
    }

    private static void appendCharSeq(StringBuilder sb, CharSequence cs) {
        if (cs != null && cs.length() > 0) sb.append(cs).append(' ');
    }

    private static StringBuilder collectText(View v, StringBuilder sb, int depth) {
        if (v == null || depth > 8 || sb.length() > 600) return sb;
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null && cs.length() > 0) sb.append(cs).append(' ');
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = Math.min(vg.getChildCount(), 40);
            for (int i = 0; i < n; i++) {
                collectText(vg.getChildAt(i), sb, depth + 1);
            }
        }
        return sb;
    }

    private static boolean matchesKeyword(String raw, String[] keywords) {
        if (raw == null || raw.isEmpty()) return false;
        String low = raw.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (low.contains(kw)) return true;
        }
        return false;
    }

    private static void logThrottled(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastLogMs < LOG_THROTTLE_MS) return;
        lastLogMs = now;
        Log.i(TAG, msg);
        safeXLog(msg);
    }

    private static void safeXLog(String msg) {
        try {
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
        }
    }
}
