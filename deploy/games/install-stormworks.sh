#!/usr/bin/env bash
# Set up a Stormworks dedicated server as polar-game@stormworks.service (Wine) with the PolarScript
# addon, and register it with PolarManager. Run ON THE SERVER from the repository checkout /
# PolarInstall stage, after PolarManager is installed:
#   sudo ./deploy/games/install-stormworks.sh [--server-dir DIR]
#   --server-dir DIR  copy the server files (server64.exe and friends, from Steam's "Stormworks
#                     Dedicated Server") from DIR to /srv/polar-games/stormworks/server
# The server files cannot be downloaded here (Steam's licence terms); without --server-dir
# everything else is set up and the missing step is printed. Idempotent; never starts the server.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
cd "$(dirname "$0")/../.."
SERVER_DIR=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --server-dir) SERVER_DIR="${2:?}"; shift 2 ;;
    -h | --help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 1 ;;
  esac
done
[[ -z "$SERVER_DIR" || -f "$SERVER_DIR/server64.exe" ]] || { echo "$SERVER_DIR/server64.exe not found" >&2; exit 1; }

ID=stormworks
BASE=/srv/polar-games/$ID
ENV_FILE=/etc/polar-games/$ID.env
ADDON="$BASE/wineprefix/drive_c/users/polargame/AppData/Roaming/Stormworks/data/missions/PolarScript"

echo "== Wine"
if ! command -v wine >/dev/null && ! command -v wine64 >/dev/null; then
  if command -v apt-get >/dev/null; then DEBIAN_FRONTEND=noninteractive apt-get install -y wine
  elif command -v dnf >/dev/null; then dnf install -y wine
  else echo "install Wine yourself, then rerun" >&2; exit 1; fi
else
  echo "   already installed"
fi

bash deploy/games/install-units.sh
echo "== $ENV_FILE"
if [[ -e "$ENV_FILE" ]]; then
  echo "   exists, leaving it"
else
  install -m 0644 deploy/games/stormworks.env.example "$ENV_FILE"
  echo "   written from stormworks.env.example (START=wine server64.exe)"
fi
polar-game-apply "$ID"

echo "== Server files"
if [[ -n "$SERVER_DIR" ]]; then
  # Extracted as polargame: root never writes inside a polargame-owned directory.
  tar -C "$SERVER_DIR" -cf - . | runuser -u polargame -- tar -C "$BASE/server" -xf -
  echo "   copied $SERVER_DIR"
elif [[ -f "$BASE/server/server64.exe" ]]; then
  echo "   present"
else
  echo "   MISSING: get \"Stormworks Dedicated Server\" from Steam (steamcmd, Windows files) and rerun with --server-dir, or copy it to $BASE/server (docs/games.md, section 3)"
fi

echo "== PolarScript -> $ADDON"
runuser -u polargame -- bash -c 'umask 027; mkdir -p -- "$1"' _ "$ADDON"
for f in script.lua playlist.xml; do
  if runuser -u polargame -- test -e "$ADDON/$f"; then
    echo "   $f exists, kept (your CONFIG edits stay; compare with polarscript/$f to update)"
  else
    runuser -u polargame -- bash -c 'umask 027; cat >"$1"' _ "$ADDON/$f" <"polarscript/$f"
  fi
done
echo "   The addon's vehicle files (vehicle_*.xml, not in the repository) must be added to that folder by hand, and the playlist"
echo "   listed in server_config.xml; see polarscript/README.md."

bash deploy/games/register-game.sh stormworks
echo "== PolarScript token -> CONFIG.HTTP_TOKEN"
TOKEN="$(runuser -u polargame -- cat "$BASE/polarmanager.token")"
[[ "$TOKEN" =~ ^[0-9a-f]{64}$ ]] || { echo "bad or missing token in $BASE/polarmanager.token" >&2; exit 1; }
# The sed script goes through stdin so the token is never on a command line.
printf '%s\n' "s/^(\\s*HTTP_TOKEN\\s*=\\s*)\"[^\"]*\"/\\1\"$TOKEN\"/" 's/^(\s*HTTP_ENABLED\s*=\s*)false/\1true/' |
  runuser -u polargame -- sed -i -E -f /dev/stdin "$ADDON/script.lua"
runuser -u polargame -- grep -qE 'HTTP_TOKEN[[:space:]]*=[[:space:]]*"[0-9a-f]{64}"' "$ADDON/script.lua" \
  || { echo "could not set HTTP_TOKEN in $ADDON/script.lua: set it by hand (docs/games.md, section 4.4)" >&2; exit 1; }
echo "== Done. Start it when the server files are in place: sudo systemctl enable --now polar-game@$ID"
