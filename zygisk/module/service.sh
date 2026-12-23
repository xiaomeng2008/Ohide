#!/system/bin/sh
# Ohide public property bridge. Retry until app prefs are available after unlock.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

i=0
while [ "$i" -lt 60 ]; do
  forward_ui_props && break
  sleep 1
  i=$((i + 1))
done
