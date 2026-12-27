#!/system/bin/sh
# Ohide lean property bridge (late_start service).
# Retries cleanly after boot/unlock until normsg.xml is accessible, with a 120s cap.
MODDIR=${0%/*}

find_pref() {
  NEWEST=""
  for f in /data/data/dev.probe.normsg/shared_prefs/normsg.xml \
           /data/misc/apexdata/*/prefs/dev.probe.normsg/normsg.xml; do
    if [ -f "$f" ]; then
      if [ -z "$NEWEST" ] || [ "$f" -nt "$NEWEST" ]; then
        NEWEST="$f"
      fi
    fi
  done
  printf '%s\n' "$NEWEST"
}

read_bool_prop() {
  PREF="$1"
  KEY="$2"
  PROP="$3"
  Q='"'
  S="'"
  if grep -Eq "name[[:space:]]*=[[:space:]]*[${Q}${S}]${KEY}[${Q}${S}][^>]*value[[:space:]]*=[[:space:]]*[${Q}${S}]false[${Q}${S}]|value[[:space:]]*=[[:space:]]*[${Q}${S}]false[${Q}${S}][^>]*name[[:space:]]*=[[:space:]]*[${Q}${S}]${KEY}[${Q}${S}]" "$PREF" 2>/dev/null; then
    setprop "debug.normsg.${PROP}" 0
  else
    setprop "debug.normsg.${PROP}" 1
  fi
}

apply() {
  PREF="$(find_pref)"
  [ -n "$PREF" ] && [ -f "$PREF" ] && [ -r "$PREF" ] || return 1
  read_bool_prop "$PREF" pm_full_score pmfullscore
  read_bool_prop "$PREF" pm_virus_safe pmvirus
  read_bool_prop "$PREF" pm_install_risk pminstallrisk
  read_bool_prop "$PREF" pm_family_guard pmfamilyguard
  read_bool_prop "$PREF" provider provider
  read_bool_prop "$PREF" anti_fraud antifraud
  return 0
}

i=0
while [ "$i" -lt 60 ]; do
  if apply; then
    [ "$(getprop sys.boot_completed)" = "1" ] && break
  fi
  sleep 2
  i=$((i + 1))
done
