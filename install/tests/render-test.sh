#!/usr/bin/env bash
# shellcheck disable=SC2016 # the bash -c '...' bodies are expanded by the inner shell
# Rendering of the bootstrap scripts (install/render.sh) and, with RENDER_TEST_NETWORK=1, the
# rendered install.sh against the real pinned JRE download.
#   bash install/tests/render-test.sh
#   RENDER_TEST_NETWORK=1 bash install/tests/render-test.sh   (downloads the ~50 MB JRE twice)
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
# check NAME CMD...: the command must succeed.
check() {
  local name="$1"
  shift
  if "$@"; then ok "$name"; else fail "$name"; fi
}
# expect NAME EXPECTED_TEXT CMD...: the command must exit non-zero and print EXPECTED_TEXT.
expect() {
  local name="$1" want="$2" out rc
  shift 2
  out="$("$@" 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"$want"* ]]; then ok "$name"
  else fail "$name (exit $rc, wanted text '$want'): $out"; fi
}

TMP="$(mktemp -d)"
trap 'chmod -R u+w "$TMP" 2>/dev/null; rm -rf "$TMP"' EXIT

# A fake release: the four assets with made-up content and their SHA256SUMS.
ASSETS="$TMP/assets"
mkdir -p "$ASSETS"
for f in polarinstall.jar polarbot.jar polarmanager.jar polarsystems-deploy.tar.gz; do
  printf 'fake %s\n' "$f" > "$ASSETS/$f"
done
(cd "$ASSETS" && sha256sum polarinstall.jar polarbot.jar polarmanager.jar polarsystems-deploy.tar.gz > SHA256SUMS)
PI_SHA="$(sha256sum "$ASSETS/polarinstall.jar" | cut -d' ' -f1)"

OUT="$TMP/out"
if out="$(bash install/render.sh v9.8.7 "$ASSETS" "$OUT" 2>&1)"; then ok "render succeeds"
else fail "render succeeds: $out"; fi
SH="$OUT/install.sh"
PS="$OUT/install.ps1"
check "install.sh written" test -s "$SH"
check "install.ps1 written" test -s "$PS"

check "no placeholder left in install.sh" bash -c '! grep -n "@[A-Z][A-Z0-9_]*@" "$1"' _ "$SH"
check "no placeholder left in install.ps1" bash -c '! grep -n "@[A-Z][A-Z0-9_]*@" "$1"' _ "$PS"
check "release tag in install.sh" grep -q "'v9.8.7'" "$SH"
check "release tag in install.ps1" grep -q "'v9.8.7'" "$PS"
check "polarinstall.jar hash in install.sh" grep -q "$PI_SHA" "$SH"
check "polarinstall.jar hash in install.ps1" grep -q "$PI_SHA" "$PS"
while read -r line; do
  check "sums line in install.sh: ${line##* }" grep -qxF "$line" "$SH"
  check "sums line in install.ps1: ${line##* }" grep -qxF "$line"$'\r' "$PS"
done < "$ASSETS/SHA256SUMS"

check "jre.txt has a version line" grep -qE '^version jdk-[0-9]' install/jre.txt
JRE_VERSION="$(awk '$1 == "version" { print $2 }' install/jre.txt)"
check "JRE version in install.sh" grep -qF "'$JRE_VERSION'" "$SH"
check "JRE version in install.ps1" grep -qF "'$JRE_VERSION'" "$PS"
platforms=0
while read -r platform file sha; do
  [[ $platform == version ]] && continue
  platforms=$((platforms + 1))
  if [[ $platform == windows-* ]]; then target="$PS"; else target="$SH"; fi
  check "$platform JRE file in $(basename "$target")" grep -qF "'$file'" "$target"
  check "$platform JRE hash in $(basename "$target")" grep -qF "'$sha'" "$target"
done < install/jre.txt
check "jre.txt lists five platforms" test "$platforms" -eq 5

