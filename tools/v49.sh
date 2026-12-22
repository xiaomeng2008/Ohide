#!/system/bin/sh
echo "uptime: $(uptime)  so=$(md5sum /data/adb/modules/normsg_guard_zygisk/zygisk/arm64-v8a.so | awk '{print $1}')"
echo "== 非目标（settings）=="
am force-stop com.android.settings
sleep 1
am start -n com.android.settings/.Settings >/dev/null 2>&1
sleep 6
SP=$(pidof com.android.settings | awk '{print $1}')
echo "settings pid=$SP maps=$( [ -n "$SP" ] && grep -c normsg_guard_zygisk /proc/$SP/maps )"
echo "system_server maps=$(grep -c normsg_guard_zygisk /proc/$(pidof system_server)/maps)"
echo "== 微信 =="
for i in 1 2 3; do am start -n com.tencent.mm/.ui.LauncherUI >/dev/null 2>&1; sleep 9; WX=$(pidof com.tencent.mm | awk '{print $1}'); [ -n "$WX" ] && break; done
WX=$(pidof com.tencent.mm | awk '{print $1}')
echo "wx pid=$WX maps=$( [ -n "$WX" ] && grep -c normsg_guard_zygisk /proc/$WX/maps )"
echo "== 日志 =="
logcat -d 2>/dev/null | grep -E 'PerfCache: PLT|WxHelper.ZygiskHide: (CFI|Zygisk|控制路径)' | tail -5
echo "崩溃: $(logcat -d 2>/dev/null | grep -cE 'Fatal signal|FATAL EXCEPTION')"