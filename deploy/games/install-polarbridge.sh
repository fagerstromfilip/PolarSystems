#!/usr/bin/env bash
# Install or update PolarBridge (bukkit jar: Paper/Spigot/Purpur/Folia) on a game server. Run ON THE SERVER from the deploy checkout:
#   sudo ./deploy/games/install-polarbridge.sh mc1 [JAR]
# Takes JAR (default ../PolarBridge-bukkit.jar, shipped next to src/ by deploy/deploy.sh, which builds it on the
# workstation: the server has a Java runtime but no compiler), checks it is a PolarBridge
# plugin jar, and copies it AS polargame into <WORKDIR>/plugins/ (WORKDIR from
# /etc/polar-games/<id>.env), replacing any older PolarBridge-bukkit-*.jar or PolarCraft-*.jar. The token is installed
# separately by deploy/polarmanager/install.sh. Restart the server afterwards:
#   sudo systemctl restart polar-game@<id>
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
cd "$(dirname "$0")/../.."
ID="${1:-}"
[[ "$ID" =~ ^[a-z0-9][a-z0-9_-]{0,31}$ ]] || { echo "usage: install-polarbridge.sh <id> [jar]" >&2; exit 1; }
JAR="${2:-../PolarBridge-bukkit.jar}"
# A directory (the release's polarbridge/) holds the jar as PolarBridge-bukkit-<version>.jar.
if [[ -d $JAR ]]; then
  jars=("$JAR"/PolarBridge-bukkit-*.jar)
  [[ ${#jars[@]} -eq 1 ]] || { echo "expected one PolarBridge-bukkit jar in $JAR" >&2; exit 1; }
  JAR="${jars[0]}"
fi
[[ -f "$JAR" && ! -L "$JAR" ]] || { echo "$JAR not found (deploy/deploy.sh ships it)" >&2; exit 1; }
# plugin.yml from the jar (unzip, or python3 where unzip is not installed).
plugin_yml() {
  if command -v unzip >/dev/null; then
    unzip -p "$JAR" plugin.yml
  else
    python3 -I -c 'import sys, zipfile; sys.stdout.write(zipfile.ZipFile(sys.argv[1]).read("plugin.yml").decode())' "$JAR"
  fi
}
YML="$(plugin_yml 2>/dev/null)" || { echo "cannot read plugin.yml from $JAR (install unzip)" >&2; exit 1; }
grep -qx 'name: PolarBridge' <<<"$YML" || { echo "$JAR is not a PolarBridge plugin jar (the bukkit one)" >&2; exit 1; }
VERSION="$(sed -n "s/^version: '\(.*\)'$/\1/p" <<<"$YML")"
[[ "$VERSION" =~ ^[0-9A-Za-z.+-]{1,32}$ ]] || { echo "unexpected plugin version in $JAR" >&2; exit 1; }

ENV_FILE="/etc/polar-games/$ID.env"
BASE="/srv/polar-games/$ID"
[[ -f "$ENV_FILE" ]] || { echo "$ENV_FILE not found" >&2; exit 1; }
WORKDIR="$(grep -E '^[[:space:]]*WORKDIR=' "$ENV_FILE" | tail -n 1 | cut -d= -f2- | tr -d '"')"
WORKDIR="$(realpath -m -- "${WORKDIR:-$BASE}")"
[[ "$WORKDIR" == "$BASE" || "$WORKDIR" == "$BASE/"* ]] || { echo "WORKDIR must be inside $BASE" >&2; exit 1; }

echo "== PolarBridge $VERSION -> $WORKDIR/plugins"
# Read by polargame through stdin; everything in the plugins folder is written as polargame.
runuser -u polargame -- bash -c '
  set -euo pipefail
  umask 027
  dir="$1/plugins"; dest="$dir/PolarBridge-bukkit-$2.jar"
  mkdir -p -- "$dir"
  [[ -d "$dir" && ! -L "$dir" ]] || { echo "$dir is not a plain directory" >&2; exit 1; }
  tmp="$(mktemp -- "$dir/.PolarBridge.XXXXXX")"
  cat >"$tmp"
  for old in "$dir"/PolarCraft-*.jar "$dir"/PolarBridge-bukkit-*.jar; do
    [[ -e "$old" && "$old" != "$dest" ]] && rm -f -- "$old"
  done
  mv -fT -- "$tmp" "$dest"
  echo "   $dest"
' polarbridge-install "$WORKDIR" "$VERSION" <"$JAR"
# A second server on this machine (an instance) is its own client in PolarManager: its config.yml names it. It goes
# next to the token the manager delivers (plugins/PolarBridge/).
if [[ "$ID" != mc1 ]]; then
  runuser -u polargame -- bash -c '
    set -euo pipefail
    umask 027
    d="$1/plugins/PolarBridge"; [[ -e "$d/config.yml" ]] && exit 0
    mkdir -p -- "$d"
    printf "%s\n" "manager:" "  client: \"$2\"" >"$d/config.yml"
    echo "   $d/config.yml (manager.client: $2)"
  ' polarbridge-config "$WORKDIR" "$ID"
fi
TOKEN="$WORKDIR/plugins/PolarBridge/polarmanager.token"
# An older PolarCraft install keeps its token in plugins/PolarCraft/; PolarBridge moves that folder on first start.
OLD_TOKEN="$WORKDIR/plugins/PolarCraft/polarmanager.token"
if [[ -f "$TOKEN" || -f "$OLD_TOKEN" ]]; then
  echo "   token present: $([[ -f "$TOKEN" ]] && echo "$TOKEN" || echo "$OLD_TOKEN")"
else
  echo "   no token yet: run sudo ./deploy/polarmanager/install.sh (or --rotate $ID if $ID already has one)"
fi
echo "== Restart the server to load it: sudo systemctl restart polar-game@$ID"