# The Linux distribution is named on the first line and anything but Ubuntu, Debian or Fedora
# gets a warning; the script carries on either way. Adoptium is unreachable here (an unroutable
# proxy, empty cache), so the run stops at the JRE download, after those lines.
if [[ "$(uname -s)" == Linux ]]; then
  # os_release_run NAME: runs install.sh with the fake os-release $TMP/os-release-NAME.
  os_release_run() {
    env https_proxy=http://127.0.0.1:9 HTTPS_PROXY=http://127.0.0.1:9 XDG_CACHE_HOME="$TMP/cache-osr-$1" \
      POLARINSTALL_BASE_URL="file://$ASSETS" POLARINSTALL_OS_RELEASE="$TMP/os-release-$1" sh "$SH" --plan 2>&1
  }
  printf 'PRETTY_NAME="Ubuntu 24.04.1 LTS"\nNAME="Ubuntu"\nID=ubuntu\nID_LIKE=debian\n' > "$TMP/os-release-ubuntu"
  out="$(os_release_run ubuntu)"
  if [[ "$(head -n 1 <<< "$out")" == *"Ubuntu 24.04.1 LTS"* && "$out" != *warning* ]]; then ok "os-release line: Ubuntu named, no warning"
  else fail "os-release line: Ubuntu named, no warning: $out"; fi
  printf 'NAME="Arch Linux"\nPRETTY_NAME="Arch Linux"\nID=arch\n' > "$TMP/os-release-arch"
  out="$(os_release_run arch)"
  if [[ "$(head -n 1 <<< "$out")" == *"Arch Linux"* && "$out" == *"warning: Arch Linux is not tested (Ubuntu, Debian and Fedora are)"* \
    && "$out" == *"Downloading the Java runtime"* ]]; then ok "os-release line: Arch warned, continues"
  else fail "os-release line: Arch warned, continues: $out"; fi
  printf "NAME='Linux Mint'\nPRETTY_NAME='Linux Mint 22'\nID=linuxmint\nID_LIKE=\"ubuntu debian\"\n" > "$TMP/os-release-mint"
  out="$(os_release_run mint)"
  if [[ "$(head -n 1 <<< "$out")" == *"Linux Mint 22 ("* && "$out" != *warning* ]]; then ok "os-release line: ID_LIKE ubuntu counts, single quotes stripped"
  else fail "os-release line: ID_LIKE ubuntu counts, single quotes stripped: $out"; fi
  # Read with sed, never run: no `. "$pi_osr"` / `source` on the os-release variable or paths.
  check "install.sh does not source os-release" \
    bash -c '! grep -nE "(^|[[:space:];&|])(\.|source)[[:space:]]+(\"?\\\$\{?(pi_osr|POLARINSTALL_OS_RELEASE)|\"?/(etc|usr/lib)/os-release)" "$1"' _ "$SH"
  check "install.sh falls back to /usr/lib/os-release" grep -qF 'pi_osr=/usr/lib/os-release' "$SH"
else echo "skipped: os-release cases need Linux"; fi

