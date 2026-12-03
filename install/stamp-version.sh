#!/usr/bin/env bash
# Sets the one version of every component (VERSION, PolarBot's BuildInfo default, PolarScript's SCRIPT_VERSION):
#   install/stamp-version.sh 0.8.0-rc.1        staging: the next release candidate
#   install/stamp-version.sh 0.9.0-beta.1      nightly: the release after that
#   install/stamp-version.sh 0.7.0             stable
#   install/stamp-version.sh rawhide [N]       rawhide: the date id YYYYMMDD-N (N: the build of the day, default 1)
# install/tests/versions-test.sh checks the result. Commit it, then tag v<version> and run install/build-release.sh.
set -euo pipefail
cd "$(dirname "$0")/.."
V="${1:-}"
if [[ $V == rawhide ]]; then V="$(date -u +%Y%m%d)-${2:-1}"; fi
[[ $V =~ ^([0-9]+\.[0-9]+\.[0-9]+(-(rc|beta)\.[0-9]+)?|[0-9]{8}-[0-9]+)$ ]] || { echo "usage: stamp-version.sh x.y.z | x.y.z-rc.N | x.y.z-beta.N | rawhide [N]" >&2; exit 1; }
echo "$V" > VERSION
sed -i -E "s/(attr\(\"Implementation-Version\", \")[^\"]*(\"\))/\1$V\2/" kt/polarbot/src/main/kotlin/net/polarsystems/polarbot/BuildInfo.kt
sed -i -E "s/^([[:space:]]*SCRIPT_VERSION[[:space:]]*=[[:space:]]*\")[^\"]*(\",)/\1$V\2/" polarscript/script.lua
bash install/tests/versions-test.sh >/dev/null || { bash install/tests/versions-test.sh | grep FAIL; exit 1; }
echo "version is now $V (VERSION, BuildInfo, SCRIPT_VERSION)"
