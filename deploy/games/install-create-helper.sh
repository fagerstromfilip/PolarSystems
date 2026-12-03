#!/usr/bin/env bash
# Install the root helper behind `polarmanager server create` and Discord's /server create. Run ON THE SERVER from the
# repository checkout (deploy/polarmanager/install.sh runs it for you):
#   sudo ./deploy/games/install-create-helper.sh [PolarBridge-bukkit.jar | its folder]
# Copies deploy/games, deploy/polarmanager and deploy/linux to /usr/local/lib/polarsystems/checkout/deploy (root-owned:
# what the helper runs can never be changed by PolarManager), the helper to /usr/local/lib/polarsystems/polar-game-create,
# the PolarBridge jar every new server gets (./polarbridge/ of the PolarInstall stage, or ../PolarBridge-bukkit.jar), and the systemd path
# unit that starts the helper when a request arrives. Idempotent; never starts or creates a server.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
cd "$(dirname "$0")/../.."
LIB=/usr/local/lib/polarsystems
DEST="$LIB/checkout"

echo "== Helper -> $LIB"
install -d -m 0755 "$LIB"
rm -rf "$DEST/deploy.new"
install -d -m 0755 "$DEST/deploy.new"
cp -a deploy/games deploy/polarmanager deploy/linux "$DEST/deploy.new/"
chown -R root:root "$DEST/deploy.new"
rm -rf "$DEST/deploy"
mv "$DEST/deploy.new" "$DEST/deploy"
install -m 0755 deploy/games/polar-game-create "$LIB/polar-game-create"

echo "== PolarBridge jar for new servers"
# The argument, else the stage folder PolarInstall unpacks (./polarbridge/), else the deploy.sh layout (../PolarBridge-bukkit.jar).
SRC="${1:-}"
[[ -n $SRC ]] || { [[ -d polarbridge ]] && SRC=polarbridge || SRC=../PolarBridge-bukkit.jar; }
if [[ -d $SRC ]]; then jars=("$SRC"/PolarBridge-bukkit-*.jar); SRC="${jars[0]:-}"; fi
if [[ -f $SRC && ! -L $SRC ]]; then
  install -m 0644 "$SRC" "$DEST/PolarBridge-bukkit.jar"
  echo "   $DEST/PolarBridge-bukkit.jar"
elif [[ -f $DEST/PolarBridge-bukkit.jar ]]; then
  echo "   keeping $DEST/PolarBridge-bukkit.jar"
else
  echo "   WARNING: no PolarBridge jar (pass it as an argument); creating servers is refused until there is one" >&2
fi

echo "== Spool folder and systemd units"
# The spool folder /var/lib/polarmanager/create is made by systemd (StateDirectory= in polarmanager.service): this script
# never chowns anything inside a folder polarmanager owns (a symlink planted there would turn that into root access).
install -m 0644 deploy/games/polar-game-create.service /etc/systemd/system/polar-game-create.service
install -m 0644 deploy/games/polar-game-create.path /etc/systemd/system/polar-game-create.path
if [[ -d /run/systemd/system ]]; then
  systemctl daemon-reload
  systemctl enable polar-game-create.path >/dev/null; systemctl restart polar-game-create.path   # restart: an upgrade changes what it watches
  echo "   polar-game-create.path is watching /var/lib/polarmanager/create"
else
  echo "   systemd is not running here; skipped enabling the path unit"
fi