# Windows: a non-elevated run asks for administrator rights itself (UAC), inside the admin check.
admin_line="$(grep -n 'if (-not $principal.IsInRole' "$PS" | head -n 1 | cut -d: -f1)"
bits_line="$(grep -n 'Is64BitOperatingSystem' "$PS" | head -n 1 | cut -d: -f1)"
runas_line="$(grep -n "Verb = 'runas'" "$PS" | head -n 1 | cut -d: -f1)"
if [[ -n $admin_line && -n $bits_line && -n $runas_line && $admin_line -lt $runas_line && $runas_line -lt $bits_line ]]
then ok "install.ps1 self-elevates inside the admin check"
else fail "install.ps1 self-elevates inside the admin check (admin $admin_line, RunAs $runas_line, 64-bit $bits_line)"; fi
check "install.ps1 iex path uses -EncodedCommand" grep -qF "'-EncodedCommand'" "$PS"
check "install.ps1 re-downloads the pinned release script" grep -qF "https://get.polarsystems.net/v9.8.7/install.ps1" "$PS"
check "install.ps1 marks the elevated run" grep -qF 'POLARINSTALL_SELF_ELEVATED' "$PS"
check "install.ps1 -File path passes --self-elevated" grep -qF "'--self-elevated'" "$PS"
check "install.ps1 explains declined UAC" grep -qF 'Administrator rights were declined; nothing was changed.' "$PS"
check "install.ps1 elevated window waits for Enter" grep -qF "Read-Host 'Press Enter to close'" "$PS"
check "install.ps1 -File path passes the base URL as a marker" grep -qF "\$baseUrlMarker = '--polarinstall-base-url'" "$PS"
check "install.ps1 turns the marker back into POLARINSTALL_BASE_URL" grep -qF '$env:POLARINSTALL_BASE_URL = $Rest[1]' "$PS"
# The one exit allowed outside the $runAsFile guard: the end of the elevated iex command text,
# a process of our own. It must appear exactly once, in the line that builds that text.
ELEVATED_EXIT="exit 1 }; exit \$LASTEXITCODE'"
check "install.ps1 elevated iex text ends with its status, once, in the text builder" \
  bash -c '[ "$(grep -cF "$2" "$1")" = 1 ] && grep -F "$2" "$1" | grep -qE "^[[:space:]]*\\\$cmd \+= .*catch \{"' _ "$PS" "$ELEVATED_EXIT"
