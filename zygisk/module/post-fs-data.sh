#!/system/bin/sh
# Ohide public property bridge. This module only forwards UI switches to system properties.
MODDIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd)"
[ -n "$MODDIR" ] && [ -f "$MODDIR/common.sh" ] || exit 0
. "$MODDIR/common.sh"

forward_ui_props || true
