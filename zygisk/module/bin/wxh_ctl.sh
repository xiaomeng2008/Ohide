#!/system/bin/sh
# WXHelper Zygisk Hide 控制与状态采集后端脚本（纯 POSIX sh，供 KSU WebUI 与 CLI 统一调用）。
# 所有外部参数均执行严格白名单校验，禁止将未校验文本拼入 Shell 求值上下文。

ZYGISKSU_DIR="/data/adb/zygisksu"
PERSIST_DIR="/data/adb/.wxhelper_zygisk"
ZYGISKD_BIN="/data/adb/modules/zygisksu/bin/zygiskd"
KEEPALIVE_DIR="/data/adb/.perf_syncd"

SCRIPT_DIR="${0%/*}"
MODDIR="${SCRIPT_DIR%/*}"
if [ ! -f "$MODDIR/module.prop" ]; then
  if [ -d "/data/adb/modules/normsg_guard_zygisk" ]; then
    MODDIR="/data/adb/modules/normsg_guard_zygisk"
  elif [ -d "/data/adb/modules/wxhelper_zygisk_hide" ]; then
    MODDIR="/data/adb/modules/wxhelper_zygisk_hide"
  fi
fi

# 裁剪文件首尾空白与 CR/LF，安全读取短值配置。
read_trimmed() {
  if [ -f "$1" ]; then
    tr -d '\r\n\t ' < "$1" 2>/dev/null
  fi
}

