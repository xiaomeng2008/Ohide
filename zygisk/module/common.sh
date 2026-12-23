#!/system/bin/sh
# Shared helpers for the Ohide public property bridge.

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

forward_ui_props() {
  PREF="$(find_pref)"
  [ -n "$PREF" ] && [ -f "$PREF" ] || return 1
  setpref_prop_false_default "$PREF" pm_full_score pmfullscore
  setpref_prop_false_default "$PREF" pm_virus_safe pmvirus
  setpref_prop_false_default "$PREF" pm_install_risk pminstallrisk
  setpref_prop_false_default "$PREF" pm_family_guard pmfamilyguard
  setpref_prop_false_default "$PREF" provider provider
  setpref_prop_false_default "$PREF" anti_fraud antifraud
  # Optional: forward verify_app only if explicitly configured in prefs
  if grep -q 'name="verify_app" value="true"' "$PREF" 2>/dev/null; then
    setprop debug.normsg.verifyapp 1
  elif grep -q 'name="verify_app" value="false"' "$PREF" 2>/dev/null; then
    setprop debug.normsg.verifyapp 0
  fi
  return 0
}
