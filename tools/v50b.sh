#!/system/bin/sh
echo "== 崩溃是什么 =="
logcat -d 2>/dev/null | grep -E 'Fatal signal|FATAL EXCEPTION' | tail -5
echo "== 确认是我们还是无关进程 =="
logcat -d 2>/dev/null | grep -cE 'normsg_guard|ZygiskHide.*FATAL'