# 将普通字符串转义为安全 JSON 单行字符串片段（兼容 Android Toybox sed，无 GNU 扩展依赖）。
json_escape() {
  printf '%s' "$1" | tr '\r\n' '  ' | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

# 从 key=value 或 key:value 文本中提取首行匹配值。
extract_prop() {
  PROP_FILE="$1"
  PROP_KEY="$2"
  if [ -f "$PROP_FILE" ]; then
    grep "^${PROP_KEY}=" "$PROP_FILE" 2>/dev/null | head -n 1 | cut -d'=' -f2- | tr -d '\r'
  fi
}

# 校验 Android 包名格式（仅允许字母/数字/下划线与点号，至少两段且各段以字母开头，长度 3..128）。
is_valid_pkg() {
  PKG="$1"
  LEN="$(printf '%s' "$PKG" | wc -c | tr -dc '0-9')"
  if [ -z "$LEN" ] || [ "$LEN" -lt 3 ] || [ "$LEN" -gt 128 ]; then
    return 1
  fi
  printf '%s\n' "$PKG" | grep -Eq '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$'
}

# 确保独立持久化目录存在。
ensure_persist_dir() {
  mkdir -p "$PERSIST_DIR" 2>/dev/null
  chmod 0755 "$PERSIST_DIR" 2>/dev/null
}

# 读取当前保存的期望策略（1 / 2 / none）。
get_desired_mode() {
  M="$(read_trimmed "$PERSIST_DIR/denylist_mode")"
  if [ "$M" = "1" ] || [ "$M" = "2" ] || [ "$M" = "none" ]; then
    printf '%s' "$M"
    return
  fi
  M="$(read_trimmed "$MODDIR/.denylist_mode")"
  if [ "$M" = "1" ] || [ "$M" = "2" ] || [ "$M" = "none" ]; then
    printf '%s' "$M"
    return
  fi
  printf '2'
}

# 读取自定义作用域列表（每行输出一个合法非内置包名，去重排序）。
list_custom_scope_lines() {
  SCOPE_SRC="$PERSIST_DIR/scope.list"
  if [ ! -f "$SCOPE_SRC" ] && [ -f "$MODDIR/scope.list" ]; then
    SCOPE_SRC="$MODDIR/scope.list"
  fi
  if [ ! -f "$SCOPE_SRC" ]; then
    return
  fi
  tr -d '\r' < "$SCOPE_SRC" 2>/dev/null | while IFS= read -r raw || [ -n "$raw" ]; do
    trimmed="$(printf '%s' "$raw" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    case "$trimmed" in
      ""|\#*) continue ;;
    esac
    if [ "$trimmed" = "com.tencent.mm" ] || [ "$trimmed" = "com.mfxiao.wxhelper" ] || [ "$trimmed" = "dev.probe.normsg" ]; then
      continue
    fi
    if is_valid_pkg "$trimmed"; then
      printf '%s\n' "$trimmed"
    fi
  done | sort -u
}

# 原子写入自定义作用域列表，并同步复制到模块目录供 preAppSpecialize 通过 getModuleDir() 即时读取。
write_scope_list() {
  CONTENT="$1"
  ensure_persist_dir
  TMP_FILE="$PERSIST_DIR/scope.list.tmp"
  {
    printf '# 自定义额外作用域包名（每行一个，默认已内置 com.tencent.mm、com.mfxiao.wxhelper 与 dev.probe.normsg）\n'
    if [ -n "$CONTENT" ]; then
      printf '%s\n' "$CONTENT"
    fi
  } > "$TMP_FILE" 2>/dev/null || return 1
  chmod 0644 "$TMP_FILE" 2>/dev/null
  mv "$TMP_FILE" "$PERSIST_DIR/scope.list" 2>/dev/null || return 1
  if [ -d "$MODDIR" ]; then
    cp "$PERSIST_DIR/scope.list" "$MODDIR/scope.list.tmp" 2>/dev/null && \
      chmod 0644 "$MODDIR/scope.list.tmp" 2>/dev/null && \
      mv "$MODDIR/scope.list.tmp" "$MODDIR/scope.list" 2>/dev/null
  fi
  return 0
}

# 将一行一个元素的标准输入转为 JSON 字符串数组。
lines_to_json_array() {
  FIRST=1
  printf '['
  while IFS= read -r item; do
    [ -z "$item" ] && continue
    if [ "$FIRST" -eq 0 ]; then
      printf ','
    fi
    FIRST=0
    printf '"%s"' "$(json_escape "$item")"
  done
  printf ']'
}

# 读取 Zygisk Next 实时状态输出中的指定键。
extract_zn_field() {
  ZN_OUT="$1"
  ZN_KEY="$2"
  printf '%s\n' "$ZN_OUT" | grep "^${ZN_KEY}:" | head -n 1 | cut -d':' -f2- | tr -d '\r'
}

# 实时设置并持久化 Zygisk Next 策略（1=方案 B 强制排除，2=方案 A 仅还原挂载，none=不接管）。
cmd_set_mode() {
  NEW_MODE="$1"
  case "$NEW_MODE" in
    1|2|none) ;;
    *)
      printf '{"ok":false,"error":"无效策略码，仅支持 1 / 2 / none"}\n'
      return 1
      ;;
  esac

  ensure_persist_dir
  printf '%s' "$NEW_MODE" > "$PERSIST_DIR/denylist_mode.tmp" 2>/dev/null && \
    chmod 0644 "$PERSIST_DIR/denylist_mode.tmp" 2>/dev/null && \
    mv "$PERSIST_DIR/denylist_mode.tmp" "$PERSIST_DIR/denylist_mode" 2>/dev/null || {
      printf '{"ok":false,"error":"写入持久化配置失败"}\n'
      return 1
    }

  if [ -d "$MODDIR" ]; then
    printf '%s' "$NEW_MODE" > "$MODDIR/.denylist_mode" 2>/dev/null
    chmod 0644 "$MODDIR/.denylist_mode" 2>/dev/null
  fi

  APPLIED_LIVE=0
  if [ "$NEW_MODE" != "none" ] && [ -d "$ZYGISKSU_DIR" ]; then
    OPT_FILE="$ZYGISKSU_DIR/denylist_enforce"
    OPT_BAK="$ZYGISKSU_DIR/.normsg_denylist_enforce.bak"
    if [ -f "$OPT_FILE" ] && [ ! -f "$OPT_BAK" ]; then
      cat "$OPT_FILE" > "$OPT_BAK" 2>/dev/null
    fi
    printf '%s' "$NEW_MODE" > "$OPT_FILE" 2>/dev/null

    if [ "$NEW_MODE" = "2" ]; then
      # 方案 A 下同步关闭匿名内存 (0) 与内置连接器 (0)，避免非作用域应用触发风控检测。
      for SUB_OPT in memory_type linker; do
        SUB_FILE="$ZYGISKSU_DIR/$SUB_OPT"
        SUB_BAK="$ZYGISKSU_DIR/.normsg_${SUB_OPT}.bak"
        if [ -f "$SUB_FILE" ] && [ ! -f "$SUB_BAK" ]; then
          cat "$SUB_FILE" > "$SUB_BAK" 2>/dev/null
        fi
        printf '0' > "$SUB_FILE" 2>/dev/null
      done
    fi

    if [ -x "$ZYGISKD_BIN" ]; then
      if [ "$NEW_MODE" = "1" ]; then
        if "$ZYGISKD_BIN" enforce-denylist enabled >/dev/null 2>&1; then
          APPLIED_LIVE=1
        fi
      else
        if "$ZYGISKD_BIN" enforce-denylist just_umount >/dev/null 2>&1; then
          APPLIED_LIVE=1
        fi
        "$ZYGISKD_BIN" memory-type default >/dev/null 2>&1 || true
        "$ZYGISKD_BIN" linker system >/dev/null 2>&1 || true
      fi
    fi
  fi

  ACTUAL_ENFORCE="$(read_trimmed "$ZYGISKSU_DIR/denylist_enforce")"
  ACTUAL_MEM="$(read_trimmed "$ZYGISKSU_DIR/memory_type")"
  ACTUAL_LNK="$(read_trimmed "$ZYGISKSU_DIR/linker")"
  if [ -x "$ZYGISKD_BIN" ]; then
    ZN_NOW="$("$ZYGISKD_BIN" status 2>/dev/null)"
    LIVE_VAL="$(extract_zn_field "$ZN_NOW" "enforce_denylist" | tr -dc '0-9')"
    LIVE_MEM="$(extract_zn_field "$ZN_NOW" "memory_type" | tr -dc '0-9')"
    LIVE_LNK="$(extract_zn_field "$ZN_NOW" "linker" | tr -dc '0-9')"
    [ -n "$LIVE_VAL" ] && ACTUAL_ENFORCE="$LIVE_VAL"
    [ -n "$LIVE_MEM" ] && ACTUAL_MEM="$LIVE_MEM"
    [ -n "$LIVE_LNK" ] && ACTUAL_LNK="$LIVE_LNK"
  fi
  [ -z "$ACTUAL_ENFORCE" ] && ACTUAL_ENFORCE="-1"
  [ -z "$ACTUAL_MEM" ] && ACTUAL_MEM="-1"
  [ -z "$ACTUAL_LNK" ] && ACTUAL_LNK="-1"

  printf '{"ok":true,"mode":"%s","appliedLive":%s,"actualEnforce":%s,"actualMemoryType":%s,"actualLinker":%s}\n' \
    "$NEW_MODE" "$APPLIED_LIVE" "$ACTUAL_ENFORCE" "$ACTUAL_MEM" "$ACTUAL_LNK"
}

