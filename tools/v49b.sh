#!/system/bin/sh
SS=$(pidof system_server | awk '{print $1}')
echo "system_server pid=$SS maps=$(grep -c normsg_guard_zygisk /proc/$SS/maps 2>/dev/null)"
echo "== 再看一遍日志里的 committed =="
logcat -d 2>/dev/null | grep -E 'PLT Hook|committed' | tail -4
echo "== 是否还有针对 committed=0 的报告（状态查询）=="
logcat -d 2>/dev/null | grep -iE 'cfi_ok|wechat_installed|status' | tail -3
echo "== scope.list 测试（确认自定义作用域还能用）=="
CTL=/data/adb/modules/normsg_guard_zygisk/bin/wxh_ctl.sh
$CTL scope-add com.coloros.alarmclock >/dev/null 2>&1
am force-stop com.coloros.alarmclock
monkey -p com.coloros.alarmclock -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 6
P=$(pidof com.coloros.alarmclock | awk '{print $1}')
echo "clock pid=$P maps=$( [ -n "$P" ] && grep -c normsg_guard_zygisk /proc/$P/maps )"
$CTL scope-del com.coloros.alarmclock >/dev/null 2>&1
am force-stop com.coloros.alarmclock
echo "== 崩溃细节 =="
logcat -d 2>/dev/null | grep -E 'Fatal signal|FATAL EXCEPTION' | tail -4