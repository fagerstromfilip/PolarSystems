#!/usr/bin/env bash
# Install or update the shared parts of the Polar game servers. Run ON THE SERVER from the
# repository checkout (install-paper.sh runs it for you):
#   sudo ./deploy/games/install-units.sh
# Idempotent. It
#   - creates the system user/group polargame (no login, home /srv/polar-games),
#   - creates /srv/polar-games (root:polargame 0750), /etc/polar-games (0755) and
#     /etc/polar-games/secrets (root-only 0700, RCON passwords),
#   - installs polar-game-run/-stop and wine.conf to /usr/local/lib/polar-games,
#     polar-game-apply and polar-game-rcon to /usr/local/sbin and the polar-game@.service
#     template,
#   - reloads systemd. It never starts, stops or enables a game server.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
SRC="$(cd "$(dirname "$0")" && pwd)"

echo "== User polargame"
if ! getent group polargame >/dev/null; then
  groupadd --system polargame
fi
if ! id polargame >/dev/null 2>&1; then
  useradd --system --gid polargame --home-dir /srv/polar-games --no-create-home \
    --shell /usr/sbin/nologin --comment "Polar game servers" polargame
  echo "   created system user polargame"
else
  echo "   polargame exists"
fi

echo "== Directories"
install -d -m 0755 /srv
install -d -m 0750 -o root -g polargame /srv/polar-games
install -d -m 0755 /etc/polar-games
install -d -m 0700 /etc/polar-games/secrets

echo "== Helpers -> /usr/local/lib/polar-games, /usr/local/sbin"
install -d -m 0755 /usr/local/lib/polar-games
install -m 0755 "$SRC/polar-game-run" /usr/local/lib/polar-games/polar-game-run
install -m 0755 "$SRC/polar-game-stop" /usr/local/lib/polar-games/polar-game-stop
install -m 0644 "$SRC/wine.conf" /usr/local/lib/polar-games/wine.conf
install -m 0755 "$SRC/polar-game-apply" /usr/local/sbin/polar-game-apply
install -m 0755 "$SRC/polar-game-rcon" /usr/local/sbin/polar-game-rcon

echo "== systemd template polar-game@.service"
install -m 0644 "$SRC/polar-game@.service" /etc/systemd/system/polar-game@.service
if [[ -d /run/systemd/system ]]; then
  systemctl daemon-reload
else
  echo "   systemd is not running here; skipped daemon-reload"
fi