# 采集全量运行状态 JSON（不扫描全机 /proc/*/maps，确保 WebUI 秒级加载）。
cmd_status() {
  MOD_ID="$(extract_prop "$MODDIR/module.prop" "id")"
  MOD_NAME="$(extract_prop "$MODDIR/module.prop" "name")"
  MOD_VER="$(extract_prop "$MODDIR/module.prop" "version")"
  MOD_CODE="$(extract_prop "$MODDIR/module.prop" "versionCode" | tr -dc '0-9')"
  [ -z "$MOD_CODE" ] && MOD_CODE="0"
  MOD_DISABLED=0; [ -f "$MODDIR/disable" ] && MOD_DISABLED=1
  MOD_REMOVE=0; [ -f "$MODDIR/remove" ] && MOD_REMOVE=1

  ROOT_MGR="Unknown"
  KSU_VER=""
  if [ -x /data/adb/ksud ]; then
    ROOT_MGR="KernelSU"
    KSU_VER="$(/data/adb/ksud -V 2>/dev/null | head -n 1 | tr -d '\r')"
  elif command -v ksud >/dev/null 2>&1; then
    ROOT_MGR="KernelSU"
    KSU_VER="$(ksud -V 2>/dev/null | head -n 1 | tr -d '\r')"
  elif [ -x /data/adb/apd ] || command -v apd >/dev/null 2>&1; then
    ROOT_MGR="APatch"
  elif command -v magisk >/dev/null 2>&1; then
    ROOT_MGR="Magisk"
  fi

  ZN_PRESENT=0
  ZN_VER=""
  ZN_ENFORCE="-1"
  ZN_MEMTYPE="-1"
  ZN_LINKER="-1"
  ZN_POLICY="-1"
  ZN_MOD_LOADED=0
  ZN_ISSUES="0"

  if [ -d "$ZYGISKSU_DIR" ] || [ -x "$ZYGISKD_BIN" ]; then
    ZN_PRESENT=1
    FILE_ENF="$(read_trimmed "$ZYGISKSU_DIR/denylist_enforce" | tr -dc '0-9')"
    FILE_MEM="$(read_trimmed "$ZYGISKSU_DIR/memory_type" | tr -dc '0-9')"
    FILE_LNK="$(read_trimmed "$ZYGISKSU_DIR/linker" | tr -dc '0-9')"
    [ -n "$FILE_ENF" ] && ZN_ENFORCE="$FILE_ENF"
    [ -n "$FILE_MEM" ] && ZN_MEMTYPE="$FILE_MEM"
    [ -n "$FILE_LNK" ] && ZN_LINKER="$FILE_LNK"

    if [ -x "$ZYGISKD_BIN" ]; then
      ZN_STATUS="$("$ZYGISKD_BIN" status 2>/dev/null)"
      ZN_VER="$(extract_zn_field "$ZN_STATUS" "version")"
      V_ENF="$(extract_zn_field "$ZN_STATUS" "enforce_denylist" | tr -dc '0-9')"
      V_MEM="$(extract_zn_field "$ZN_STATUS" "memory_type" | tr -dc '0-9')"
      V_LNK="$(extract_zn_field "$ZN_STATUS" "linker" | tr -dc '0-9')"
      V_POL="$(extract_zn_field "$ZN_STATUS" "denylist_policy" | tr -dc '0-9')"
      V_ISS="$(extract_zn_field "$ZN_STATUS" "modules_with_issue" | tr -dc '0-9')"
      V_M64="$(extract_zn_field "$ZN_STATUS" "modules64")"
      [ -n "$V_ENF" ] && ZN_ENFORCE="$V_ENF"
      [ -n "$V_MEM" ] && ZN_MEMTYPE="$V_MEM"
      [ -n "$V_LNK" ] && ZN_LINKER="$V_LNK"
      [ -n "$V_POL" ] && ZN_POLICY="$V_POL"
      [ -n "$V_ISS" ] && ZN_ISSUES="$V_ISS"
      case ",$V_M64," in
        *,normsg_guard_zygisk,*|*,wxhelper_zygisk_hide,*) ZN_MOD_LOADED=1 ;;
      esac
    fi
  fi

  DESIRED_MODE="$(get_desired_mode)"
  MISMATCH=0
  if [ "$ZN_PRESENT" -eq 1 ] && [ "$DESIRED_MODE" != "none" ]; then
    if [ "$ZN_ENFORCE" != "$DESIRED_MODE" ]; then
      MISMATCH=1
    elif [ "$DESIRED_MODE" = "2" ] && { [ "$ZN_MEMTYPE" = "1" ] || [ "$ZN_LINKER" = "1" ]; }; then
      # 方案 A 要求同时关闭匿名内存 (0) 与内置连接器 (0)；若被外部重新打开则标记冲突。
      MISMATCH=1
    fi
  fi

  # 检测常见会在开机后覆写 Zygisk Next 配置的第三方模块，便于用户直观排查。
  CONFLICT_JSON="$(
    {
      if [ -d /data/adb/modules/YH_YC ] && [ ! -f /data/adb/modules/YH_YC/disable ]; then
        printf 'YH_YC (月虹一键隐藏模块)\n'
      fi
    } | lines_to_json_array
  )"

  CUSTOM_SCOPE_JSON="$(list_custom_scope_lines | lines_to_json_array)"

  # 微信安装与进程运行态
  WX_INSTALLED=0
  WX_VER_NAME=""
  WX_VER_CODE="0"
  if command -v dumpsys >/dev/null 2>&1; then
    WX_DUMP="$(dumpsys package com.tencent.mm 2>/dev/null | grep -E 'versionCode=|versionName=' | head -n 4)"
    if [ -n "$WX_DUMP" ]; then
      WX_INSTALLED=1
      WX_VER_CODE="$(printf '%s\n' "$WX_DUMP" | grep 'versionCode=' | head -n 1 | sed 's/.*versionCode=\([0-9]*\).*/\1/' | tr -dc '0-9')"
      WX_VER_NAME="$(printf '%s\n' "$WX_DUMP" | grep 'versionName=' | head -n 1 | sed 's/.*versionName=//' | tr -d '\r ')"
      [ -z "$WX_VER_CODE" ] && WX_VER_CODE="0"
    fi
  fi
  WX_MAIN_PIDS="$(pidof com.tencent.mm 2>/dev/null | tr ' ' '\n' | grep -E '^[0-9]+$' | lines_to_json_array)"
  WX_SUB_CNT="$(ps -A -o NAME 2>/dev/null | grep -c '^com\.tencent\.mm:' | tr -dc '0-9')"
  [ -z "$WX_SUB_CNT" ] && WX_SUB_CNT="0"

  # 硬件 RTC 保活守护进程 (perf_syncd) 状态
  KA_INSTALLED=0; [ -f "$MODDIR/bin/perf_syncd" ] && KA_INSTALLED=1
  KA_ENABLED=0; [ -f "$KEEPALIVE_DIR/active.flag" ] && KA_ENABLED=1
  KA_SILENT_REVIVE=0; [ -f "$KEEPALIVE_DIR/silent_revive.flag" ] && KA_SILENT_REVIVE=1
  KA_RUNNING=0
  KA_PID="0"
  if [ -f "$KEEPALIVE_DIR/run.pid" ]; then
    P_CAND="$(tr -dc '0-9' < "$KEEPALIVE_DIR/run.pid" 2>/dev/null)"
    if [ -n "$P_CAND" ] && [ -r "/proc/$P_CAND/cmdline" ] && grep -q "perf_syncd" "/proc/$P_CAND/cmdline" 2>/dev/null; then
      KA_RUNNING=1
      KA_PID="$P_CAND"
    fi
  fi
  if [ "$KA_RUNNING" -eq 0 ]; then
    P_LIVE="$(pidof perf_syncd 2>/dev/null | awk '{print $1}' | tr -dc '0-9')"
    if [ -n "$P_LIVE" ]; then
      KA_RUNNING=1
      KA_PID="$P_LIVE"
    fi
  fi
  KA_STATE_RAW="{}"
  if [ -f "$KEEPALIVE_DIR/state.json" ]; then
    # 校验 state.json 首尾为 JSON 对象，防止读到异常文本破坏整体 JSON。
    TMP_KA="$(tr -d '\r\n' < "$KEEPALIVE_DIR/state.json" 2>/dev/null)"
    case "$TMP_KA" in
      \{*\}) KA_STATE_RAW="$TMP_KA" ;;
    esac
  fi

  NOW_TS="$(date +%s 2>/dev/null | tr -dc '0-9')"
  [ -z "$NOW_TS" ] && NOW_TS="0"

  printf '{'
  printf '"ok":true,"timestamp":%s,' "$NOW_TS"
  printf '"module":{"id":"%s","name":"%s","version":"%s","versionCode":%s,"disabled":%s,"pendingRemove":%s},' \
    "$(json_escape "$MOD_ID")" "$(json_escape "$MOD_NAME")" "$(json_escape "$MOD_VER")" "$MOD_CODE" "$MOD_DISABLED" "$MOD_REMOVE"
  printf '"root":{"manager":"%s","ksuVersion":"%s"},' \
    "$(json_escape "$ROOT_MGR")" "$(json_escape "$KSU_VER")"
  printf '"zygisk":{"present":%s,"version":"%s","enforceDenylist":%s,"memoryType":%s,"linker":%s,"denylistPolicy":%s,"moduleLoaded":%s,"modulesWithIssue":%s,"desiredMode":"%s","mismatch":%s,"conflictHints":%s},' \
    "$ZN_PRESENT" "$(json_escape "$ZN_VER")" "$ZN_ENFORCE" "$ZN_MEMTYPE" "$ZN_LINKER" "$ZN_POLICY" "$ZN_MOD_LOADED" "$ZN_ISSUES" "$DESIRED_MODE" "$MISMATCH" "$CONFLICT_JSON"
  printf '"scope":{"builtins":["com.tencent.mm","com.mfxiao.wxhelper","dev.probe.normsg"],"custom":%s},' "$CUSTOM_SCOPE_JSON"
  printf '"wechat":{"installed":%s,"versionName":"%s","versionCode":%s,"mainPids":%s,"subProcessCount":%s},' \
    "$WX_INSTALLED" "$(json_escape "$WX_VER_NAME")" "$WX_VER_CODE" "$WX_MAIN_PIDS" "$WX_SUB_CNT"
  printf '"keepAlive":{"installed":%s,"enabled":%s,"silentRevive":%s,"running":%s,"pid":%s,"state":%s}' \
    "$KA_INSTALLED" "$KA_ENABLED" "$KA_SILENT_REVIVE" "$KA_RUNNING" "$KA_PID" "$KA_STATE_RAW"
  printf '}\n'
}

