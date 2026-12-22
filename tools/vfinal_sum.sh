#!/system/bin/sh
echo "== 当前状态总结 =="
echo "so md5: $(md5sum /data/adb/modules/normsg_guard_zygisk/zygisk/arm64-v8a.so | awk '{print $1}')"
echo "wx: pid=$(pidof com.tencent.mm) maps=$(grep -c normsg_guard /proc/$(pidof com.tencent.mm 2>/dev/null)/maps 2>/dev/null)"
echo "wxhelper: pid=$(pidof com.mfxiao.wxhelper)"
SS=$(pidof system_server | awk '{print $1}')
echo "system_server maps=$(grep -c normsg_guard_zygisk /proc/$SS/maps 2>/dev/null)"
SP=$(pidof com.android.settings | awk '{print $1}')
echo "settings maps=$( [ -n "$SP" ] && grep -c normsg_guard_zygisk /proc/$SP/maps )"
echo "== 状态串（找 wechat_installed 等）=="
logcat -d 2>/dev/null | grep -E 'wechat_installed|wechat_adapted|wechat_vc' | tail -2
echo "== 控制台 status =="
/data/adb/modules/normsg_guard_zygisk/bin/wxh_ctl.sh status | cut -c1-420