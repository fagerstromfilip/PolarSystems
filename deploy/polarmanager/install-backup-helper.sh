#!/usr/bin/env bash
# Install the root helper and units for PolarManager's backups (daily timer + `polarmanager backup now|list|restore`). Run ON THE
# SERVER from the repository checkout (deploy/polarmanager/install.sh runs it for you):  sudo ./deploy/polarmanager/install-backup-helper.sh
# The helper goes to /usr/local/lib/polarsystems/polar-backup (root-owned: PolarManager can never change what runs as root).
# Needs zstd (installed here when missing) and python3 (already needed by polar-game-rcon). Idempotent; never starts a backup.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
cd "$(dirname "$0")/../.."
if ! command -v zstd >/dev/null; then
  if command -v apt-get >/dev/null; then DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends zstd >/dev/null
  elif command -v dnf >/dev/null; then dnf install -y zstd >/dev/null; fi
  command -v zstd >/dev/null || { echo "zstd is missing: install it (apt/dnf install zstd) and run this again" >&2; exit 1; }
fi
install -d -m 0755 /usr/local/lib/polarsystems
install -m 0755 deploy/polarmanager/polar-backup /usr/local/lib/polarsystems/polar-backup
# Where archives go ([backup] dir in the config, set once): the disk with the most free space of the games' disk
# (/srv/polar-games/../polar-backups) and /var/backups. An existing choice is kept; old archives are moved by the helper.
CONF="${POLAR_BACKUP_CONF:-/etc/polarmanager/config.toml}"; GAMES="${POLAR_BACKUP_GAMES:-/srv/polar-games}"
if [[ -f $CONF ]] && ! awk -F= '/^\[/{s=$1} s=="[backup]" && $1 ~ /^[ \t]*dir[ \t]*$/ {f=1} END{exit !f}' "$CONF"; then
  free() { local d="$1"; while [[ ! -d $d ]]; do d="$(dirname "$d")"; done; df -B1 --output=avail "$d" | tail -1 | tr -d ' '; }
  dir=/var/backups/polarsystems
  [[ -d $GAMES ]] && (($(free "$(dirname "$GAMES")") > $(free /var/backups))) && dir="$(dirname "$GAMES")/polar-backups"
  tmp="$(mktemp)"
  if grep -q '^\[backup\]' "$CONF"; then awk -v d="$dir" '{print} /^\[backup\]/{print "dir = \"" d "\""}' "$CONF" >"$tmp"
  else { cat "$CONF"; printf '\n[backup]\ndir = "%s"\n' "$dir"; } >"$tmp"; fi
  cat "$tmp" >"$CONF"; rm -f "$tmp"   # (keeps the file's owner and mode)
  echo "   backups go to $dir ([backup] dir in $CONF)"
fi
for u in polar-backup.service polar-backup.timer polar-backup-request.service polar-backup-request.path; do
  install -m 0644 "deploy/polarmanager/$u" "/etc/systemd/system/$u"
done
if [[ -d /run/systemd/system ]]; then
  systemctl daemon-reload
  systemctl enable --now polar-backup.timer polar-backup-request.path >/dev/null
  echo "   daily backups on (polar-backup.timer)"
else
  echo "   systemd is not running here; skipped enabling the timer and path unit"
fi