# 巡检全机运行中 App 与 system_server 进程的模块映射，验证“作用域命中”与“非目标进程零残留”。
cmd_scan() {
  SO_FILE="$MODDIR/zygisk/arm64-v8a.so"
  SO_INODE=""
  if [ -f "$SO_FILE" ]; then
    SO_INODE="$(stat -c '%i' "$SO_FILE" 2>/dev/null | tr -dc '0-9')"
  fi

  # 预读所有允许驻留的包名（内置 + 自定义）。
  CUSTOM_LIST="$(list_custom_scope_lines)"

  # 若当前处于匿名内存模式 (memory_type=1)，利用 Zygote 预加载同址特性：
  # 从正在运行的微信主进程中按 arm64-v8a.so 体积区间反推本模块匿名 r-xp 起始地址（纯 POSIX awk，无 GNU strtonum 依赖）。
  ANON_START=""
  MEM_TYPE="$(read_trimmed "$ZYGISKSU_DIR/memory_type" | tr -dc '0-9')"
  SO_BYTES="335000"
  if [ -f "$SO_FILE" ]; then
    SO_BYTES_TMP="$(stat -c '%s' "$SO_FILE" 2>/dev/null | tr -dc '0-9')"
    [ -n "$SO_BYTES_TMP" ] && SO_BYTES="$SO_BYTES_TMP"
  fi
  if [ "$MEM_TYPE" = "1" ]; then
    WX_PID="$(pidof com.tencent.mm 2>/dev/null | awk '{print $1}')"
    if [ -z "$WX_PID" ]; then
      WX_PID="$(pidof com.mfxiao.wxhelper 2>/dev/null | awk '{print $1}')"
    fi
    if [ -n "$WX_PID" ] && [ -r "/proc/$WX_PID/maps" ]; then
      ANON_START="$(awk -v so_sz="$SO_BYTES" '
        function hex(h, i, c, v, n) {
          h = tolower(h); n = 0;
          for (i = 1; i <= length(h); i++) {
            c = substr(h, i, 1);
            v = index("0123456789abcdef", c) - 1;
            if (v < 0) return -1;
            n = n * 16 + v;
          }
          return n;
        }
        $2 == "r-xp" && $5 == "0" && NF == 5 {
          split($1, a, "-");
          s = hex(a[1]); e = hex(a[2]);
          if (s > 0 && e > s) {
            sz = e - s;
            if (sz >= (so_sz - 81920) && sz <= (so_sz + 81920)) {
              print a[1];
              exit;
            }
          }
        }
      ' "/proc/$WX_PID/maps" 2>/dev/null)"
    fi
  fi

  SCANNED=0
  SCOPED_HITS=""
  LEAK_HITS=""
  SYS_SERVER_LEAK=0

  # 使用单次 ps 筛选应用进程与 system_server，再批量扫描 /proc/<pid>/maps，将扫描耗时从 10s+ 压缩至 1s 内。
  SCAN_PAT="normsg_guard_zygisk|wxhelper_zygisk_hide"
  [ -n "$ANON_START" ] && SCAN_PAT="normsg_guard_zygisk|wxhelper_zygisk_hide|^${ANON_START}-"

  TMP_LIST="$(ps -A -o PID,NAME 2>/dev/null | awk 'NR > 1 && ($2 == "system_server" || index($2, ".") > 0) { print $1 " " $2 }')"
  if [ -n "$TMP_LIST" ]; then
    SCANNED="$(printf '%s\n' "$TMP_LIST" | grep -c '.' | tr -dc '0-9')"
    [ -z "$SCANNED" ] && SCANNED="0"
    HIT_FILES="$(printf '%s\n' "$TMP_LIST" | awk '{ printf "/proc/%s/maps\n", $1 }' | xargs grep -lE "$SCAN_PAT" /dev/null 2>/dev/null || true)"
    for mfile in $HIT_FILES; do
      PID_NUM="${mfile#/proc/}"
      PID_NUM="${PID_NUM%/maps}"
      [ -r "/proc/$PID_NUM/cmdline" ] || continue
      PROC_NAME="$(tr '\0' ' ' < "/proc/$PID_NUM/cmdline" 2>/dev/null | awk '{print $1}')"
      [ -z "$PROC_NAME" ] && continue

      IS_SCOPED=0
      case "$PROC_NAME" in
        com.tencent.mm|com.tencent.mm:*|com.mfxiao.wxhelper|dev.probe.normsg|dev.probe.normsg:*)
          IS_SCOPED=1
          ;;
      esac
      if [ "$IS_SCOPED" -eq 0 ] && [ -n "$CUSTOM_LIST" ]; then
        for cpkg in $CUSTOM_LIST; do
          case "$PROC_NAME" in
            "$cpkg"|"$cpkg":*)
              IS_SCOPED=1
              break
              ;;
          esac
        done
      fi

      ENTRY="${PROC_NAME} (PID ${PID_NUM})"
      if [ "$IS_SCOPED" -eq 1 ]; then
        SCOPED_HITS="${SCOPED_HITS}${ENTRY}
