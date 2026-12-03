#!/usr/bin/env bash
# Every component carries the one version in /VERSION: x.y.z (stable), x.y.z-rc.N (staging), x.y.z-beta.N (nightly) or the
# rawhide date id YYYYMMDD-N. Static checks always; with a release directory (install/build-release.sh output) also
# the built artifacts, and with --tag the release tag; extra arguments are jars to check as well.
#   bash install/tests/versions-test.sh [--tag TAG] [release-dir [jar ...]]
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1
FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }

TAG=
if [[ ${1:-} == --tag ]]; then TAG="${2:-}"; shift 2; fi
REL="${1:-}"; [[ $# -eq 0 ]] || shift

V="$(tr -d '[:space:]' < VERSION)"
[[ $V =~ ^([0-9]+\.[0-9]+\.[0-9]+(-(rc|beta)\.[0-9]+)?|[0-9]{8}-[0-9]+)$ ]] && ok "VERSION is $V" || fail "VERSION '$V' is not x.y.z, x.y.z-rc.N, x.y.z-beta.N or YYYYMMDD-N"
[[ -z $TAG || $TAG == "v$V" ]] && { [[ -z $TAG ]] || ok "the tag is v$V"; } || fail "tag $TAG is not v$V"

lua="$(sed -n 's/^[[:space:]]*SCRIPT_VERSION[[:space:]]*=[[:space:]]*"\(.*\)",.*/\1/p' polarscript/script.lua | head -n1)"
[[ $lua == "$V" ]] && ok "PolarScript SCRIPT_VERSION is $V" || fail "PolarScript SCRIPT_VERSION is '$lua', not $V"

bi="$(sed -n 's/.*attr("Implementation-Version", "\([^"]*\)").*/\1/p' kt/polarbot/src/main/kotlin/net/polarsystems/polarbot/BuildInfo.kt)"
[[ $bi == "$V" ]] && ok "BuildInfo's default version is $V" || fail "BuildInfo's default version is '$bi', not $V"

for f in build.gradle.kts polarbridge/build.gradle.kts polarbridge/fabric/build.gradle.kts polarbridge/neoforge/build.gradle.kts; do
  grep -q 'VERSION").readText' "$f" && ok "$f reads VERSION" || fail "$f does not read VERSION"
done
# No other build file may set its own version.
others="$(git grep -nE '^\s*version\s*=\s*"[0-9]' -- '*.kts' ':!polarbridge/neoforge/build.gradle.kts' | grep -v 'ModDev\|26\.3' || true)"
[[ -z $others ]] && ok "no build file sets a version of its own" || fail "own versions: $others"

manifest_version() { python3 -I -c 'import sys,zipfile,re; m=zipfile.ZipFile(sys.argv[1]).read("META-INF/MANIFEST.MF").decode(); r=re.search(r"^Implementation-Version: (\S+)", m, re.M); print(r.group(1) if r else "")' "$1"; }
check_jar() { # path
  [[ -f $1 ]] || { fail "$1 is missing"; return; }
  got="$(manifest_version "$1")"
  [[ $got == "$V" ]] && ok "$(basename "$1") reports $got" || fail "$(basename "$1") reports '$got', not $V"
}
if [[ -n $REL ]]; then
  for j in polarbot polarmanager polarinstall; do check_jar "$REL/$j.jar"; done
  if [[ -f $REL/polarsystems-deploy.tar.gz ]]; then
    names="$(tar tzf "$REL/polarsystems-deploy.tar.gz" | grep '^polarbridge/PolarBridge-')"
    n=$(echo "$names" | grep -c "PolarBridge-[a-z]*-$V\.jar$" || true)
    [[ $n -eq 4 ]] && ok "the four PolarBridge jars are $V" || fail "PolarBridge jars in the tarball: $names"
  fi
  grep -q "^RELEASE='v$V'" "$REL/install.sh" && ok "install.sh is the release v$V" || fail "install.sh is not release v$V"
fi
for j in "$@"; do check_jar "$j"; done
echo; [[ $FAILS -eq 0 ]] && echo "versions: all passed" || echo "versions: $FAILS failure(s)"
exit $((FAILS > 0))
