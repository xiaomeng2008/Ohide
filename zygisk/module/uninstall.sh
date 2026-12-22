#!/system/bin/sh
# 卸载时恢复安装前备份的 Zygisk Next 配置（denylist_enforce / memory_type / linker），并停止 RTC 保活守护进程与清理持久化状态。
ZYGISKSU_DIR="/data/adb/zygisksu"
PERSIST_DIR="/data/adb/.wxhelper_zygisk"
ZYGISKD_BIN="/data/adb/modules/zygisksu/bin/zygiskd"

restore_zygisk_opt() {
  OPT_NAME="$1"
  OPT_FILE="$ZYGISKSU_DIR/$OPT_NAME"
  OPT_BAK="$ZYGISKSU_DIR/.normsg_${OPT_NAME}.bak"

  if [ -f "$OPT_BAK" ]; then
    BAK_VAL="$(tr -d '\r\n\t ' < "$OPT_BAK" 2>/dev/null)"
    cat "$OPT_BAK" > "$OPT_FILE" 2>/dev/null
    rm -f "$OPT_BAK" 2>/dev/null
    if [ -x "$ZYGISKD_BIN" ]; then
      case "${OPT_NAME}:${BAK_VAL}" in
        denylist_enforce:0) "$ZYGISKD_BIN" enforce-denylist disabled >/dev/null 2>&1 || true ;;
        denylist_enforce:1) "$ZYGISKD_BIN" enforce-denylist enabled >/dev/null 2>&1 || true ;;
        denylist_enforce:2) "$ZYGISKD_BIN" enforce-denylist just_umount >/dev/null 2>&1 || true ;;
        memory_type:0) "$ZYGISKD_BIN" memory-type default >/dev/null 2>&1 || true ;;
        memory_type:1) "$ZYGISKD_BIN" memory-type anonymous >/dev/null 2>&1 || true ;;
        linker:0) "$ZYGISKD_BIN" linker system >/dev/null 2>&1 || true ;;
        linker:1) "$ZYGISKD_BIN" linker builtin >/dev/null 2>&1 || true ;;
      esac
    fi
  fi
}

restore_zygisk_opt "denylist_enforce"
restore_zygisk_opt "memory_type"
restore_zygisk_opt "linker"
rm -rf "$PERSIST_DIR" 2>/dev/null

# 卸载伴生模块时优雅停止硬件 RTC 保活守护进程并清理状态目录（含历史旧版目录）。
stop_and_clean_keeper() {
  KDIR="$1"
  KPID_FILE="$2"
  KNAME="$3"
  if [ -d "$KDIR" ]; then
    touch "$KDIR/stop.flag" 2>/dev/null
    if [ -f "$KPID_FILE" ]; then
      OLD_PID="$(cat "$KPID_FILE" 2>/dev/null | tr -dc '0-9')"
      if [ -n "$OLD_PID" ] && [ -r "/proc/$OLD_PID/cmdline" ] && grep -q "$KNAME" "/proc/$OLD_PID/cmdline" 2>/dev/null; then
        kill -TERM "$OLD_PID" 2>/dev/null
        sleep 1
        kill -KILL "$OLD_PID" 2>/dev/null
      fi
    fi
    rm -rf "$KDIR" 2>/dev/null
  fi
}

stop_and_clean_keeper "/data/adb/.perf_syncd" "/data/adb/.perf_syncd/run.pid" "perf_syncd"
stop_and_clean_keeper "/data/adb/wxhelper_sched_keeper" "/data/adb/wxhelper_sched_keeper/keeper.pid" "wxhelper_sched_keeper"
rm -f "/data/adb/service.d/wxhelper_sched_keeper.sh" 2>/dev/null