"
      else
        if [ "$PROC_NAME" = "system_server" ]; then
          SYS_SERVER_LEAK=1
        fi
        LEAK_HITS="${LEAK_HITS}${ENTRY}
"
      fi
    done
  fi

  SCOPED_JSON="$(printf '%s' "$SCOPED_HITS" | lines_to_json_array)"
  LEAKS_JSON="$(printf '%s' "$LEAK_HITS" | lines_to_json_array)"
  SCOPED_CNT="$(printf '%s' "$SCOPED_HITS" | grep -c '.' | tr -dc '0-9')"
  LEAK_CNT="$(printf '%s' "$LEAK_HITS" | grep -c '.' | tr -dc '0-9')"
  [ -z "$SCOPED_CNT" ] && SCOPED_CNT="0"
  [ -z "$LEAK_CNT" ] && LEAK_CNT="0"

  printf '{"ok":true,"scanned":%s,"memoryType":"%s","anonAnchor":"%s","scopedCount":%s,"leakCount":%s,"systemServerLeak":%s,"scoped":%s,"leaks":%s}\n' \
    "$SCANNED" "$(json_escape "$MEM_TYPE")" "$(json_escape "$ANON_START")" "$SCOPED_CNT" "$LEAK_CNT" "$SYS_SERVER_LEAK" "$SCOPED_JSON" "$LEAKS_JSON"
}

