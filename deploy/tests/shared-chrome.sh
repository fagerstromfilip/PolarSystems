#!/usr/bin/env bash
# Every generated page must carry the shared design: the stylesheet, the theme links and the
# source-code footer link. Run after building the www, docs, get and errors sites into build/sites:
#   bash deploy/tests/shared-chrome.sh [build/sites]
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1
DIR="${1:-build/sites}"
BAD=0 N=0
while IFS= read -r f; do
  N=$((N + 1))
  for part in '<link href="/static/polar.css" rel="stylesheet">' '/theme?set=light&amp;next=' '/theme?set=dark&amp;next=' '/theme?set=system&amp;next=' '>Source code<' '>Privacy<' '>Terms<' '>Cookies<'; do
    grep -qF -- "$part" "$f" ||{ echo "FAIL $f lacks: $part"; BAD=$((BAD + 1)); }
  done
done < <(find "$DIR"/www "$DIR"/docs "$DIR"/get -name '*.html' | sort)
# nginx error pages: stylesheet from the same alias (served even when polarweb is down), theme links, footer.
for code in 403 404 429 500 502 503 504; do
  f="$DIR/errors/$code.html"; N=$((N + 1))
  for part in '<link href="/_errors/polar.css" rel="stylesheet">' '/theme?set=light&amp;next=' '/theme?set=dark&amp;next=' '/theme?set=system&amp;next=' '>Source code<' '>Privacy<' '>Terms<' '>Cookies<'; do
    grep -qF -- "$part" "$f" 2>/dev/null || { echo "FAIL $f lacks: $part"; BAD=$((BAD + 1)); }
  done
done
[[ -s "$DIR/errors/polar.css" ]] || { echo "FAIL $DIR/errors/polar.css is missing"; BAD=$((BAD + 1)); }
[[ $N -gt 0 ]] || { echo "FAIL no .html files under $DIR (build the sites first)"; exit 1; }
[[ $BAD -eq 0 ]] && echo "ok   $N pages carry the shared chrome" || exit 1
