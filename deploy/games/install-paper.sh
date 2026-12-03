#!/usr/bin/env bash
# Install or update a Paper (Minecraft Java) server as polar-game@<id>.service. Run ON THE
# SERVER from the repository checkout:
#   sudo ./deploy/games/install-paper.sh                 install/update mc1, do not start it
#   sudo ./deploy/games/install-paper.sh --accept-eula   ... and accept the Minecraft EULA
#                                                         (https://aka.ms/MinecraftEULA),
#                                                         then enable and (re)start the server
# Options:
#   --id ID          instance name (default mc1) -> /srv/polar-games/ID, /etc/polar-games/ID.env
#   --heap SIZE      Java heap for a new env file (default 6G); MEMORY_MAX = heap + 2G
#   --port N         game port for a new server.properties (default 25565)
#   --rcon-port N    RCON port, bound to 127.0.0.1 only (default 25575)
#   --motd TEXT      message of the day for a new server.properties
#   --java PATH      Java 25+ binary (default: Debian openjdk-25, then Temurin 25, then PATH)
#   --jre DIR        a Java 25+ runtime to copy to /opt/polarsystems/jre-25 when none is found
#                    (PolarInstall passes its bundled one)
#   --paper-version V  latest (default: the pinned build below) or a version like 1.21.4: its newest STABLE build,
#                    looked up on PaperMC's Fill API (needs curl and jq; the checksum comes from the same HTTPS answer)
#   --jar FILE       use this already downloaded Paper jar (still checksum-verified)
#   --no-start       never start/restart the server
# Existing env files and server.properties are never overwritten. The Paper build is pinned
# below together with its SHA-256; a jar that does not match is never installed.
set -euo pipefail

# Pinned Paper build. Source: PaperMC downloads API ("Fill", v3; the old api.papermc.io v2
# is gone):
#   curl -s -A "PolarSystems" https://fill.papermc.io/v3/projects/paper/versions/26.3/builds \
#     | jq '.[0] | {id, channel, downloads}'
# To update: copy id, sha256 and url of a newer STABLE build here, commit, rerun this script.
PAPER_VERSION=26.3
PAPER_BUILD=214
PAPER_SHA256=a9dad541bf083d5a5f0b65b6a6a98263c55344f22f254c31628b528cf22b9423
PAPER_URL="https://fill-data.papermc.io/v1/objects/$PAPER_SHA256/paper-$PAPER_VERSION-$PAPER_BUILD.jar"
# PaperMC asks API clients for a User-Agent that identifies them.
USER_AGENT="PolarSystems-install-paper/1 (+https://github.com/fagerstromfilip/PolarSystems)"

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
SRC="$(cd "$(dirname "$0")" && pwd)"

ID=mc1
ACCEPT_EULA=0
HEAP=6G
PORT=25565
RCON_PORT=25575
MOTD="PolarSystems Minecraft"
JAVA=""
JRE_DIR=""
LOCAL_JAR=""
WANT_VERSION=latest
START_SERVER=1
while [[ $# -gt 0 ]]; do
  case "$1" in
    --id) ID="${2:?}"; shift 2 ;;
    --accept-eula) ACCEPT_EULA=1; shift ;;
    --heap) HEAP="${2:?}"; shift 2 ;;
    --port) PORT="${2:?}"; shift 2 ;;   # a number, or "auto": the first free port from 25565 (instances)
    --rcon-port) RCON_PORT="${2:?}"; shift 2 ;;   # default 25575, or the game port + 10 with --port auto
    --motd) MOTD="${2:?}"; shift 2 ;;
    --java) JAVA="${2:?}"; shift 2 ;;
    --jre) JRE_DIR="${2:?}"; shift 2 ;;
    --paper-version) WANT_VERSION="${2:?}"; shift 2 ;;
    --jar) LOCAL_JAR="${2:?}"; shift 2 ;;
    --no-start) START_SERVER=0; shift ;;
    -h | --help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "unknown option: $1 (see --help)" >&2; exit 1 ;;
  esac
done

