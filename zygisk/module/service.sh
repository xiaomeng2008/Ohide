#!/system/bin/sh
# Ohide public property bridge. Retry until app prefs are available after unlock.
MODDIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)"
[ -n "$MODDIR" ] && [ -f "$MODDIR/common.sh" ] || exit 0
. "$MODDIR/common.sh"

i=0
while [ "$i" -lt 60 ]; do
  forward_ui_props && break
  sleep 1
  i=$((i + 1))
done
