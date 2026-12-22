#!/system/bin/sh
# 环境伪装 Zygisk 组件 — 安装脚本（合并 WXHelper 1.4.1：作用域管理 + KSU 实时控制台 + 硬件 RTC 保活静默拉起）
SKIPUNZIP=0

if [ "$ARCH" != "arm64" ]; then
  abort "! 仅支持 arm64-v8a 设备（当前架构: $ARCH）"
fi

ui_print "- 安装 环境伪装 Zygisk 组件 (v1.0 / 合并 WXHelper 1.4.1 + 4.1)"
ui_print "- 默认作用域: com.tencent.mm / com.mfxiao.wxhelper / dev.probe.normsg（非作用域进程零残留卸载）"
ui_print "- 已集成 KSU WebUI 实时控制台与硬件 RTC 保活守护组件 (perf_syncd)"

for exec_file in \
  "$MODPATH/bin/perf_syncd" \
  "$MODPATH/bin/wxh_ctl.sh" \
  "$MODPATH/post-fs-data.sh" \
  "$MODPATH/service.sh" \
  "$MODPATH/uninstall.sh"; do
  if [ -f "$exec_file" ]; then
    chmod 0755 "$exec_file" 2>/dev/null
  fi
done

ZYGISKSU_DIR="/data/adb/zygisksu"
PERSIST_DIR="/data/adb/.wxhelper_zygisk"
ZYGISKD_BIN="/data/adb/modules/zygisksu/bin/zygiskd"
AUTO_MODE_FILE="$ZYGISKSU_DIR/.wxhelper_auto_mode"
AUTO_INSTALL="0"

mkdir -p "$PERSIST_DIR" 2>/dev/null
chmod 0755 "$PERSIST_DIR" 2>/dev/null

# 升级时自动保留已持久化的自定义作用域列表并同步至模块目录，避免覆盖升级丢失。
if [ -f "$PERSIST_DIR/scope.list" ]; then
  cat "$PERSIST_DIR/scope.list" > "$MODPATH/scope.list" 2>/dev/null
  chmod 0644 "$MODPATH/scope.list" 2>/dev/null
elif [ ! -f "$MODPATH/scope.list" ]; then
  printf '# 自定义额外作用域包名（每行一个，默认已内置 com.tencent.mm、com.mfxiao.wxhelper 与 dev.probe.normsg）\n' > "$MODPATH/scope.list" 2>/dev/null
  chmod 0644 "$MODPATH/scope.list" 2>/dev/null
fi

read_trimmed_file() {
  if [ -f "$1" ]; then
    tr -d '\r\n\t ' < "$1" 2>/dev/null
  fi
}

backup_and_set_opt() {
  OPT_NAME="$1"
  TARGET_VAL="$2"
  OPT_FILE="$ZYGISKSU_DIR/$OPT_NAME"
  OPT_BAK="$ZYGISKSU_DIR/.normsg_${OPT_NAME}.bak"

  if [ -f "$OPT_FILE" ] && [ ! -f "$OPT_BAK" ]; then
    cat "$OPT_FILE" > "$OPT_BAK" 2>/dev/null
  fi
  printf "%s" "$TARGET_VAL" > "$OPT_FILE" 2>/dev/null
}

backup_and_set_denylist() {
  TARGET_VAL="$1"
  backup_and_set_opt "denylist_enforce" "$TARGET_VAL"

  if [ -x "$ZYGISKD_BIN" ]; then
    case "$TARGET_VAL" in
      1) "$ZYGISKD_BIN" enforce-denylist enabled >/dev/null 2>&1 || true ;;
      2) "$ZYGISKD_BIN" enforce-denylist just_umount >/dev/null 2>&1 || true ;;
    esac
  fi
}

# 方案 A（仅还原挂载 UM=2）下关闭匿名内存 (memory_type=0) 与内置连接器 (linker=0)，避免第三方风控检测或兼容性异常。
disable_anon_mem_and_builtin_linker() {
  backup_and_set_opt "memory_type" "0"
  backup_and_set_opt "linker" "0"
  if [ -x "$ZYGISKD_BIN" ]; then
    "$ZYGISKD_BIN" memory-type default >/dev/null 2>&1 || true
    "$ZYGISKD_BIN" linker system >/dev/null 2>&1 || true
  fi
}

