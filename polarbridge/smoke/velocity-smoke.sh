#!/usr/bin/env bash
# Headless smoke test: boots a real Velocity jar with PolarBridge-velocity installed and
# checks that the plugin enables, answers /polarcraft status and a console command, and stops cleanly.
# Usage: smoke/bukkit-smoke.sh <server.jar> [PolarBridge-velocity.jar]   (needs Java 25, ~1 GB RAM, port 25577)
set -euo pipefail
SERVER=$(realpath "${1:?server jar}")
HERE=$(dirname "$0")
PLUGIN=${2:-$(ls "$HERE"/../velocity/build/libs/PolarBridge-velocity-*.jar)}
PLUGIN=$(realpath "$PLUGIN")
DIR=$(mktemp -d)
trap 'kill "$PID" 2>/dev/null || true; rm -rf "$DIR"' EXIT
mkdir -p "$DIR/plugins"
cp "$PLUGIN" "$DIR/plugins/"
mkfifo "$DIR/in"
(cd "$DIR" && exec java -Xmx512M -jar "$SERVER" < "$DIR/in" > "$DIR/out.log" 2>&1) &
PID=$!
exec 3> "$DIR/in"
for _ in $(seq 120); do grep -q 'Done (' "$DIR/out.log" 2>/dev/null && break; sleep 1; done
grep -q 'Done (' "$DIR/out.log" || { tail -30 "$DIR/out.log"; echo "FAIL: server did not start"; exit 1; }
echo "polarcraft status" >&3
echo "ban" >&3
sleep 3
echo "shutdown" >&3
wait "$PID" || true
fail=0
check() { grep -q "$1" "$DIR/out.log" && echo "ok: $2" || { echo "FAIL: $2"; fail=1; }; }
check 'Loaded plugin polarbridge' 'plugin loaded'
check 'PolarBridge .*(velocity)' '/polarcraft status answers'
check 'Usage: /ban <player>' 'ban is ours, not vanilla'
if grep -E 'ERROR|Exception' "$DIR/out.log" | grep -v 'WebSocket\|Connection refused\|ConnectException' | head -5 | grep .; then
    echo "FAIL: errors in log"; fail=1
fi
exit $fail
