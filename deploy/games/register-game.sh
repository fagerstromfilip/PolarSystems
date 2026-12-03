#!/usr/bin/env bash
# Register a game server with the installed PolarManager: appends its [[clients]] and [[games]]
# entries to /etc/polarmanager/config.toml (only when that client is not there yet), then reruns
# deploy/polarmanager/install.sh, which creates the client's token, hands it to the game
# (PolarBridge: plugins/PolarBridge/polarmanager.token, PolarScript: /srv/polar-games/stormworks/
# polarmanager.token) and restarts PolarManager. Run after the game's own install script, from
# the repository checkout / PolarInstall stage (needs ./polarmanager.jar there, like install.sh):
#   sudo ./deploy/games/register-game.sh minecraft [--id ID] [--port N]|stormworks
#   sudo ./deploy/games/register-game.sh bot NAME      a bot instance (polarbot-staging, ...): its [[clients]] entry
# Only tokens are created and delivered (polarmanager/install.sh --tokens-only): the manager's jar and unit stay.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
cd "$(dirname "$0")/../.."
CONFIG=/etc/polarmanager/config.toml
[[ -f "$CONFIG" ]] || { echo "$CONFIG not found: install PolarManager first" >&2; exit 1; }

KIND="${1:-}"
[[ -z "$KIND" ]] || shift
ID=mc1
PORT=
BOTNAME=
while [[ $# -gt 0 ]]; do
  case "$1" in
    --id) ID="${2:?}"; shift 2 ;;
    --port) PORT="${2:?}"; shift 2 ;;
    *) if [[ $KIND == bot && -z $BOTNAME ]]; then BOTNAME="$1"; shift; else echo "unknown argument: $1" >&2; exit 1; fi ;;
  esac
done
# The game port of the health check: the server's own, unless given.
[[ -n "$PORT" ]] || PORT="$(sed -n 's/^server-port=\([0-9]*\)$/\1/p' "/srv/polar-games/$ID/server.properties" 2>/dev/null | head -n1 || true)"
[[ -n "$PORT" ]] || PORT=25565
[[ "$ID" =~ ^[a-z0-9][a-z0-9_-]{0,31}$ && "$ID" != *_* && "$PORT" =~ ^[0-9]{2,5}$ ]] || { echo "bad --id or --port" >&2; exit 1; }
CRED="client_${ID//-/_}"
case "$KIND" in
  bot)
    [[ "$BOTNAME" =~ ^polarbot(-[a-z0-9]+)?$ ]] || { echo "usage: register-game.sh bot polarbot[-NAME]" >&2; exit 1; }
    NAME="$BOTNAME"
    TOKEN="/etc/$NAME/polarmanager_token.cred"
    SNIPPET="
[[clients]]
name = \"$NAME\"
kind = \"bot\"
capabilities = [\"chat\", \"moderate\", \"link_confirm\", \"ranks\", \"server_control\", \"console\"]
token_credential = \"client_${NAME//-/_}\"
" ;;
  minecraft)
    NAME="$ID"
    TOKEN="/srv/polar-games/$ID/plugins/PolarBridge/polarmanager.token"
    SNIPPET="
[[clients]]
name = \"$NAME\"
kind = \"polarcraft\"
game = \"$ID\"
capabilities = [\"chat\", \"presence\", \"moderate\", \"link_request\", \"server_status\", \"console_host\"]
token_credential = \"$CRED\"

[[games]]
id = \"$ID\"
kind = \"minecraft\"
auto_restart = true
[games.health]
kind = \"tcp\"
port = $PORT
interval_secs = 30
failures_before_restart = 3
startup_grace_secs = 300
[games.restart_limit]
max = 3
window_secs = 3600
" ;;
  stormworks)
    NAME=stormworks
    TOKEN=/srv/polar-games/stormworks/polarmanager.token
    SNIPPET='
[[clients]]
name = "stormworks"
kind = "polarscript"
game = "stormworks"
capabilities = ["chat", "presence", "moderate", "link_request", "server_status", "console_host"]
token_credential = "client_stormworks"
rate_per_sec = 5
rate_burst = 40

[[games]]
id = "stormworks"
kind = "stormworks"
auto_restart = true
admin_ranks = ["admin"]
[games.health]
kind = "heartbeat"
max_silence_secs = 180
startup_grace_secs = 600
' ;;
  *) echo "usage: register-game.sh minecraft [--id ID] [--port N] | stormworks | bot NAME" >&2; exit 1 ;;
esac

# A client already in the config whose token went to the hand-off folder (the game folder did not
# exist then) gets a fresh token delivered now.
ROTATE=()
[[ -f "$TOKEN" ]] || ROTATE=(--rotate "$NAME")
BACKUP="$CONFIG.before-$NAME"
if grep -qE "^name[[:space:]]*=[[:space:]]*\"$NAME\"" "$CONFIG"; then
  echo "== $NAME is already in $CONFIG"
  BACKUP=""
else
  echo "== Adding $NAME to $CONFIG"
  cp -p "$CONFIG" "$BACKUP"
  printf '%s' "$SNIPPET" >>"$CONFIG"
fi
if ! bash deploy/polarmanager/install.sh --tokens-only "${ROTATE[@]}"; then
  [[ -z "$BACKUP" ]] || { mv -f "$BACKUP" "$CONFIG"; echo "install failed: $CONFIG restored" >&2; }
  exit 1
fi
[[ -z "$BACKUP" ]] || rm -f "$BACKUP"
