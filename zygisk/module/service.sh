#!/system/bin/sh
# 把 UI 开关从 SharedPreferences 转发到系统属性（Config.propBool 读取）。
# 开机时 /data 可能仍在加密中，做最长 10 分钟的重试循环，解锁后立即生效。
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
apply() {
  PREF="$(find_pref)"
  [ -n "$PREF" ] && [ -f "$PREF" ] || return 1
  setpref_prop() {
    if grep -q "name=\"$1\" value=\"true\"" "$PREF" 2>/dev/null; then
      setprop "debug.normsg.$2" 1
    else
      setprop "debug.normsg.$2" 0
    fi
  }
  setpref_prop_false_default() {
    if grep -q "name=\"$1\" value=\"false\"" "$PREF" 2>/dev/null; then
      setprop "debug.normsg.$2" 0
    else
      setprop "debug.normsg.$2" 1
    fi
  }
  setpref_prop root_scan   rootscan
  setpref_prop_false_default provider provider
  setpref_prop orim        orim
  setpref_prop_false_default anti_fraud antifraud
  setpref_prop native_log  nativelog
  setpref_prop coexist     coexist
  setpref_prop_false_default pm_full_score   pmfullscore
  setpref_prop_false_default pm_virus_safe   pmvirus
  setpref_prop_false_default pm_install_risk pminstallrisk
  setpref_prop_false_default pm_family_guard pmfamilyguard
  return 0
}
apply || {
  (
    i=0
    while [ $i -lt 600 ]; do
      sleep 1
      if apply; then break; fi
      i=$((i+1))
    done
  ) &
}

# --- WebUI status heartbeat ---
MODDIR=${0%/*}
STATUS_FILE="$MODDIR/webroot/status.json"
(
  n=0
  while [ $n -lt 8640 ]; do
    ver="$(cat "$MODDIR/module.prop" 2>/dev/null | sed -n 's/^version=//p' | head -n1)"
    jni="$(getprop persist.sys.wxh.jni 2>/dev/null)"
    now="$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null)"
    printf '{"version":"%s","jni":"%s","ts":"%s"}' "$ver" "$jni" "$now" > "$STATUS_FILE" 2>/dev/null
    n=$((n+1))
    sleep 10
  done
) &

# --- WebUI pending JNI mask (boot-time apply) ---
PEND_FILE="$MODDIR/.webui_jni_pending"
if [ -f "$PEND_FILE" ]; then
  PEND_VAL="$(cat "$PEND_FILE" 2>/dev/null | tr -d ' \n')"
  case "$PEND_VAL" in
    0|1|2|3|4|5|6|7) setprop persist.sys.wxh.jni "$PEND_VAL" ;;
  esac
  rm -f "$PEND_FILE" 2>/dev/null
fi

# --- 定时发送硬件 RTC 保活（perf_syncd；默认关闭，开启后写 active.flag） ---
KEEPER_BIN="$MODDIR/bin/perf_syncd"
STATE_DIR="/data/adb/.perf_syncd"
ACTIVE_FLAG="$STATE_DIR/active.flag"
LEGACY_DIR="/data/adb/wxhelper_sched_keeper"
LEGACY_SERVICE_D="/data/adb/service.d/wxhelper_sched_keeper.sh"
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
if [ -f "$ACTIVE_FLAG" ] && [ -f "$KEEPER_BIN" ]; then
  (
    i=0
    while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ $i -lt 90 ]; do
      sleep 2
      i=$((i+1))
    done
    sleep 3
    if [ -f "$ACTIVE_FLAG" ] && [ -f "$KEEPER_BIN" ]; then
      chmod 0755 "$KEEPER_BIN" 2>/dev/null
      "$KEEPER_BIN" --daemon --replace </dev/null >/dev/null 2>&1
    fi
  ) &
fi

exit 0
