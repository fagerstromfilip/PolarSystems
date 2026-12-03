#!/usr/bin/env bash
# Tests the Linux launchers in install/launcher/: the C launcher (x64) and the POSIX shell launcher.
# Each launcher runs from a directory whose path contains a space, with a fake jre/bin/java that
# prints its arguments. Without jre/ both must exit 1 with the missing-archive message.
#   bash install/tests/launcher-test.sh
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }

MSG='PolarInstall: unpack the whole archive first (jre/ is missing next to PolarInstall)'
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Build the C launcher first, while the normal PATH is still in place.
mkdir -p "$TMP/c/with space" "$TMP/c/no jre" "$TMP/sh/with space" "$TMP/sh/no jre"
C_SRC=install/launcher/polarinstall-launcher.c
if ! gcc -O2 -Wall -Wextra -Werror -static-pie -o "$TMP/c/with space/PolarInstall" "$C_SRC" 2>/dev/null; then
  gcc -O2 -Wall -Wextra -Werror -o "$TMP/c/with space/PolarInstall" "$C_SRC" || { echo "FAIL build C launcher"; exit 1; }
fi
strip "$TMP/c/with space/PolarInstall"
cp "$TMP/c/with space/PolarInstall" "$TMP/c/no jre/PolarInstall"
cp install/launcher/PolarInstall.sh "$TMP/sh/with space/PolarInstall"
cp install/launcher/PolarInstall.sh "$TMP/sh/no jre/PolarInstall"
chmod +x "$TMP"/*/*/PolarInstall

# Fake JRE: prints its arguments on one line.
for d in "$TMP/c/with space" "$TMP/sh/with space"; do
  mkdir -p "$d/jre/bin"
  printf '#!/bin/sh\nprintf "%%s\\n" "$*"\n' > "$d/jre/bin/java"
  chmod +x "$d/jre/bin/java"
done

# PATH without zenity: only dirname (the shell launcher needs it) is reachable.
BIN="$TMP/bin"
mkdir -p "$BIN"
ln -s "$(command -v dirname)" "$BIN/dirname"

# expect_output NAME WANT CMD...: CMD must exit 0 and print exactly WANT.
expect_output() {
  local name="$1" want="$2" out rc
  shift 2
  out="$(PATH="$BIN" "$@" 2>&1)"; rc=$?
  if [[ $rc -eq 0 && "$out" == "$want" ]]; then ok "$name"
  else fail "$name (exit $rc): $out"; fi
}
# expect_missing NAME CMD...: CMD must exit 1 and write exactly MSG to stderr.
expect_missing() {
  local name="$1" err rc
  shift
  err="$(PATH="$BIN" "$@" 2>&1 >/dev/null)"; rc=$?
  if [[ $rc -eq 1 && "$err" == "$MSG" ]]; then ok "$name"
  else fail "$name (exit $rc): $err"; fi
}

for kind in c sh; do
  app="$(cd -P "$TMP/$kind/with space" && pwd -P)"
  launcher="$TMP/$kind/with space/PolarInstall"
  expect_output "$kind launcher runs jre/bin/java with -jar and args" \
    "-jar $app/polarinstall-gui.jar --x" "$launcher" --x
  expect_missing "$kind launcher without jre/ exits 1 with message" \
    "$TMP/$kind/no jre/PolarInstall" --x
done

echo
if ((FAILS)); then echo "$FAILS check(s) failed"; exit 1; fi
echo "all launcher checks passed"
