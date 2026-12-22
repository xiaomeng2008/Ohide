#!/system/bin/sh
# 伴生模块开机服务脚本：仅当用户在设置中显式开启保活（存在 /data/adb/.perf_syncd/active.flag）时才拉起 perf_syncd。
MODDIR="${0%/*}"
KEEPER_BIN="$MODDIR/bin/perf_syncd"
STATE_DIR="/data/adb/.perf_syncd"
ACTIVE_FLAG="$STATE_DIR/active.flag"
LEGACY_DIR="/data/adb/wxhelper_sched_keeper"
LEGACY_SERVICE_D="/data/adb/service.d/wxhelper_sched_keeper.sh"

# 平滑迁移并清理旧版目录与独立脚本（若旧版曾启用过开关则自动迁移为 active.flag）。
if [ -f "$LEGACY_SERVICE_D" ]; then
  rm -f "$LEGACY_SERVICE_D" 2>/dev/null
fi
if [ -d "$LEGACY_DIR" ]; then
  if [ -f "$LEGACY_DIR/enabled.flag" ] && [ ! -f "$ACTIVE_FLAG" ]; then
    mkdir -p "$STATE_DIR" 2>/dev/null
    chmod 0755 "$STATE_DIR" 2>/dev/null
    printf '1\n' > "$ACTIVE_FLAG" 2>/dev/null
    chmod 0644 "$ACTIVE_FLAG" 2>/dev/null
  fi
  rm -rf "$LEGACY_DIR" 2>/dev/null
fi

# 默认关闭：用户未在设置中开启时直接退出，零后台进程驻留。
if [ ! -f "$ACTIVE_FLAG" ] || [ ! -f "$KEEPER_BIN" ]; then
  exit 0
fi

# 等待系统完成启动，确保 /data/user/0 凭据存储与 ActivityManagerService 就绪。
i=0
while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ $i -lt 90 ]; do
  sleep 2
  i=$((i + 1))
done
sleep 3

# 再次核对用户开关标记，防止开机期间被用户关闭。
if [ -f "$ACTIVE_FLAG" ] && [ -f "$KEEPER_BIN" ]; then
  chmod 0755 "$KEEPER_BIN" 2>/dev/null
  "$KEEPER_BIN" --daemon --replace </dev/null >/dev/null 2>&1
fi