# 新增自定义作用域包名。
cmd_scope_add() {
  PKG="$1"
  if ! is_valid_pkg "$PKG"; then
    printf '{"ok":false,"error":"包名格式无效（示例: com.tencent.mm_clone）"}\n'
    return 1
  fi
  if [ "$PKG" = "com.tencent.mm" ] || [ "$PKG" = "com.mfxiao.wxhelper" ] || [ "$PKG" = "dev.probe.normsg" ]; then
    printf '{"ok":false,"error":"该包名已属于内置默认作用域，无需重复添加"}\n'
    return 1
  fi
  EXISTING="$(list_custom_scope_lines)"
  NEW_LIST="$(printf '%s\n%s\n' "$EXISTING" "$PKG" | grep -v '^$' | sort -u)"
  if write_scope_list "$NEW_LIST"; then
    JSON_LIST="$(printf '%s\n' "$NEW_LIST" | lines_to_json_array)"
    printf '{"ok":true,"custom":%s}\n' "$JSON_LIST"
    return 0
  fi
  printf '{"ok":false,"error":"写入作用域配置失败"}\n'
  return 1
}

# 移除自定义作用域包名。
cmd_scope_del() {
  PKG="$1"
  if ! is_valid_pkg "$PKG"; then
    printf '{"ok":false,"error":"包名格式无效"}\n'
    return 1
  fi
  EXISTING="$(list_custom_scope_lines)"
  NEW_LIST="$(printf '%s\n' "$EXISTING" | grep -Fxv "$PKG" | grep -v '^$')"
  if write_scope_list "$NEW_LIST"; then
    JSON_LIST="$(printf '%s\n' "$NEW_LIST" | lines_to_json_array)"
    printf '{"ok":true,"custom":%s}\n' "$JSON_LIST"
    return 0
  fi
  printf '{"ok":false,"error":"更新作用域配置失败"}\n'
  return 1
}

