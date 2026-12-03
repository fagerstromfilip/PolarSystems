#!/usr/bin/env bash
# Adds PolarBridge to a Minecraft server or proxy that is already there (not one PolarInstall made): finds out which
# platform it is (rules: polarbridge/PLATFORMS.md, first match wins), checks the Minecraft version, and copies the
# matching jar into plugins/ or mods/ as the owner of the server folder. Changes nothing else: no config, no token,
# no restart; it says what to do next.
#   sudo ./deploy/games/install-polarbridge-existing.sh [--detect] DIR [JARDIR]
# --detect only prints "platform version" and exits. JARDIR defaults to polarbridge/ in the release.
set -euo pipefail

DETECT=
if [[ ${1:-} == --detect ]]; then DETECT=1; shift; fi
DIR="${1:-}"
[[ -n $DIR && -d $DIR && ! -L ${DIR%/} ]] || { echo "usage: install-polarbridge-existing.sh [--detect] DIR [JARDIR] (DIR must be a server folder)" >&2; exit 1; }
DIR="$(realpath -- "$DIR")"
[[ -z ${2:-} ]] || JARDIR="$(realpath -- "$2")"
cd "$(dirname "$0")/../.."
JARDIR="${JARDIR:-polarbridge}"
[[ $DETECT || $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }

has() { [[ -e $DIR/$1 ]]; }
rootjars() { find "$DIR" -maxdepth 1 -name '*.jar' 2>/dev/null || true; }
grepf() { local f; for f in "${@:2}"; do [[ -f $DIR/$f ]] && grep -qi -- "$1" "$DIR/$f" && return 0; done; return 1; }

PLATFORM=
if has velocity.toml; then PLATFORM=velocity
elif ! has server.properties && grepf '^listeners:' config.yml; then echo "$DIR is a BungeeCord/Waterfall proxy: not supported by PolarBridge" >&2; exit 1
elif has libraries/net/neoforged || grepf neoforge unix_args.txt run.sh; then PLATFORM=neoforge
elif has libraries/net/minecraftforge; then echo "$DIR is a Forge server: not supported by PolarBridge" >&2; exit 1
elif has fabric-server-launch.jar || has .fabric || has fabric-server-launcher.properties; then PLATFORM=fabric
elif grep -qi '/folia[^/]*$' <<<"$(rootjars)" || grepf folia version_history.json; then PLATFORM=bukkit; NAME=Folia
elif has purpur.yml; then PLATFORM=bukkit; NAME=Purpur
elif has config/paper-global.yml; then PLATFORM=bukkit; NAME=Paper
elif has server.properties && { has spigot.yml || has bukkit.yml; }; then PLATFORM=bukkit; NAME=Spigot
else echo "$DIR does not look like a Minecraft server or proxy folder I know (Paper, Purpur, Spigot, Folia, Fabric, NeoForge, Velocity)" >&2; exit 1
fi
case $PLATFORM in bukkit) NAME="${NAME:-Bukkit}" ;; *) NAME="$PLATFORM" ;; esac

