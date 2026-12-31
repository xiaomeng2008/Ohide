package dev.probe.normsg;

import android.app.Notification;
import android.os.Bundle;
import android.util.Log;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Hides USB debugging / ADB / Developer Options state from scoped ColorOS / OnePlus
 * security packages (Phone Manager, SafeCenter, SecurityGuard, SecurityPermission)
 * and suppresses Phone Manager's "建議關閉 USB 偵錯模式" warning notification.
 *
 * Intentionally NOT installed in system_server or com.android.settings so real ADB
 * and Developer Options remain fully functional.
 */
final class UsbDebugHide {

    private static final String TAG = "NormsgProbe";
    private static final long LOG_THROTTLE_MS = 15_000L;
    private static volatile long lastLogMs = 0L;

    private static final Set<String> HIDDEN_SETTING_KEYS = new HashSet<>(Arrays.asList(
            "adb_enabled",
            "adb_wifi_enabled",
            "development_settings_enabled"
    ));

    private static final Set<String> USB_STATE_PROPS = new HashSet<>(Arrays.asList(
            "sys.usb.state",
            "sys.usb.config",
            "persist.sys.usb.config"
    ));

    private static final String[] USB_ALERT_PHRASES = {
            "建議關閉 usb 偵錯",
            "建议关闭 usb 调试",
            "關閉 usb 偵錯模式",
            "关闭 usb 调试模式",
            "usb 偵錯模式",
            "usb 调试模式",
            "usb debugging"
    };

    private static final String[] USB_RISK_CUES = {
            "建議關閉", "建议关闭", "風險", "风险", "惡意", "恶意",
            "非開發人員", "非开发人员", "recommend", "turn off", "disable"
    };

    private static final ThreadLocal<Boolean> IN_PROP_HOOK = new ThreadLocal<>();

    private UsbDebugHide() {
    }

    static void install(ClassLoader cl, final String pkg) {
        hookSettingsClass(cl, "android.provider.Settings$Global", pkg);
        hookSettingsClass(cl, "android.provider.Settings$Secure", pkg);
        hookSystemProperties(cl, pkg);
        hookNotificationManager(cl, "android.app.NotificationManager", pkg);
        hookNotificationManager(cl, "androidx.core.app.NotificationManagerCompat", pkg);
        Log.i(TAG, "UsbDebugHide installed for " + pkg);
        safeXLog("UsbDebugHide installed for " + pkg);
    }

    private static boolean isActive(String pkg) {
        // Reuses the existing target switch so disabling Phone Manager / Security
        // toggles in the Ohide panel cleanly pauses USB debug hiding as well.
        return PackageHideConfig.isEnabledFor(pkg);
    }

    private static void hookSettingsClass(ClassLoader cl, final String clsName, final String pkg) {
        try {
            Class<?> cls = XposedCompat.findClass(clsName, cl);
            XposedCompat.hookAllMethods(cls, "getInt", new XposedCompat.HookCallback() {
                @Override
                protected void before(XposedCompat.Param p) {
                    if (isHiddenKey(p.args) && isActive(pkg)) {
                        p.setResult(0);
                        logThrottled("UsbDebugHide [" + pkg + "] " + clsName + ".getInt(" + p.args[1] + ") -> 0");
                    }
                }
            });
            XposedCompat.hookAllMethods(cls, "getString", new XposedCompat.HookCallback() {
                @Override
                protected void before(XposedCompat.Param p) {
                    if (isHiddenKey(p.args) && isActive(pkg)) {
                        p.setResult("0");
                        logThrottled("UsbDebugHide [" + pkg + "] " + clsName + ".getString(" + p.args[1] + ") -> 0");
                    }
                }
            });
            XposedCompat.hookAllMethods(cls, "getStringForUser", new XposedCompat.HookCallback() {
                @Override
                protected void before(XposedCompat.Param p) {
                    if (isHiddenKey(p.args) && isActive(pkg)) {
                        p.setResult("0");
                        logThrottled("UsbDebugHide [" + pkg + "] " + clsName + ".getStringForUser(" + p.args[1] + ") -> 0");
                    }
                }
            });
        } catch (Throwable t) {
            Log.i(TAG, "UsbDebugHide skip " + clsName + ": " + t);
        }
    }

    private static boolean isHiddenKey(Object[] args) {
        return args != null && args.length >= 2
                && args[1] instanceof String
                && HIDDEN_SETTING_KEYS.contains(args[1]);
    }