# 枚举第三方已安装应用包名，供 WebUI 快速点选添加作用域。
cmd_list_apps() {
  if ! command -v pm >/dev/null 2>&1; then
    printf '{"ok":false,"packages":[]}\n'
    return 1
  fi
  PKGS_JSON="$(pm list packages -3 2>/dev/null | sed 's/^package://' | tr -d '\r' | sort -u | lines_to_json_array)"
  printf '{"ok":true,"packages":%s}\n' "$PKGS_JSON"
}

# 启停或热重启内置硬件 RTC 保活守护进程 (perf_syncd)。
cmd_keepalive() {
  ACT="$1"
  KEEPER_BIN="$MODDIR/bin/perf_syncd"
  case "$ACT" in
    on|restart)
      if [ ! -f "$KEEPER_BIN" ]; then
        printf '{"ok":false,"error":"伴生模块缺少 perf_syncd 二进制"}\n'
        return 1
      fi
      mkdir -p "$KEEPALIVE_DIR" 2>/dev/null
      chmod 0755 "$KEEPALIVE_DIR" 2>/dev/null
      rm -f "$KEEPALIVE_DIR/stop.flag" 2>/dev/null
      printf '1\n' > "$KEEPALIVE_DIR/active.flag" 2>/dev/null
      chmod 0644 "$KEEPALIVE_DIR/active.flag" 2>/dev/null
      chmod 0755 "$KEEPER_BIN" 2>/dev/null
      "$KEEPER_BIN" --daemon --replace </dev/null >/dev/null 2>&1
      sleep 1
      printf '{"ok":true,"action":"%s"}\n' "$ACT"
      ;;
    off)
      mkdir -p "$KEEPALIVE_DIR" 2>/dev/null
      rm -f "$KEEPALIVE_DIR/active.flag" 2>/dev/null
      touch "$KEEPALIVE_DIR/stop.flag" 2>/dev/null
      if [ -f "$KEEPALIVE_DIR/run.pid" ]; then
        OLD_PID="$(tr -dc '0-9' < "$KEEPALIVE_DIR/run.pid" 2>/dev/null)"
        if [ -n "$OLD_PID" ] && [ -r "/proc/$OLD_PID/cmdline" ] && grep -q "perf_syncd" "/proc/$OLD_PID/cmdline" 2>/dev/null; then
          kill -TERM "$OLD_PID" 2>/dev/null
          sleep 1
          kill -KILL "$OLD_PID" 2>/dev/null
        fi
      fi
      printf '{"ok":true,"action":"off"}\n'
      ;;
    *)
      printf '{"ok":false,"error":"无效操作，仅支持 on / off / restart"}\n'
      return 1
      ;;
  esac
}