# Minecraft version: version_history.json, else version.json inside a server jar, else the NeoForge library folder.
VERSION=
if [[ -f $DIR/version_history.json ]]; then
  VERSION="$(sed -n 's/.*"currentVersion"[[:space:]]*:[[:space:]]*"[^"]*MC:[[:space:]]*\([0-9][0-9.]*\)).*/\1/p' "$DIR/version_history.json" | head -n1)"
  [[ -n $VERSION ]] || VERSION="$(sed -n 's/.*"currentVersion"[[:space:]]*:[[:space:]]*"\([0-9][0-9.]*\).*/\1/p' "$DIR/version_history.json" | head -n1)"
fi
if [[ -z $VERSION ]] && command -v unzip >/dev/null; then
  while IFS= read -r j; do
    VERSION="$(unzip -p "$j" version.json 2>/dev/null | sed -n 's/.*"id"[[:space:]]*:[[:space:]]*"\([0-9][0-9.]*\)".*/\1/p' | head -n1 || true)"
    [[ -n $VERSION ]] && break
  done < <(rootjars)
fi
if [[ -z $VERSION && $PLATFORM == neoforge ]]; then
  VERSION="$(ls -1 "$DIR/libraries/net/neoforged/neoforge" 2>/dev/null | head -n1 | sed -n 's/^\([0-9][0-9]*\.[0-9][0-9]*\).*/\1/p' || true)"
fi
echo "$NAME ($PLATFORM) ${VERSION:-unknown}"
[[ -z $DETECT ]] || exit 0

MAJOR="${VERSION%%.*}"
if [[ -n $MAJOR && $MAJOR -lt 26 ]] 2>/dev/null; then
  echo "Minecraft $VERSION is older than 26.x: these PolarBridge jars do not support it" >&2
  exit 1
fi
[[ -n $VERSION || $PLATFORM == velocity ]] || echo "   warning: could not read the Minecraft version; PolarBridge needs 26.x (Java 25)" >&2

jars=("$JARDIR"/PolarBridge-"$PLATFORM"-*.jar)
[[ ${#jars[@]} -eq 1 && -f ${jars[0]} && ! -L ${jars[0]} ]] || { echo "no PolarBridge-$PLATFORM jar in $JARDIR" >&2; exit 1; }
JAR="${jars[0]}"
case $PLATFORM in bukkit | velocity) SUB=plugins; DATA="plugins/$([[ $PLATFORM == velocity ]] && echo polarbridge || echo PolarBridge)" ;; *) SUB=mods; DATA=config/polarbridge ;; esac
if [[ $PLATFORM == fabric ]] && ! compgen -G "$DIR/mods/fabric-api*.jar" >/dev/null; then
  echo "   warning: no Fabric API in $DIR/mods; PolarBridge needs it" >&2
fi

OWNER="$(stat -c %U -- "$DIR")"
[[ $OWNER != UNKNOWN ]] || { echo "the owner of $DIR has no user name; cannot write as that user" >&2; exit 1; }
[[ $OWNER != root ]] || echo "   note: $DIR is owned by root; the jar is written as root"
echo "== PolarBridge ($PLATFORM) -> $DIR/$SUB"
DEST="$(basename "$JAR")"
write() { # runs as the server's owner: only that user writes inside its folder
  set -euo pipefail
  umask 027
  d="$1/$2"; dest="$d/$3"
  mkdir -p -- "$d"
  [[ -d $d && ! -L $d ]] || { echo "$d is not a plain directory" >&2; exit 1; }
  tmp="$(mktemp -- "$d/.PolarBridge.XXXXXX")"
  cat >"$tmp"
  chmod 0644 "$tmp"
  for old in "$d"/PolarBridge-"$4"-*.jar; do [[ -e $old && $old != "$dest" ]] && rm -f -- "$old"; done
  mv -fT -- "$tmp" "$dest"
  echo "   $dest"
}
if [[ $OWNER == root ]]; then
  bash -c "$(declare -f write); write \"\$@\"" _ "$DIR" "$SUB" "$DEST" "$PLATFORM" <"$JAR"
else
  runuser -u "$OWNER" -- bash -c "$(declare -f write); write \"\$@\"" _ "$DIR" "$SUB" "$DEST" "$PLATFORM" <"$JAR"
fi
cat <<NEXT
== Next steps (nothing else was changed)
   1. Start the server once; PolarBridge writes $DIR/$DATA/config.yml
   2. Give it PolarManager's token for this client: $DIR/$DATA/polarmanager.token (mode 0600), and set manager.client
      in config.yml to the client's name in PolarManager's config (manager.url must be ws://127.0.0.1...)
   3. /polarcraft reload   (/polarcraft status shows the state)
NEXT