    private static void hookSystemProperties(ClassLoader cl, final String pkg) {
        try {
            Class<?> sp = XposedCompat.findClass("android.os.SystemProperties", cl);
            XposedCompat.hookAllMethods(sp, "get", new XposedCompat.HookCallback() {
                @Override
                protected void before(XposedCompat.Param p) {
                    if (Boolean.TRUE.equals(IN_PROP_HOOK.get())) return;
                    if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String key = (String) p.args[0];
                    if (!"init.svc.adbd".equals(key)) return;
                    IN_PROP_HOOK.set(Boolean.TRUE);
                    try {
                        if (isActive(pkg)) {
                            p.setResult("stopped");
                            logThrottled("UsbDebugHide [" + pkg + "] SystemProperties.get(init.svc.adbd) -> stopped");
                        }
                    } finally {
                        IN_PROP_HOOK.remove();
                    }
                }

                @Override
                protected void after(XposedCompat.Param p) {
                    if (Boolean.TRUE.equals(IN_PROP_HOOK.get())) return;
                    if (p.hasThrowable() || p.args == null || p.args.length == 0
                            || !(p.args[0] instanceof String)) return;
                    String key = (String) p.args[0];
                    if (!USB_STATE_PROPS.contains(key)) return;
                    Object res = p.getResult();
                    if (!(res instanceof String)) return;
                    String val = (String) res;
                    if (!val.contains("adb")) return;
                    IN_PROP_HOOK.set(Boolean.TRUE);
                    try {
                        if (isActive(pkg)) {
                            String sanitized = stripAdbToken(val);
                            p.setResult(sanitized);
                            logThrottled("UsbDebugHide [" + pkg + "] " + key + ": " + val + " -> " + sanitized);
                        }
                    } finally {
                        IN_PROP_HOOK.remove();
                    }
                }
            });
        } catch (Throwable t) {
            Log.i(TAG, "UsbDebugHide skip SystemProperties: " + t);
        }
    }

    static String stripAdbToken(String raw) {
        if (raw == null || raw.isEmpty()) return "none";
        StringBuilder out = new StringBuilder();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty() || "adb".equalsIgnoreCase(trimmed)) continue;
            if (out.length() > 0) out.append(',');
            out.append(trimmed);
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    private static void hookNotificationManager(ClassLoader cl, final String clsName, final String pkg) {
        try {
            Class<?> nm = XposedCompat.findClass(clsName, cl);
            XposedCompat.HookCallback cb = new XposedCompat.HookCallback() {
                @Override
                protected void before(XposedCompat.Param p) {
                    if (!isActive(pkg)) return;
                    Notification n = findNotification(p.args);
                    if (n == null) return;
                    if (isUsbDebugWarningNotification(n)) {
                        p.setResult(null);
                        logThrottled("UsbDebugHide [" + pkg + "] suppressed USB debug warning notification via "
                                + clsName + " ch=" + safeChannel(n));
                    }
                }
            };
            XposedCompat.hookAllMethods(nm, "notify", cb);
            XposedCompat.hookAllMethods(nm, "notifyAsUser", cb);
        } catch (Throwable t) {
            Log.i(TAG, "UsbDebugHide skip " + clsName + ": " + t);
        }
    }

    private static Notification findNotification(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof Notification) return (Notification) a;
        }
        return null;
    }

    private static String safeChannel(Notification n) {
        try {
            String ch = n.getChannelId();
            return ch == null ? "" : ch;
        } catch (Throwable ignore) {
            return "";
        }
    }

    private static boolean isUsbDebugWarningNotification(Notification n) {
        Bundle ex = n.extras;
        if (ex == null) return false;
        StringBuilder sb = new StringBuilder();
        appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_TITLE));
        appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_TEXT));
        appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        appendCharSeq(sb, ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sb.length() == 0) return false;
        String low = sb.toString().toLowerCase(Locale.ROOT);
        boolean mentionsUsbDebug = false;
        for (String phrase : USB_ALERT_PHRASES) {
            if (low.contains(phrase)) {
                mentionsUsbDebug = true;
                break;
            }
        }
        if (!mentionsUsbDebug) return false;
        for (String cue : USB_RISK_CUES) {
            if (low.contains(cue)) return true;
        }
        return false;
    }

    private static void appendCharSeq(StringBuilder sb, CharSequence cs) {
        if (cs != null && cs.length() > 0) sb.append(cs).append(' ');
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
            XposedCompat.log(msg);
        } catch (Throwable ignore) {
        }
    }
}
