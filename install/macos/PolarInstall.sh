#!/bin/bash
# PolarInstall launcher inside PolarInstall.app/Contents/MacOS.
dir="$(cd "$(dirname "$0")/.." && pwd)"
exec "$dir/Resources/jre/bin/java" -Xdock:name=PolarInstall -Dapple.awt.application.appearance=system -jar "$dir/Resources/polarinstall-gui.jar" "$@"
