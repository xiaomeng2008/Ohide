#!/system/bin/sh
# Ohide public property bridge. Retry until app prefs are available after unlock.
MODDIR=${0%/*}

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

setpref_prop_false_default() {
  PREF="$1"
  KEY="$2"
  PROP="$3"
  if grep -q "name=\"$KEY\" value=\"false\"" "$PREF" 2>/dev/null; then
    setprop "debug.normsg.$PROP" 0
  else
    setprop "debug.normsg.$PROP" 1
  fi
}

apply() {
  PREF="$(find_pref)"
  [ -n "$PREF" ] && [ -f "$PREF" ] || return 1
  setpref_prop_false_default "$PREF" pm_full_score pmfullscore
  setpref_prop_false_default "$PREF" pm_virus_safe pmvirus
  setpref_prop_false_default "$PREF" pm_install_risk pminstallrisk
  setpref_prop_false_default "$PREF" pm_family_guard pmfamilyguard
  setpref_prop_false_default "$PREF" provider provider
  setpref_prop_false_default "$PREF" anti_fraud antifraud
  return 0
}

i=0
while [ "$i" -lt 60 ]; do
  apply && break
  sleep 1
  i=$((i + 1))
done
