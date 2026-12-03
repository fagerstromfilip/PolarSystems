#!/usr/bin/env bash
# Headless smoke test: boots a real NeoForge server (installed from the installer jar) with PolarBridge-neoforge in mods/ and
# checks that the plugin enables, answers /polarcraft status and a console command, and stops cleanly.
# Usage: smoke/neoforge-smoke.sh <neoforge-installer.jar> [PolarBridge-neoforge.jar]   (needs Java 25, ~1 GB RAM, port 25599)
set -euo pipefail
SERVER=$(realpath "${1:?server jar}")
HERE=$(dirname "$0")
PLUGIN=${2:-$(ls "$HERE"/../neoforge/build/libs/PolarBridge-neoforge-*.jar)}
PLUGIN=$(realpath "$PLUGIN")
DIR=$(mktemp -d)
trap 'kill "$PID" 2>/dev/null || true; rm -rf "$DIR"' EXIT
mkdir -p "$DIR/mods"
cp "$PLUGIN" "$DIR/mods/"
(cd "$DIR" && java -jar "$SERVER" --installServer > install.log 2>&1) || { tail -20 "$DIR/install.log"; echo "FAIL: install"; exit 1; }
echo "eula=true" > "$DIR/eula.txt"
printf 'online-mode=false\nserver-port=25599\nview-distance=2\nsimulation-distance=2\n' > "$DIR/server.properties"
ARGS=$(ls "$DIR"/libraries/net/neoforged/neoforge/*/unix_args.txt)
mkfifo "$DIR/in"
(cd "$DIR" && exec java -Xmx1G @"$ARGS" nogui < "$DIR/in" > "$DIR/out.log" 2>&1) &
PID=$!
exec 3> "$DIR/in"
for _ in $(seq 400); do grep -q 'Done (' "$DIR/out.log" 2>/dev/null && break; sleep 1; done
grep -q 'Done (' "$DIR/out.log" || { tail -30 "$DIR/out.log"; echo "FAIL: server did not start"; exit 1; }
echo "polarcraft status" >&3
echo "list" >&3
echo "ban" >&3
sleep 3
echo "stop" >&3
wait "$PID" || true
fail=0
check() { grep -q -- "$1" "$DIR/out.log" && echo "ok: $2" || { echo "FAIL: $2"; fail=1; }; }
check 'polarbridge' 'mod loaded'
check 'PolarBridge .*(neoforge)' '/polarcraft status answers'
check 'There are 0 of a max' 'console command runs'
check 'Usage: /ban <player>' 'ban is ours, not vanilla'
if grep -E 'ERROR|Exception' "$DIR/out.log" | grep -v 'kqueue\|OSX\|Appender\|Mixin\|WebSocket\|Connection refused\|ConnectException' | head -5 | grep .; then
    echo "FAIL: errors in log"; fail=1
fi
exit $fail