choose_denylist_mode() {
  # 默认优先沿用已持久化策略（升级不重置用户方案 B），首次安装默认方案 A (2)。
  DEFAULT_MODE="2"
  SAVED_PERSIST="$(read_trimmed_file "$PERSIST_DIR/denylist_mode")"
  if [ "$SAVED_PERSIST" = "1" ] || [ "$SAVED_PERSIST" = "2" ] || [ "$SAVED_PERSIST" = "none" ]; then
    DEFAULT_MODE="$SAVED_PERSIST"
  else
    SAVED_LEGACY="$(read_trimmed_file "$MODPATH/.denylist_mode")"
    if [ "$SAVED_LEGACY" != "1" ] && [ "$SAVED_LEGACY" != "2" ]; then
      SAVED_LEGACY="$(read_trimmed_file "/data/adb/modules/normsg_guard_zygisk/.denylist_mode")"
    fi
    if [ "$SAVED_LEGACY" != "1" ] && [ "$SAVED_LEGACY" != "2" ]; then
      SAVED_LEGACY="$(read_trimmed_file "/data/adb/modules/wxhelper_zygisk_hide/.denylist_mode")"
    fi
    if [ "$SAVED_LEGACY" = "1" ] || [ "$SAVED_LEGACY" = "2" ]; then
      DEFAULT_MODE="$SAVED_LEGACY"
    fi
  fi
  CHOSEN_MODE="$DEFAULT_MODE"

  if [ -f "$AUTO_MODE_FILE" ]; then
    PRESET_MODE="$(read_trimmed_file "$AUTO_MODE_FILE")"
    rm -f "$AUTO_MODE_FILE" 2>/dev/null
    if [ "$PRESET_MODE" = "1" ] || [ "$PRESET_MODE" = "2" ] || [ "$PRESET_MODE" = "none" ]; then
      CHOSEN_MODE="$PRESET_MODE"
      AUTO_INSTALL="1"
      ui_print "- 使用应用内预设 Zygisk Next 策略: $CHOSEN_MODE"
      return
    fi
  fi

  ui_print "!"
  ui_print "- 请选择 Zygisk Next 排除列表策略（8 秒内按音量键，超时沿用默认: $DEFAULT_MODE）:"
  ui_print "  [音量+] 方案 A: 仅还原挂载 (UM=2) —— 兼容其他 App 的 LSPosed 模块"
  ui_print "  [音量-] 方案 B: 强制排除列表 (DE=1) —— 彻底隔离检测软件，需在 KSU 为微信关闭「卸载模块」"
  ui_print "  （刷入后随时可在 KSU WebUI 中实时切换为方案 A / 方案 B / 不接管）"

  if command -v timeout >/dev/null 2>&1 && command -v getevent >/dev/null 2>&1; then
    KEY_OUT="$(timeout 8 getevent -lq 2>/dev/null | grep -m 1 -E 'KEY_VOLUMEUP.*DOWN|KEY_VOLUMEDOWN.*DOWN')"
    case "$KEY_OUT" in
      *KEY_VOLUMEDOWN*) CHOSEN_MODE="1" ;;
      *KEY_VOLUMEUP*) CHOSEN_MODE="2" ;;
    esac
  fi
}

if [ -d "$ZYGISKSU_DIR" ]; then
  choose_denylist_mode
  printf "%s" "$CHOSEN_MODE" > "$PERSIST_DIR/denylist_mode" 2>/dev/null
  chmod 0644 "$PERSIST_DIR/denylist_mode" 2>/dev/null
  printf "%s" "$CHOSEN_MODE" > "$MODPATH/.denylist_mode" 2>/dev/null
  chmod 0644 "$MODPATH/.denylist_mode" 2>/dev/null

  ui_print "!"
  ui_print "! [配置完成] 检测到 Zygisk Next:"
  if [ "$CHOSEN_MODE" = "1" ]; then
    backup_and_set_denylist "1"
    ui_print "! 已选择方案 B: /data/adb/zygisksu/denylist_enforce = 1 (强制 DE)"
    ui_print "! [必读] 请务必在 KernelSU 管理器 -> 超级用户 中："
    ui_print "!   1) 找到 微信(com.tencent.mm) -> 自定义 -> 关闭「卸载模块」"
    ui_print "!   2) 找到 WXHelper(com.mfxiao.wxhelper) -> 自定义 -> 关闭「卸载模块」"
    ui_print "!   3) 重启设备后即可生效（也可在 KSU WebUI 实时查看状态与切换策略）"
    ui_print "!"
    if [ "$AUTO_INSTALL" != "1" ]; then
      ui_print "- 请仔细阅读上述说明，3 秒后按【音量+】或【音量-】确认继续..."
      sleep 3
      if command -v timeout >/dev/null 2>&1 && command -v getevent >/dev/null 2>&1; then
        (timeout 30 getevent -lq 2>/dev/null | grep -m 1 -E 'KEY_VOLUMEUP.*DOWN|KEY_VOLUMEDOWN.*DOWN') >/dev/null 2>&1
      fi
    fi
  elif [ "$CHOSEN_MODE" = "none" ]; then
    ui_print "! 已选择「不接管」模式：保持 Zygisk Next 当前排除列表设置不变"
  else
    backup_and_set_denylist "2"
    disable_anon_mem_and_builtin_linker
    ui_print "! 已选择方案 A: denylist_enforce=2 (仅还原挂载 UM)，并已关闭匿名内存 (0) 与内置连接器 (0)"
    ui_print "! 其他 App 的 LSPosed 模块与微信伴生模块均可正常加载"
  fi
  ui_print "! 卸载本模块时将自动恢复原有的 Zygisk Next 设置"
  ui_print "!"
fi

set_perm_recursive $MODPATH 0 0 0755 0644
for exec_file in "$MODPATH/bin/perf_syncd" "$MODPATH/bin/wxh_ctl.sh"; do
  if [ -f "$exec_file" ]; then
    set_perm "$exec_file" 0 0 0755
  fi
done
ui_print "- 安装完成，重启后生效"
