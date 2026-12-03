#!/usr/bin/env bash
# The release tag a channel's VERSION file may name (install.sh and install.ps1 must agree):
# x.y.z[-suffix] (stable, rc, beta) or vYYYYMMDD-N (rawhide); nothing looser.
#   bash install/tests/channel-tag-test.sh
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1
FAILS=0
SH="$(grep -m1 -o "grep -Eq '\^v[^']*'" install/install.sh.in | sed "s/grep -Eq '//;s/'$//")"
PS="$(grep -m1 -o "\$tag -notmatch '[^']*'" install/install.ps1.in | sed "s/.*-notmatch '//;s/'$//")"
[[ -n $SH && $SH == "$PS" ]] && echo "ok   install.sh and install.ps1 use the same pattern" || { echo "FAIL patterns differ or not found: [$SH] [$PS]"; FAILS=$((FAILS + 1)); }
for t in v0.7.1 v0.8.0-rc.2 v0.9.0-beta.3 v0.0.1-e2e v20261119-1 v20261119-15; do
  printf '%s\n' "$t" | grep -Eq "$SH" && echo "ok   accepts $t" || { echo "FAIL accepts $t"; FAILS=$((FAILS + 1)); }
done
for t in v20261119 v2026111-5 v202611199-5 v20261119-x v20261119-1x v1.2 0.7.1 'v20261119-1;id' v20261119-1.2 v-1; do
  printf '%s\n' "$t" | grep -Eq "$SH" && { echo "FAIL rejects $t"; FAILS=$((FAILS + 1)); } || echo "ok   rejects $t"
done
# The channel recorded when none is given must follow the tag (a direct run of a rawhide/nightly script).
SHC="$(grep -m1 -o 'case "\${RELEASE#v}" in .* esac' install/install.sh.in)"
for pair in v20261121-3:rawhide 0.9.0-beta.2:nightly v0.8.0-rc.3:staging v0.7.2:stable; do
  got="$(RELEASE=${pair%%:*}; eval "$SHC"; echo "$pi_channel")"
  [[ $got == "${pair##*:}" ]] && echo "ok   ${pair%%:*} records ${pair##*:}" || { echo "FAIL ${pair%%:*} records '$got'"; FAILS=$((FAILS + 1)); }
done
exit $((FAILS > 0))
