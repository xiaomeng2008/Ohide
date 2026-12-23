#!/system/bin/sh
# Ohide public property bridge. This module only forwards UI switches to system properties.
MODDIR=${0%/*}
. "$MODDIR/common.sh"

forward_ui_props || true
