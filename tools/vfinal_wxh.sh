#!/system/bin/sh
monkey -p com.mfxiao.wxhelper -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 5
echo "wxhelper pid=$(pidof com.mfxiao.wxhelper)"
echo "wx pid=$(pidof com.tencent.mm) maps=$(grep -c normsg_guard /proc/$(pidof com.tencent.mm 2>/dev/null)/maps 2>/dev/null)"
setprop persist.sys.wxh.log 0
echo "log prop=$(getprop persist.sys.wxh.log)"