# Every exit from the 64-bit check on (and in the not-elevated-after-all branch) comes right
# after Wait-Close, so the elevated window never closes unseen.
check "install.ps1 every exit after the admin check follows Wait-Close" \
  awk -v from="$(grep -n 'if ($selfElevated) {' "$PS" | head -n 1 | cut -d: -f1)" \
      -v skip_from="$(grep -n 'Ask for administrator rights' "$PS" | head -n 1 | cut -d: -f1)" \
      -v skip_to="$(grep -n 'Is64BitOperatingSystem' "$PS" | head -n 1 | cut -d: -f1)" '
    { sub(/\r$/, "") }
    NR >= from && !(NR >= skip_from && NR < skip_to) && /if \(\$runAsFile\) \{ exit / {
      n++; if (prev !~ /^[[:space:]]*Wait-Close( |$)/) bad = 1
    }
    /[^[:space:]]/ { prev = $0 }
    END { exit (bad || n < 4) }' "$PS"
check "install.ps1 no longer tells the user to reopen PowerShell" bash -c '! grep -qF "open PowerShell as Administrator" "$1"' _ "$PS"

check "install.ps1 is pure ASCII" bash -c '! LC_ALL=C grep -nP "[^\x00-\x7F]" "$1"' _ "$PS"
# Under iex exit would close the window: every exit outside a comment is behind $runAsFile.
check "install.ps1 calls exit only when run as a file" \
  bash -c '! grep -nw "exit" "$1" | grep -v "^[0-9]*:[[:space:]]*#" | grep -vF "if (\$runAsFile) { exit " | grep -vF "$2"' _ "$PS" "$ELEVATED_EXIT"
check "install.ps1 run as a file exits with PolarInstall's status" grep -qF 'if ($runAsFile) { exit $LASTEXITCODE }' "$PS"
check "install.ps1 has CRLF line endings" bash -c '! grep -qv $'"'"'\r$'"'"' "$1"' _ "$PS"
check "install.sh has LF line endings" bash -c '! grep -q $'"'"'\r'"'"' "$1"' _ "$SH"
check "install.sh is executable" test -x "$SH"
check "install.sh parses with sh -n" sh -n "$SH"

if command -v dash >/dev/null 2>&1; then check "dash -n install.sh" dash -n "$SH"
else echo "skipped: dash not installed"; fi
if command -v shellcheck >/dev/null 2>&1; then check "shellcheck -s sh install.sh" shellcheck -s sh "$SH"
else echo "skipped: shellcheck not installed"; fi
if command -v pwsh >/dev/null 2>&1; then
  # The path goes in the environment: pwsh -Command does not pass extra arguments as $args.
  check "install.ps1 parses" env PS_FILE="$PS" pwsh -NoProfile -Command '$t = $null; $e = $null; [void][System.Management.Automation.Language.Parser]::ParseFile($env:PS_FILE, [ref]$t, [ref]$e); if ($e) { $e | ForEach-Object { Write-Host $_.Message }; exit 1 }'
  # Run as a file it ends with exit (here 1: this is not Windows) ...
  expect "install.ps1 -File exits non-zero on failure" "for Windows" pwsh -NoProfile -File "$PS" --yes
  # ... but iex'd from another script it returns, and that script carries on.
  printf 'Get-Content -LiteralPath $args[0] -Raw | iex\nWrite-Host "wrapper continued"\n' > "$TMP/wrapper.ps1"
  out="$(pwsh -NoProfile -File "$TMP/wrapper.ps1" "$PS" 2>&1)"; rc=$?
  if [[ $rc -eq 0 && "$out" == *"wrapper continued"* ]]; then ok "install.ps1 under iex in a script does not end that script"
  else fail "install.ps1 under iex in a script does not end that script (exit $rc): $out"; fi
else echo "skipped: pwsh not installed"; fi

# Renderer input errors.
expect "render: wrong argument count" "usage" bash install/render.sh v1
NOPI="$TMP/nopi"
mkdir -p "$NOPI"
grep -v ' polarinstall.jar$' "$ASSETS/SHA256SUMS" > "$NOPI/SHA256SUMS"
expect "render: polarinstall.jar missing from SHA256SUMS" "polarinstall.jar" bash install/render.sh v1 "$NOPI" "$TMP/out-nopi"
BADSUMS="$TMP/badsums"
mkdir -p "$BADSUMS"
{ cat "$ASSETS/SHA256SUMS"; echo "not a sums line"; } > "$BADSUMS/SHA256SUMS"
expect "render: malformed SHA256SUMS line" "malformed" bash install/render.sh v1 "$BADSUMS" "$TMP/out-bad"
expect "render: no SHA256SUMS" "SHA256SUMS" bash install/render.sh v1 "$TMP/nowhere" "$TMP/out-none"
expect "render: bad tag" "tag" bash install/render.sh 'v1|x' "$ASSETS" "$TMP/out-tag"
EXTRA="$TMP/extra"
mkdir -p "$EXTRA"
{ cat "$ASSETS/SHA256SUMS"; echo "$PI_SHA  other.jar"; } > "$EXTRA/SHA256SUMS"
expect "render: unexpected name in SHA256SUMS" "unexpected name" bash install/render.sh v1 "$EXTRA" "$TMP/out-extra"
# A copy of install/ whose template has a placeholder render.sh does not know.
UNK="$TMP/unknown"
cp -r install "$UNK"
printf '# @NOT_A_PLACEHOLDER@\n' >> "$UNK/install.sh.in"
expect "render: unknown placeholder left" "@NOT_A_PLACEHOLDER@" bash "$UNK/render.sh" v1 "$ASSETS" "$TMP/out-unk"
check "render: a failed render leaves no file" bash -c '[ -z "$(ls -A "$1")" ]' _ "$TMP/out-unk"

if [[ "${RENDER_TEST_NETWORK:-}" != 1 ]]; then
  echo "skipped: network cases (set RENDER_TEST_NETWORK=1)"
elif [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
  echo "skipped: network cases need linux-x64"
else
  # Good pin: the JRE is downloaded, verified, unpacked and run; the fake polarinstall.jar is not
  # a real jar, so java itself reports that, which proves the script got as far as running it.
  CACHE="$TMP/cache-good"
  out="$(POLARINSTALL_BASE_URL="file://$ASSETS" XDG_CACHE_HOME="$CACHE" sh "$SH" --plan 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"jarfile"* ]]; then ok "good pin: java runs the downloaded jar"
  else fail "good pin: java runs the downloaded jar (exit $rc): $out"; fi
  check "good pin: java is executable" test -x "$CACHE/polarinstall/$JRE_VERSION/$JRE_VERSION-jre/bin/java"
  check "good pin: marker holds the pinned hash" grep -qxF "$(awk '$1 == "linux-x64" { print $3 }' install/jre.txt)" "$CACHE/polarinstall/$JRE_VERSION/jre.sha256"
  check "good pin: no temporary files left" bash -c '! find "$1" -name "*.tmp*" | grep -q .' _ "$CACHE"
  # A second run reuses the cached JRE: with the network for Adoptium cut off (an unroutable
  # proxy), it still reaches java.
  out="$(https_proxy=http://127.0.0.1:9 HTTPS_PROXY=http://127.0.0.1:9 POLARINSTALL_BASE_URL="file://$ASSETS" XDG_CACHE_HOME="$CACHE" sh "$SH" --plan 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"jarfile"* ]]; then ok "good pin: second run reuses the cached JRE"
  else fail "good pin: second run reuses the cached JRE (exit $rc): $out"; fi

  # The cases below reuse that cached JRE, with Adoptium and the release hosts unreachable.
  OFFLINE=(env https_proxy=http://127.0.0.1:9 HTTPS_PROXY=http://127.0.0.1:9 XDG_CACHE_HOME="$CACHE")
  # POLARINSTALL_BASE_URL is the only source: a missing file there does not fall back.
  rm -f "$CACHE/polarinstall/polarinstall.jar"
  out="$("${OFFLINE[@]}" POLARINSTALL_BASE_URL="file://$TMP/nowhere" sh "$SH" --plan 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"could not download polarinstall.jar"* && "$out" != *github.com/fagerstromfilip* && "$out" != *get.polarsystems.net* ]]
  then ok "base URL override: no fallback"
  else fail "base URL override: no fallback (exit $rc): $out"; fi
  # A polarinstall.jar that does not match the baked-in hash is refused and not kept.
  OTHER="$TMP/other-assets"
  cp -r "$ASSETS" "$OTHER"
  printf 'tampered\n' > "$OTHER/polarinstall.jar"
  out="$("${OFFLINE[@]}" POLARINSTALL_BASE_URL="file://$OTHER" sh "$SH" --plan 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"checksum mismatch for polarinstall.jar"* && "$out" != *jarfile* ]]
  then ok "polarinstall.jar mismatch is refused"
  else fail "polarinstall.jar mismatch is refused (exit $rc): $out"; fi
  check "polarinstall.jar mismatch: no jar or temporary file kept" \
    bash -c '! find "$1/polarinstall" -maxdepth 1 -name "polarinstall.jar*" | grep -q .' _ "$CACHE"

  # Bad pin: a wrong linux-x64 hash must stop the script and leave nothing behind.
  BAD="$TMP/badpin"
  cp -r install "$BAD"
  awk '$1 == "linux-x64" { $3 = "0000000000000000000000000000000000000000000000000000000000000000" } { print }' install/jre.txt > "$BAD/jre.txt"
  bash "$BAD/render.sh" v9.8.7 "$ASSETS" "$TMP/out-badpin" >/dev/null
  CACHE="$TMP/cache-bad"
  expect "bad pin: checksum mismatch" "checksum mismatch" env POLARINSTALL_BASE_URL="file://$ASSETS" XDG_CACHE_HOME="$CACHE" sh "$TMP/out-badpin/install.sh" --plan
  check "bad pin: no JRE dir left" bash -c '! find "$1" -name "jdk-*" | grep -q .' _ "$CACHE"
  check "bad pin: no file left in the cache" bash -c '! find "$1" -type f | grep -q .' _ "$CACHE"
fi

if [[ $FAILS -ne 0 ]]; then echo "$FAILS failed"; exit 1; fi
echo "all passed"
