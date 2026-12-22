#!/system/bin/sh
# 1) 同步自定义作用域列表（持久化 → 模块目录）；
# 2) 按持久化策略同步 denylist_enforce（方案 A 同时关闭 memory_type=0 / linker=0，含 zygiskd 实时下发）；
# 3) 把 UI 开关从 SharedPreferences 转发到系统属性。
ZYGISKSU_DIR="/data/adb/zygisksu"
PERSIST_DIR="/data/adb/.wxhelper_zygisk"
ZYGISKD_BIN="/data/adb/modules/zygisksu/bin/zygiskd"
MODDIR="${0%/*}"

read_trimmed_file() {
  if [ -f "$1" ]; then
    tr -d '\r\n\t ' < "$1" 2>/dev/null
  fi
}

# 1. 确保持久化目录存在，并将自定义作用域列表同步到模块目录供 preAppSpecialize 通过 getModuleDir() 读取。
mkdir -p "$PERSIST_DIR" 2>/dev/null
chmod 0755 "$PERSIST_DIR" 2>/dev/null
if [ -f "$PERSIST_DIR/scope.list" ]; then
  cat "$PERSIST_DIR/scope.list" > "$MODDIR/scope.list" 2>/dev/null
  chmod 0644 "$MODDIR/scope.list" 2>/dev/null
fi

# 2. 解析期望策略：优先读取持久化配置，若缺失则平滑迁移旧版模块目录内的 .denylist_mode。
TARGET_DENYLIST=""
SAVED_PERSIST="$(read_trimmed_file "$PERSIST_DIR/denylist_mode")"
if [ "$SAVED_PERSIST" = "1" ] || [ "$SAVED_PERSIST" = "2" ] || [ "$SAVED_PERSIST" = "none" ]; then
  TARGET_DENYLIST="$SAVED_PERSIST"
else
  SAVED_LEGACY="$(read_trimmed_file "$MODDIR/.denylist_mode")"
  if [ "$SAVED_LEGACY" = "1" ] || [ "$SAVED_LEGACY" = "2" ] || [ "$SAVED_LEGACY" = "none" ]; then
    TARGET_DENYLIST="$SAVED_LEGACY"
    printf "%s" "$TARGET_DENYLIST" > "$PERSIST_DIR/denylist_mode" 2>/dev/null
    chmod 0644 "$PERSIST_DIR/denylist_mode" 2>/dev/null
  else
    TARGET_DENYLIST="2"
  fi
fi


# 把 UI 开关从 SharedPreferences 转发到系统属性（与 Zygisk Next 策略无关，任何模式下都要执行）。
# ColorOS 拦截跨应用 ContentProvider，且模块会隐藏自身包名，Java 层因此改为读系统属性（Config.propBool）。
find_pref() {
  NEWEST=""
  for f in /data/data/dev.probe.normsg/shared_prefs/normsg.xml \
           /data/misc/apexdata/*/prefs/dev.probe.normsg/normsg.xml; do
    if [ -f "$f" ]; then
      if [ -z "$NEWEST" ] || [ "$f" -nt "$NEWEST" ]; then NEWEST="$f"; fi
    fi
  done
  echo "$NEWEST"
}
forward_ui_props() {
  PREF="$(find_pref)"
  [ -n "$PREF" ] && [ -f "$PREF" ] || return 0
  if grep -q 'name="root_scan" value="true"' "$PREF" 2>/dev/null; then setprop debug.normsg.rootscan 1; else setprop debug.normsg.rootscan 0; fi
  if grep -q 'name="provider" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.provider 0; else setprop debug.normsg.provider 1; fi
  if grep -q 'name="orim" value="true"' "$PREF" 2>/dev/null; then setprop debug.normsg.orim 1; else setprop debug.normsg.orim 0; fi
  if grep -q 'name="anti_fraud" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.antifraud 0; else setprop debug.normsg.antifraud 1; fi
  if grep -q 'name="native_log" value="true"' "$PREF" 2>/dev/null; then setprop debug.normsg.nativelog 1; else setprop debug.normsg.nativelog 0; fi
  if grep -q 'name="coexist" value="true"' "$PREF" 2>/dev/null; then setprop debug.normsg.coexist 1; else setprop debug.normsg.coexist 0; fi
  if grep -q 'name="pm_full_score" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.pmfullscore 0; else setprop debug.normsg.pmfullscore 1; fi
  if grep -q 'name="pm_virus_safe" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.pmvirus 0; else setprop debug.normsg.pmvirus 1; fi
  if grep -q 'name="pm_install_risk" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.pminstallrisk 0; else setprop debug.normsg.pminstallrisk 1; fi
  if grep -q 'name="pm_family_guard" value="false"' "$PREF" 2>/dev/null; then setprop debug.normsg.pmfamilyguard 0; else setprop debug.normsg.pmfamilyguard 1; fi
  return 0
}

forward_ui_props

# 3. 若未检测到 Zygisk Next 或用户选择「不接管」，直接退出且不改动任何系统配置。
if [ ! -d "$ZYGISKSU_DIR" ] || [ "$TARGET_DENYLIST" = "none" ]; then
  exit 0
fi

sync_opt_file() {
  OPT_NAME="$1"
  TARGET_VAL="$2"
  OPT_FILE="$ZYGISKSU_DIR/$OPT_NAME"
  OPT_BAK="$ZYGISKSU_DIR/.normsg_${OPT_NAME}.bak"

  if [ -f "$OPT_FILE" ] && [ ! -f "$OPT_BAK" ]; then
    cat "$OPT_FILE" > "$OPT_BAK" 2>/dev/null
  fi
  CURRENT_VAL="$(read_trimmed_file "$OPT_FILE")"
  if [ "$CURRENT_VAL" != "$TARGET_VAL" ]; then
    printf "%s" "$TARGET_VAL" > "$OPT_FILE" 2>/dev/null
  fi
}

# 同时更新磁盘配置与运行中的 zygiskd 守护进程，彻底消除 post-fs-data.sh 与 zygisksu 启动先后顺序竞争。
sync_opt_file "denylist_enforce" "$TARGET_DENYLIST"

if [ "$TARGET_DENYLIST" = "2" ]; then
  # 方案 A（仅还原挂载 UM=2）下关闭匿名内存 (0) 与内置连接器 (0)，避免非作用域 App 被风控拦截。
  sync_opt_file "memory_type" "0"
  sync_opt_file "linker" "0"
fi

if [ -x "$ZYGISKD_BIN" ]; then
  case "$TARGET_DENYLIST" in
    1) "$ZYGISKD_BIN" enforce-denylist enabled >/dev/null 2>&1 || true ;;
    2)
      "$ZYGISKD_BIN" enforce-denylist just_umount >/dev/null 2>&1 || true
      "$ZYGISKD_BIN" memory-type default >/dev/null 2>&1 || true
      "$ZYGISKD_BIN" linker system >/dev/null 2>&1 || true
      ;;
  esac
fi
