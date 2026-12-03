#!/usr/bin/env bash
# Checks the layout of a release directory made by install/build-release.sh.
#   bash install/tests/release-layout-test.sh <release-dir>
set -uo pipefail

[[ $# -eq 1 && -d $1 ]] || { echo "usage: release-layout-test.sh <release-dir>" >&2; exit 2; }
REL="$(cd "$1" && pwd)"

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
check() { # name cmd... : cmd must succeed
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then ok "$name"; else fail "$name"; fi
}

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

CORE=(polarbot.jar polarinstall.jar polarmanager.jar polarsystems-deploy.tar.gz)
APPS=(PolarInstall-windows-x64.zip PolarInstall-macos-arm64.zip PolarInstall-macos-x64.zip
  PolarInstall-linux-x64.tar.gz PolarInstall-linux-aarch64.tar.gz)
EXPECTED=(SHA256SUMS install.ps1 install.sh "${CORE[@]}" "${APPS[@]}")

# 12 files, exactly the expected names; SHA256SUMS lists the 11 others, sorted, and verifies.
got="$(cd "$REL" && ls -A | LC_ALL=C sort | tr '\n' ' ')"
want="$(printf '%s\n' "${EXPECTED[@]}" | LC_ALL=C sort | tr '\n' ' ')"
[[ $got == "$want" ]] && ok "the release dir has exactly the 12 assets" || fail "assets differ: $got"
listed="$(awk '{ print $2 }' "$REL/SHA256SUMS" | tr -d '*' | LC_ALL=C sort | tr '\n' ' ')"
want_listed="$(printf '%s\n' "${EXPECTED[@]}" | grep -vx SHA256SUMS | LC_ALL=C sort | tr '\n' ' ')"
[[ $listed == "$want_listed" ]] && ok "SHA256SUMS lists the 11 other assets" || fail "SHA256SUMS lists: $listed"
check "sha256sum -c --strict" bash -c 'cd "$1" && sha256sum -c --strict SHA256SUMS' _ "$REL"

# Core lines: the four lines for the core assets, exactly as sha256sum printed them.
grep -E " (polarbot\.jar|polarinstall\.jar|polarmanager\.jar|polarsystems-deploy\.tar\.gz)\$" "$REL/SHA256SUMS" > "$TMP/core.txt"
[[ $(wc -l < "$TMP/core.txt") -eq 4 ]] && ok "four core lines in SHA256SUMS" || fail "core lines in SHA256SUMS"

# The window app's jar carries the core sums and the tag; the jar inside every archive is the same.
rm -rf "$TMP/win" && mkdir -p "$TMP/win"
unzip -q "$REL/PolarInstall-windows-x64.zip" -d "$TMP/win"
# Windows: PolarInstall.exe (PE), jre/bin/java.exe, README.txt
[[ -f $TMP/win/PolarInstall.exe && "$(head -c2 "$TMP/win/PolarInstall.exe")" == MZ ]] \
  && ok "windows: PolarInstall.exe starts with MZ" || fail "windows: PolarInstall.exe"
check "windows: jre/bin/java.exe" test -f "$TMP/win/jre/bin/java.exe"
check "windows: README.txt" test -f "$TMP/win/README.txt"
names="$(unzip -Z1 "$REL/PolarInstall-windows-x64.zip" | cut -d/ -f1 | LC_ALL=C sort -u | tr '\n' ' ')"
[[ $names == "PolarInstall.exe README.txt jre " ]] && ok "windows: top level is exe, jre, README" || fail "windows top level: $names"

# macOS, both architectures.
for arch in arm64 x64; do
  z="$REL/PolarInstall-macos-$arch.zip"
  d="$TMP/mac-$arch"
  mkdir -p "$d"
  unzip -q "$z" -d "$d"
  app="$d/PolarInstall.app/Contents"
  if python3 -I -c '
import plistlib, sys
p = plistlib.load(open(sys.argv[1], "rb"))
want = {"CFBundleExecutable": "PolarInstall", "CFBundleIdentifier": "net.polarsystems.polarinstall",
        "CFBundleName": "PolarInstall", "CFBundlePackageType": "APPL", "LSMinimumSystemVersion": "11.0"}
assert all(p.get(k) == v for k, v in want.items()), p
assert p["NSHighResolutionCapable"] is True
assert "@" not in p["CFBundleVersion"] + p["CFBundleShortVersionString"], p
' "$app/Info.plist"; then ok "macos-$arch: Info.plist is valid with the right keys"; else fail "macos-$arch: Info.plist"; fi
  mode="$(zipinfo "$z" PolarInstall.app/Contents/MacOS/PolarInstall | awk '{ print $1 }')"
  [[ $mode == -rwxr-xr-x ]] && ok "macos-$arch: Contents/MacOS/PolarInstall is 755" || fail "macos-$arch: launcher mode $mode"
  check "macos-$arch: launcher starts with the bash shebang" bash -c '[[ "$(head -n1 "$1")" == "#!/bin/bash" ]]' _ "$app/MacOS/PolarInstall"
  check "macos-$arch: Resources/jre/bin/java" test -f "$app/Resources/jre/bin/java"
  check "macos-$arch: Resources/polarinstall-gui.jar" test -f "$app/Resources/polarinstall-gui.jar"
  # zip -y keeps the JRE's symlinks as symlinks: the zip has as many as the pinned JRE archive
  # (the Temurin 25 macOS JRE has none today, so 0 is expected; the check guards a future JRE).
  jre_file="$(awk -v p="mac-$([[ $arch == arm64 ]] && echo aarch64 || echo "$arch")" '$1 == p { print $2 }' "$(dirname "$0")/../jre.txt")"
  jre_tar="${XDG_CACHE_HOME:-$HOME/.cache}/polarinstall-build/$jre_file"
  if [[ -f $jre_tar ]]; then
    want_links="$(tar -tvzf "$jre_tar" | grep -c '^l' || true)"
    links="$(zipinfo "$z" | grep -c '^l' || true)"
    [[ $links -eq $want_links ]] && ok "macos-$arch: symlinks kept as symlinks ($links of $want_links)" \
      || fail "macos-$arch: $links symlinks in the zip, the JRE has $want_links"
  else
    echo "skip macos-$arch: symlink check needs $jre_tar"
  fi
done

# Linux, both architectures.
for arch in x64 aarch64; do
  t="$REL/PolarInstall-linux-$arch.tar.gz"
  d="$TMP/linux-$arch"
  mkdir -p "$d"
  tar -xzf "$t" -C "$d"
  top="$(tar -tzf "$t" | cut -d/ -f1 | LC_ALL=C sort -u | tr '\n' ' ')"
  [[ $top == "PolarInstall " ]] && ok "linux-$arch: single top-level PolarInstall/" || fail "linux-$arch top level: $top"
  check "linux-$arch: PolarInstall is executable" test -x "$d/PolarInstall/PolarInstall"
  check "linux-$arch: jre/bin/java" test -x "$d/PolarInstall/jre/bin/java"
  check "linux-$arch: polarinstall-gui.jar" test -f "$d/PolarInstall/polarinstall-gui.jar"
  check "linux-$arch: polarinstall.png" test -f "$d/PolarInstall/polarinstall.png"
done
[[ "$(head -c4 "$TMP/linux-x64/PolarInstall/PolarInstall" | od -An -tx1 | tr -d ' \n')" == 7f454c46 ]] \
  && ok "linux-x64: launcher is an ELF binary" || fail "linux-x64: launcher is not ELF"
[[ "$(head -n1 "$TMP/linux-aarch64/PolarInstall/PolarInstall")" == "#!/bin/sh" ]] \
  && ok "linux-aarch64: launcher is the shell script" || fail "linux-aarch64: launcher"

# The jar is the same in every archive, and carries the core sums and the tag.
jar="$TMP/linux-x64/PolarInstall/polarinstall-gui.jar"
same=1
for j in "$TMP/linux-aarch64/PolarInstall/polarinstall-gui.jar" \
  "$TMP/mac-arm64/PolarInstall.app/Contents/Resources/polarinstall-gui.jar" \
  "$TMP/mac-x64/PolarInstall.app/Contents/Resources/polarinstall-gui.jar"; do
  cmp -s "$jar" "$j" || same=0
done
((same)) && ok "the same polarinstall-gui.jar in every archive" || fail "polarinstall-gui.jar differs between archives"
unzip -p "$jar" net/polarsystems/install/core-sums.txt > "$TMP/jar-sums.txt" 2>/dev/null
cmp -s "$TMP/jar-sums.txt" "$TMP/core.txt" && ok "jar core-sums.txt equals the core four lines of SHA256SUMS" \
  || fail "jar core-sums.txt differs from the core lines"
tag="$(unzip -p "$jar" net/polarsystems/install/release.txt 2>/dev/null | tr -d '\n')"
[[ $tag =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$ ]] && ok "jar release.txt holds a tag ($tag)" || fail "jar release.txt: '$tag'"
cmp -s <(tail -c "$(stat -c %s "$jar")" "$TMP/win/PolarInstall.exe") "$jar" \
  && ok "PolarInstall.exe wraps the same jar" || fail "PolarInstall.exe does not end with polarinstall-gui.jar"

# PolarInstall.exe only ever starts the JRE unpacked next to it. The launch4j config the build wrote
# (build-release.sh passes -Pl4j-debug=true) must not ask for a Java version, and the zip must hold
# what that config points at. The exe header (everything before the wrapped jar) is checked too,
# because that is what actually ships.
L4J_XML="${L4J_XML:-$(cd "$(dirname "$0")/../.." && pwd)/kt/polarinstall-gui/build/tmp/createExe/createExe.xml}"
UNPACK_MSG="Unpack the whole zip first, then start PolarInstall.exe"
if [[ -f $L4J_XML ]]; then
  l4j() { python3 -I -c '
import sys, xml.etree.ElementTree as ET
r = ET.parse(sys.argv[1]).getroot()
n = r.find(sys.argv[2])
print("" if n is None or n.text is None else n.text.strip())' "$L4J_XML" "$1"; }
  jre_path="$(l4j jre/path)"
  [[ $jre_path == jre ]] && ok "launch4j: jre path is the relative 'jre' (no separator, no absolute path)" || fail "launch4j: jre path '$jre_path'"
  [[ -z "$(l4j jre/minVersion)" && -z "$(l4j jre/maxVersion)" ]] \
    && ok "launch4j: no min/max Java version (no system Java search)" || fail "launch4j: min/max version set"
  [[ "$(l4j jre/requiresJdk)" == false ]] && ok "launch4j: no JDK required" || fail "launch4j: requiresJdk"
  [[ "$(l4j chdir)" == . ]] && ok "launch4j: working directory is the exe folder (chdir .)" || fail "launch4j: chdir '$(l4j chdir)'"
  [[ -z "$(l4j downloadUrl)" ]] && ok "launch4j: no Java download URL" || fail "launch4j: downloadUrl set"
  [[ -z "$(python3 -I -c '
import sys, xml.etree.ElementTree as ET
print("".join(c.text or "" for c in ET.parse(sys.argv[1]).getroot().iter("cp")))' "$L4J_XML")" ]] \
    && ok "launch4j: no extra classpath entries (only the wrapped jar)" || fail "launch4j: classpath entries"
  for m in jreNotFoundErr jreVersionErr launcherErr; do
    [[ "$(l4j messages/$m)" == "$UNPACK_MSG" ]] && ok "launch4j: $m says to unpack the zip" || fail "launch4j: $m is '$(l4j messages/$m)'"
  done
  [[ "$(l4j messages/startupErr)" == *"$UNPACK_MSG" ]] && ok "launch4j: startupErr says to unpack the zip" || fail "launch4j: startupErr"
  # The zip holds jre/bin/javaw.exe (the gui header starts javaw) and java.exe next to PolarInstall.exe.
  for b in javaw.exe java.exe; do
    check "windows: $jre_path/bin/$b next to PolarInstall.exe" test -f "$TMP/win/$jre_path/bin/$b"
  done
else
  fail "no launch4j config at $L4J_XML (build with -Pl4j-debug=true, or set L4J_XML)"
fi
exe_size="$(stat -c %s "$TMP/win/PolarInstall.exe")"
head -c "$((exe_size - $(stat -c %s "$jar")))" "$TMP/win/PolarInstall.exe" > "$TMP/exe-header.bin"
strings -n 3 "$TMP/exe-header.bin" > "$TMP/exe-header.txt"
grep -qxF "$UNPACK_MSG" "$TMP/exe-header.txt" && ok "exe header: has the unpack message" || fail "exe header: unpack message missing"
grep -viE "schemas\.microsoft\.com" "$TMP/exe-header.txt" | grep -qiE 'java\.com|http://|https://' && fail "exe header: has a URL (java.com download)" || ok "exe header: no download URL"
grep -qF 'lib\' "$TMP/exe-header.txt" && fail "exe header: has a lib\ classpath" || ok "exe header: no lib\ classpath"
# The launch4j settings resource: jre path, then the app strings. A min/max version would be a bare
# number (a two-character "21" too) between "jre" and the title.
settings="$(strings -n 2 "$TMP/exe-header.bin" | awk '$0 == "jre" { on = 1 } on { print } /^PolarInstall$/ && on { exit }')"
[[ $settings == $'jre\nPolarInstall' ]] && ok "exe header: settings hold the jre path and no version" || fail "exe header: settings resource: $(echo "$settings" | tr '\n' '|')"

# The bootstraps bake only the core four hashes.
for f in install.sh install.ps1; do
  baked="$(tr -d '\r' < "$REL/$f" | grep -oE '[0-9a-f]{64}  ?\*?[A-Za-z0-9._-]+' | awk '{ print $2 }' | tr -d '*' | LC_ALL=C sort -u | tr '\n' ' ')"
  [[ $baked == "polarbot.jar polarinstall.jar polarmanager.jar polarsystems-deploy.tar.gz " ]] \
    && ok "$f bakes only the core four sums" || fail "$f bakes: $baked"
  for a in "${APPS[@]}"; do
    grep -q "$a" "$REL/$f" && fail "$f mentions $a"
  done
done

echo
if ((FAILS)); then echo "$FAILS check(s) failed"; exit 1; fi
echo "all release layout checks passed"