if [[ "$WANT_VERSION" != latest && "$WANT_VERSION" != "$PAPER_VERSION" ]]; then
  [[ "$WANT_VERSION" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){1,2}$ ]] || { echo "invalid --paper-version '$WANT_VERSION'" >&2; exit 1; }
  command -v jq >/dev/null && command -v curl >/dev/null || { echo "--paper-version needs curl and jq" >&2; exit 1; }
  ANSWER="$(curl -fsS --max-time 30 -A "$USER_AGENT" "https://fill.papermc.io/v3/projects/paper/versions/$WANT_VERSION/builds/latest")" \
    || { echo "Paper $WANT_VERSION: no such version on fill.papermc.io" >&2; exit 1; }
  [[ "$(jq -r .channel <<<"$ANSWER")" == STABLE ]] || { echo "Paper $WANT_VERSION has no STABLE build yet" >&2; exit 1; }
  PAPER_VERSION="$WANT_VERSION"
  PAPER_BUILD="$(jq -r .id <<<"$ANSWER")"
  PAPER_SHA256="$(jq -r '.downloads["server:default"].checksums.sha256' <<<"$ANSWER")"
  [[ "$PAPER_BUILD" =~ ^[0-9]+$ && "$PAPER_SHA256" =~ ^[0-9a-f]{64}$ ]] || { echo "unexpected answer from fill.papermc.io" >&2; exit 1; }
  PAPER_URL="https://fill-data.papermc.io/v1/objects/$PAPER_SHA256/paper-$PAPER_VERSION-$PAPER_BUILD.jar"
fi

[[ "$ID" =~ ^[a-z0-9][a-z0-9_-]{0,31}$ ]] || { echo "invalid --id '$ID'" >&2; exit 1; }
[[ "$HEAP" =~ ^([1-9][0-9]*)G$ ]] || { echo "--heap must be whole gigabytes, e.g. 6G" >&2; exit 1; }
MEMORY_MAX="$((BASH_REMATCH[1] + 2))G"
if [[ "$PORT" == auto ]]; then
  # An existing server keeps its port; a new one gets the first free one (see deploy/linux/instances.sh port).
  PORT="$(sed -n 's/^server-port=\([0-9]*\)$/\1/p' "/srv/polar-games/$ID/server.properties" 2>/dev/null | head -n1 || true)"
  [[ -n "$PORT" ]] || PORT="$(bash "$(dirname "$0")/../linux/instances.sh" port 25565)"
  [[ "$ID" == mc1 ]] || RCON_PORT="$((PORT + 10))"
fi
for p in "$PORT" "$RCON_PORT"; do
  [[ "$p" =~ ^[0-9]+$ && "$p" -ge 1024 && "$p" -le 65535 ]] || { echo "invalid port $p" >&2; exit 1; }
