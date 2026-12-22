package dev.probe.normsg;

/**
 * 反检测：隐藏注入痕迹。
 *
 * 自 2026-12-22 起，框架层隐藏逻辑（PackageManager / ActivityManager / 调用栈与异常打印 /
 * ClassLoader 文本净化 / ClassLoader.loadClass 拦截）已移植作者 WxHelper 4.0/4.1 的
 * ModuleHidePolicy + ModuleHideHook（见 HidePolicy.kt / HideFramework.kt）。
 *
 * 保留本类作为 ProbeHook 的稳定入口：xposed_init、ProbeHook 与已发布的 ohide APK
 * 均按 `StealthHook.install(ClassLoader)` 调用，签名不可改。
 */
final class StealthHook {

    private StealthHook() {
    }

    static void install(ClassLoader cl) {
        HidePolicy.INSTANCE.setCoexistMode(Config.isCoexist());
        HideFramework.INSTANCE.install(cl);
    }
}