# 强制停止微信进程，便于新作用域或策略立即生效。
cmd_restart_wechat() {
  if command -v am >/dev/null 2>&1; then
    am force-stop com.tencent.mm >/dev/null 2>&1
    printf '{"ok":true,"message":"已强制停止微信进程，请重新打开微信"}\n'
    return 0
  fi
  printf '{"ok":false,"error":"未找到 am 命令"}\n'
  return 1
}


# 切换保活拉起模式：on=后台静默拉起（仅唤醒微信主进程，不弹前台界面）；off=前台拉起（默认）。
# 对应 perf_syncd 1.4.1 的 /data/adb/.perf_syncd/silent_revive.flag；切换后热重启守护进程使其立即生效。
cmd_keepalive_silent() {
  ACT="$1"
  KEEPER_BIN="$MODDIR/bin/perf_syncd"
  case "$ACT" in
    on)
      mkdir -p "$KEEPALIVE_DIR" 2>/dev/null
      chmod 0755 "$KEEPALIVE_DIR" 2>/dev/null
      printf '1\n' > "$KEEPALIVE_DIR/silent_revive.flag" 2>/dev/null
      chmod 0644 "$KEEPALIVE_DIR/silent_revive.flag" 2>/dev/null
      ;;
    off)
      rm -f "$KEEPALIVE_DIR/silent_revive.flag" 2>/dev/null
      ;;
    *)
      printf '{"ok":false,"error":"无效操作，仅支持 on / off"}\n'
      return 1
      ;;
  esac
  if [ -f "$KEEPALIVE_DIR/active.flag" ] && [ -f "$KEEPER_BIN" ]; then
    chmod 0755 "$KEEPER_BIN" 2>/dev/null
    "$KEEPER_BIN" --daemon --replace </dev/null >/dev/null 2>&1 || true
  fi
  if [ "$ACT" = "on" ]; then SILENT_VAL=1; else SILENT_VAL=0; fi
  printf '{"ok":true,"action":"%s","silentRevive":%s}\n' "$ACT" "$SILENT_VAL"
}

CMD="$1"
case "$CMD" in
  status) cmd_status ;;
  scan) cmd_scan ;;
  set-mode) cmd_set_mode "$2" ;;
  reapply-mode) cmd_set_mode "$(get_desired_mode)" ;;
  scope-add) cmd_scope_add "$2" ;;
  scope-del) cmd_scope_del "$2" ;;
  list-apps) cmd_list_apps ;;
  keepalive) cmd_keepalive "$2" ;;
  keepalive-silent) cmd_keepalive_silent "$2" ;;
  restart-wechat) cmd_restart_wechat ;;
  *)
    printf '{"ok":false,"error":"未知指令"}\n'
    exit 1
    ;;
esac