done
[[ "$PORT" != "$RCON_PORT" ]] || { echo "game port and RCON port must differ" >&2; exit 1; }
# One line, no characters that would break server.properties.
if [[ -z "$MOTD" || ${#MOTD} -gt 59 || "$MOTD" == *[$'\n\r\\']* ]]; then
  echo "--motd: 1-59 characters, no backslash or newline" >&2
  exit 1
fi

BASE="/srv/polar-games/$ID"
ENV_FILE="/etc/polar-games/$ID.env"
SECRET="/etc/polar-games/secrets/$ID.rcon"

echo "== Java 25"
java_major() { "$1" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1; }
if [[ -z "$JAVA" ]]; then
  for c in /usr/lib/jvm/java-25-openjdk-amd64/bin/java \
    /usr/lib/jvm/temurin-25-jre-amd64/bin/java \
    /usr/lib/jvm/temurin-25-jdk-amd64/bin/java \
    /opt/polarsystems/jre-25/bin/java \
    "$(command -v java || true)"; do
    if [[ -n "$c" && -x "$c" ]] && [[ "$(java_major "$c")" -ge 25 ]] 2>/dev/null; then
      JAVA="$c"
      break
    fi
  done
fi
if [[ -z "$JAVA" && -x /opt/polarsystems/jre-25/bin/java && "$(java_major /opt/polarsystems/jre-25/bin/java)" -ge 25 ]] 2>/dev/null; then
  JAVA=/opt/polarsystems/jre-25/bin/java # already there (something may be running on it): not replaced
fi
if [[ -z "$JAVA" && -n "$JRE_DIR" && "$(java_major "$JRE_DIR/bin/java")" -ge 25 ]] 2>/dev/null; then
  echo "   no Java 25 installed; copying $JRE_DIR to /opt/polarsystems/jre-25"
  install -d -m 0755 /opt/polarsystems
  rm -rf /opt/polarsystems/jre-25.new
  cp -a "$JRE_DIR" /opt/polarsystems/jre-25.new
  chown -R root:root /opt/polarsystems/jre-25.new
  rm -rf /opt/polarsystems/jre-25
  mv /opt/polarsystems/jre-25.new /opt/polarsystems/jre-25
  JAVA=/opt/polarsystems/jre-25/bin/java
fi
if [[ -z "$JAVA" || ! -x "$JAVA" ]] || ! [[ "$(java_major "$JAVA")" -ge 25 ]] 2>/dev/null; then
  cat >&2 <<'EOF'
No Java 25 (or newer) runtime found. Install one, then rerun:
  Debian 13 (trixie):   sudo apt install openjdk-25-jre-headless
  Debian 12 (bookworm): Eclipse Temurin 25 from Adoptium's apt repository, see
                        docs/games.md, "Java 25"
EOF
  exit 1
fi
JAVA="$(realpath "$JAVA")"
echo "   $JAVA (Java $(java_major "$JAVA"))"

"$SRC/install-units.sh"

echo "== Paper $PAPER_VERSION build $PAPER_BUILD"
install -d -m 0750 -o polargame -g polargame "$BASE"
JAR_NAME="paper-$PAPER_VERSION-$PAPER_BUILD.jar"
# keep-jar begin: an update (no --paper-version, no --jar) must not undo a version the owner chose (marker); otherwise the server follows the pin
KEEP_JAR=""
if [[ "$WANT_VERSION" == latest && -z "$LOCAL_JAR" && -e "$BASE/.paper-chosen" ]]; then
  KEEP_JAR="$(readlink "$BASE/server.jar" 2>/dev/null || true)"
  [[ -n "$KEEP_JAR" && -f "$BASE/$KEEP_JAR" ]] || KEEP_JAR=""
fi
# keep-jar end
if [[ -n "$KEEP_JAR" ]]; then
  echo "   keeping the current $KEEP_JAR (change it with: polarmanager server set ID --version V)"
elif [[ -e "$BASE/$JAR_NAME" ]] && echo "$PAPER_SHA256  $BASE/$JAR_NAME" | sha256sum -c --quiet - 2>/dev/null; then
  echo "   $BASE/$JAR_NAME already present and verified"
else
  TMP="$(mktemp -d)"
  trap 'rm -rf "$TMP"' EXIT
  if [[ -n "$LOCAL_JAR" ]]; then
    cp -- "$LOCAL_JAR" "$TMP/$JAR_NAME"
  else
    curl -fsSL --proto '=https' --tlsv1.2 --retry 3 -A "$USER_AGENT" \
      -o "$TMP/$JAR_NAME" "$PAPER_URL"
  fi
  if ! echo "$PAPER_SHA256  $TMP/$JAR_NAME" | sha256sum -c --quiet -; then
    echo "SHA-256 mismatch for $JAR_NAME: not installing it" >&2
    exit 1
  fi
  install -m 0644 -o root -g polargame "$TMP/$JAR_NAME" "$BASE/$JAR_NAME"
  echo "   downloaded and verified (sha256 $PAPER_SHA256)"
fi
PREVIOUS_JAR="$(readlink "$BASE/server.jar" 2>/dev/null || true)"
[[ -n "$KEEP_JAR" ]] || ln -sfn "$JAR_NAME" "$BASE/server.jar"
[[ "$WANT_VERSION" == latest && -z "$LOCAL_JAR" ]] || touch "$BASE/.paper-chosen"   # the owner picked a version/jar: later updates keep it
if [[ -z "$KEEP_JAR" && -n "$PREVIOUS_JAR" && "$PREVIOUS_JAR" != "$JAR_NAME" ]]; then
  echo "   server.jar: $PREVIOUS_JAR -> $JAR_NAME (old jar kept for rollback)"
fi

echo "== RCON password (root-only copy: $SECRET)"
if [[ ! -s "$SECRET" ]]; then
  ( umask 077; od -An -N32 -tx1 /dev/urandom | tr -d ' \n' >"$SECRET" )
  echo "   generated"
else
  echo "   exists, keeping it"
fi
chmod 0600 "$SECRET"

echo "== server.properties"
if [[ ! -e "$BASE/server.properties" ]]; then
  PROPS_TMP="$(mktemp)"
  {
    echo "# Written by deploy/games/install-paper.sh; Paper adds the remaining defaults."
    echo "motd=$MOTD"
    echo "server-port=$PORT"
    # Mojang account check on login. Never turn off on a public server.
    echo "online-mode=true"
    echo "enforce-secure-profile=true"
    echo "white-list=false"
    echo "enforce-whitelist=false"
    # RCON for PolarManager's fallback console: loopback only, long random password.
    echo "enable-rcon=true"
    echo "rcon.ip=127.0.0.1"
    echo "rcon.port=$RCON_PORT"
    echo "rcon.password=$(cat "$SECRET")"
    echo "broadcast-rcon-to-ops=false"
    # Nothing else listens: no query protocol, no JSON-RPC management server (1.21.9+).
    echo "enable-query=false"
    echo "management-server-enabled=false"
    echo "enable-command-block=false"
    echo "max-players=20"
    echo "difficulty=normal"
    echo "view-distance=10"
    echo "simulation-distance=10"
    echo "spawn-protection=16"
    echo "level-name=world"
  } >"$PROPS_TMP"
  install -m 0600 -o polargame -g polargame "$PROPS_TMP" "$BASE/server.properties"
  rm -f "$PROPS_TMP"
  echo "   written (online-mode=true, RCON on 127.0.0.1:$RCON_PORT, white-list off)"
else
  echo "   exists, leaving it"
  grep -q '^rcon.ip=127.0.0.1$' "$BASE/server.properties" \
    || echo "   WARNING: server.properties has no rcon.ip=127.0.0.1; RCON may listen on all interfaces" >&2
fi

echo "== EULA"
if [[ $ACCEPT_EULA -eq 1 ]]; then
  # Written as polargame: root never writes inside a polargame-owned directory.
  printf '%s\n' "# Accepted by the server owner with install-paper.sh --accept-eula on $(date -u +%Y-%m-%d)" \
    "# https://aka.ms/MinecraftEULA" "eula=true" | runuser -u polargame -- tee "$BASE/eula.txt" >/dev/null
  runuser -u polargame -- chmod 0640 "$BASE/eula.txt"
  echo "   accepted (eula.txt)"
elif grep -q '^eula=true' "$BASE/eula.txt" 2>/dev/null; then
  echo "   already accepted"
else
  echo "   NOT accepted. Read https://aka.ms/MinecraftEULA; if you agree, rerun with --accept-eula, or:"
  echo "   printf 'eula=true\\n' | sudo -u polargame tee $BASE/eula.txt; sudo systemctl enable --now polar-game@$ID"
  echo "   Paper refuses to start until then."
fi

echo "== $ENV_FILE"
if [[ ! -e "$ENV_FILE" ]]; then
  sed -e "s|^WORKDIR=.*|WORKDIR=$BASE|" \
    -e "s|^JAVA=.*|JAVA=$JAVA|" \
    -e "s|^HEAP=.*|HEAP=$HEAP|" \
    -e "s|^MEMORY_MAX=.*|MEMORY_MAX=$MEMORY_MAX|" \
    -e "s|/etc/polar-games/mc1\.env|$ENV_FILE|; s|polar-game-apply mc1|polar-game-apply $ID|" \
    -e "s|polar-game@mc1|polar-game@$ID|; s|secrets/mc1\.rcon|secrets/$ID.rcon|" \
    "$SRC/minecraft.env.example" >"$ENV_FILE.new"
  chmod 0644 "$ENV_FILE.new"
  mv -f "$ENV_FILE.new" "$ENV_FILE"
  echo "   written (heap $HEAP, MemoryMax $MEMORY_MAX)"
else
  echo "   exists, leaving it"
fi
polar-game-apply "$ID"

if [[ ! -d /run/systemd/system ]]; then
  echo "== systemd is not running here; not starting anything"
  exit 0
fi
if [[ $START_SERVER -eq 0 ]] || ! grep -q '^eula=true' "$BASE/eula.txt" 2>/dev/null; then
  echo "== Not starting polar-game@$ID"
  exit 0
fi
echo "== Enabling and (re)starting polar-game@$ID (the first start downloads Mojang's server jar)"
systemctl reset-failed "polar-game@$ID" 2>/dev/null || true
systemctl enable "polar-game@$ID" >/dev/null
systemctl restart "polar-game@$ID"
sleep 5
systemctl --no-pager --lines=15 status "polar-game@$ID" || true
echo "== Follow the log until it prints 'Done': sudo journalctl -u polar-game@$ID -f"
echo "   Players connect on port $PORT/tcp (open it in the firewall / router). Never open $RCON_PORT."
