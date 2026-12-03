#!/usr/bin/env bash
# Keeps /var/lib/polarinstall/installed: the components PolarInstall itself installed (one id per line).
# Uninstall removes only what is listed here, so hand-deployed components are never touched.
#   sudo ./deploy/linux/record.sh add|remove ID...
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
op="${1:?add|remove}"; shift
[[ $op == add || $op == remove ]] || { echo "usage: record.sh add|remove ID..." >&2; exit 1; }
for id in "$@"; do [[ $id =~ ^[a-z0-9]+(@[a-z0-9]+)?$ ]] || { echo "bad id: $id" >&2; exit 1; }; done
F=/var/lib/polarinstall/installed
install -d -m 0755 /var/lib/polarinstall
touch "$F"
tmp="$(mktemp /var/lib/polarinstall/.installed.XXXXXX)"
if [[ $op == add ]]; then { cat "$F"; printf '%s\n' "$@"; } | sort -u > "$tmp"
else grep -vxF -f <(printf '%s\n' "$@") "$F" > "$tmp" || true; fi
chmod 0644 "$tmp"; mv -f "$tmp" "$F"
[[ -s $F ]] || rm -f "$F"
