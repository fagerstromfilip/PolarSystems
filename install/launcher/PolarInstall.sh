#!/bin/sh
# PolarInstall launcher for aarch64 (POSIX sh). Same behaviour as polarinstall-launcher.c:
# runs <dir>/jre/bin/java -jar <dir>/polarinstall-gui.jar "$@", where <dir> is this script's dir.
MSG='PolarInstall: unpack the whole archive first (jre/ is missing next to PolarInstall)'
dir=$(cd "$(dirname "$0")" && pwd) || exit 1
java="$dir/jre/bin/java"
if [ ! -x "$java" ]; then
    if command -v zenity >/dev/null 2>&1; then
        zenity --error --title=PolarInstall --text="$MSG" || true
    fi
    echo "$MSG" >&2
    exit 1
fi
exec "$java" -jar "$dir/polarinstall-gui.jar" "$@"
