#!/usr/bin/env bash
# Fills the bootstrap templates (install.sh.in, install.ps1.in) for one release.
#   bash install/render.sh <tag> <assets-dir> <out-dir>
# Reads the pinned JRE from jre.txt (next to this script) and the release's checksums from
# <assets-dir>/SHA256SUMS, which must list polarinstall.jar, polarbot.jar, polarmanager.jar and
# polarsystems-deploy.tar.gz. Writes <out-dir>/install.sh (LF) and <out-dir>/install.ps1 (CRLF,
# for Windows PowerShell 5.1). Fails if any @PLACEHOLDER@ is left in either output.
set -euo pipefail

die() { echo "render.sh: $*" >&2; exit 1; }

[[ $# -eq 3 ]] || die "usage: render.sh <tag> <assets-dir> <out-dir>"
TAG="$1" ASSETS="$2" OUT="$3"
HERE="$(cd "$(dirname "$0")" && pwd)"
SUMS="$ASSETS/SHA256SUMS"
# Where the release files and the channel scripts are published (POLARINSTALL_SITE, e.g. a test site).
SITE="${POLARINSTALL_SITE:-https://get.polarsystems.net}"
[[ $SITE =~ ^https://[A-Za-z0-9.-]+$ || $SITE =~ ^http://(localhost|127\.0\.0\.1)(:[0-9]+)?$ ]] || die "bad POLARINSTALL_SITE: $SITE"

# Every value below ends up in a sed replacement with '|' as delimiter and inside single
# quotes in the scripts, so each is checked against a strict pattern first.
[[ $TAG =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || die "bad release tag: $TAG"
[[ -f $SUMS ]] || die "no SHA256SUMS in $ASSETS"

n=0
pi_sha=""
while IFS= read -r line || [[ -n $line ]]; do
  n=$((n + 1))
  [[ $line =~ ^([0-9a-f]{64})\ [\ *]([A-Za-z0-9_-][A-Za-z0-9._-]*)$ ]] \
    || die "malformed line $n in $SUMS: $line"
  case "${BASH_REMATCH[2]}" in
    polarinstall.jar | polarbot.jar | polarmanager.jar | polarsystems-deploy.tar.gz) ;;
    *) die "unexpected name on line $n in $SUMS: ${BASH_REMATCH[2]}" ;;
  esac
  if [[ ${BASH_REMATCH[2]} == polarinstall.jar ]]; then pi_sha="${BASH_REMATCH[1]}"; fi
done < "$SUMS"
for name in polarinstall.jar polarbot.jar polarmanager.jar polarsystems-deploy.tar.gz; do
  grep -qE "^[0-9a-f]{64} [ *]${name//./\\.}\$" "$SUMS" || die "$name is not listed in $SUMS"
done

# sed script: one substitution per jre.txt value.
script=""
jre_version=""
platforms=0
while read -r key a b; do
  [[ -z $key ]] && continue
  if [[ $key == version ]]; then
    [[ $a =~ ^jdk-[0-9][0-9.]*\+[0-9]+$ ]] || die "bad JRE version in jre.txt: $a"
    jre_version="$a"
    continue
  fi
  [[ $key =~ ^(linux|mac|windows)-(x64|aarch64)$ ]] || die "unknown platform in jre.txt: $key"
  [[ $a =~ ^[A-Za-z0-9._-]+$ ]] || die "bad JRE file name in jre.txt: $a"
  [[ $b =~ ^[0-9a-f]{64}$ ]] || die "bad SHA-256 for $key in jre.txt: $b"
  p="${key^^}"
  p="${p//-/_}"
  script+="s|@JRE_${p}_FILE@|$a|g;s|@JRE_${p}_SHA256@|$b|g;"
  platforms=$((platforms + 1))
done < "$HERE/jre.txt"
[[ -n $jre_version ]] || die "no version line in jre.txt"
[[ $platforms -eq 5 ]] || die "jre.txt must list 5 platforms, found $platforms"
script+="s|@SITE@|$SITE|g;s|@VERSION@|$TAG|g;s|@JRE_VERSION@|$jre_version|g;s|@POLARINSTALL_SHA256@|$pi_sha|g"

# Both outputs are written to temporary files and renamed into place only when both are good.
# @SUMS@ stands alone on a line in both templates and is replaced by the file's lines (with a
# final newline added if the file lacks one).
mkdir -p "$OUT"
sums_lf="$(mktemp)"
tmp_sh="$(mktemp "$OUT/.install.sh.XXXXXX")"
tmp_ps="$(mktemp "$OUT/.install.ps1.XXXXXX")"
trap 'rm -f "$sums_lf" "$tmp_sh" "$tmp_ps" "$tmp_ps.crlf"' EXIT
awk 1 "$SUMS" > "$sums_lf"
render() { # template output
  tr -d '\r' < "$1" | sed -e "$script" -e "/^@SUMS@\$/{r $sums_lf" -e "d;}" > "$2"
  if grep -n '@[A-Z][A-Z0-9_]*@' "$2" >&2; then die "placeholder left in $(basename "$1") (see above)"; fi
}

render "$HERE/install.sh.in" "$tmp_sh"
chmod 755 "$tmp_sh"
render "$HERE/install.ps1.in" "$tmp_ps"
awk '{ printf "%s\r\n", $0 }' "$tmp_ps" > "$tmp_ps.crlf"
mv "$tmp_ps.crlf" "$tmp_ps"
chmod 644 "$tmp_ps"
mv "$tmp_sh" "$OUT/install.sh"
mv "$tmp_ps" "$OUT/install.ps1"
echo "wrote $OUT/install.sh and $OUT/install.ps1 for $TAG (JRE $jre_version)"
