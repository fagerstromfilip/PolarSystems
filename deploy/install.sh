#!/usr/bin/env bash
# Install or update PolarBot. Run ON THE SERVER, from the directory that
# contains the built `polarbot.jar` (shipped by deploy.sh) and this deploy/ folder:
#   sudo ./deploy/install.sh            install/update jar, config, unit
#   sudo ./deploy/install.sh --token    also (re)set the Discord token
#   sudo ./deploy/install.sh --secrets  also (re)set the OAuth client secret
#                                       and generate a new oauth_key
#   sudo ./deploy/install.sh --instance NAME [--token|--secrets]
#                                       the same for another bot (testing, staging, ...),
#                                       with its own Discord application, unit
#                                       polarbot-NAME, /opt/polarbot-NAME,
#                                       /etc/polarbot-NAME and its own database
#   sudo ./deploy/install.sh --token-file F
#                                       set the Discord token from the file F (one
#                                       line) instead of the prompt (implies --token)
#   sudo ./deploy/install.sh --no-oauth
#                                       OAuth client secret and key optional, as for the
#                                       testing bot: left out of the unit when missing
#   sudo ./deploy/install.sh --uninstall [--purge] [--instance testing]
#                                       stop, disable and remove the unit and /opt/N
#                                       (the Rust binary polarbot/polarbot.prev stays);
#                                       --purge also removes /etc/N, /var/lib/private/N
#                                       and /var/backups/N (the config, credentials,
#                                       database and backups)
# Secrets are read with a hidden prompt (or generated) and encrypted with
# systemd-creds; they are never written to disk in plain text. Missing
# credentials are always asked for, since the unit cannot start without them.
set -euo pipefail

UNIT_SRC=deploy/polarbot-jvm.service

# N: the instance name (unit, /opt/N, /etc/N, /var/lib/N, /var/backups/N).
N=polarbot
CONFIG_SRC=deploy/config.toml
DESCRIPTION="PolarBot Discord bot"
ACTION=
TOKEN_FILE=
NO_OAUTH=
UNINSTALL=
PURGE=
while [[ $# -gt 0 ]]; do
  case "$1" in
    --instance)
      # A plain instance: polarbot-NAME.
      [[ "${2:-}" =~ ^[a-z][a-z0-9]{0,15}$ ]] || { echo "--instance takes a name of 1-16 lowercase letters and digits (testing, staging, ...)" >&2; exit 1; }
      N="polarbot-$2"
      CONFIG_SRC=deploy/config-instance.toml
      DESCRIPTION="PolarBot $2 Discord bot"
      shift 2 ;;
    --token|--secrets) ACTION="$1"; shift ;;
    --token-file)
      [[ -n "${2:-}" ]] || { echo "--token-file needs a path" >&2; exit 1; }
      TOKEN_FILE="$2"; shift 2 ;;
    --no-oauth) NO_OAUTH=1; shift ;;
    --uninstall) UNINSTALL=1; shift ;;
    --purge) PURGE=1; shift ;;
    -h | --help) sed -n '2,27p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 1 ;;
  esac
done
[[ -z "$PURGE" || -n "$UNINSTALL" ]] || { echo "--purge needs --uninstall" >&2; exit 1; }
if [[ -n "$UNINSTALL" ]]; then
  [[ -z "$ACTION" ]] || { echo "--uninstall cannot be combined with $ACTION" >&2; exit 1; }
  [[ -z "$TOKEN_FILE" ]] || { echo "--token-file cannot be combined with --uninstall" >&2; exit 1; }
fi

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
ETC=/etc/$N
OPT=/opt/$N

if [[ -n "$UNINSTALL" ]]; then
  echo "== Removing $N"
  systemctl stop "$N" 2>/dev/null || true
  systemctl disable "$N" 2>/dev/null || true
  rm -f "/etc/systemd/system/$N.service" "/etc/systemd/system/$N.service.d/50-polarmanager.conf"   # the drop-in points at a credential --purge deletes
  rmdir "/etc/systemd/system/$N.service.d" 2>/dev/null || true
  systemctl daemon-reload
  systemctl reset-failed "$N" 2>/dev/null || true
  if [[ -n "$PURGE" ]]; then
    # --purge: everything of this instance, including the Rust-era binaries in /opt/N.
    # /etc/systemd/system/N.service.rust (the rollback unit) is never touched.
    rm -rf -- "$OPT" "$ETC" "/var/lib/private/$N" "/var/backups/$N"
    echo "   removed $OPT, $ETC, /var/lib/private/$N and /var/backups/$N"
    # The shared Java runtime goes only when no PolarManager and no other PolarBot instance remains.
    if [[ ! -e /etc/systemd/system/polarmanager.service \
       && -z "$(ls /etc/systemd/system/polarbot*.service 2>/dev/null)" ]]; then
      rm -rf /opt/polarsystems/jre /opt/polarsystems/jre.new
      rmdir /opt/polarsystems 2>/dev/null || true
      echo "   removed /opt/polarsystems/jre (nothing else uses it)"
    fi
  else
    # The Rust binary and its predecessor stay (a rollback to 0.3.x needs them).
    find "$OPT" -mindepth 1 -maxdepth 1 ! -name polarbot ! -name polarbot.prev -exec rm -rf -- {} + 2>/dev/null || true
    rmdir "$OPT" 2>/dev/null || true
    echo "   removed the unit and the jar in $OPT; kept $ETC, /var/lib/private/$N and /var/backups/$N (--purge removes them)"
  fi
  exit 0
fi

# Relative --token-file paths are meant relative to where the user ran this, not to the repo root.
[[ -z "$TOKEN_FILE" || "$TOKEN_FILE" == /* ]] || TOKEN_FILE="$PWD/$TOKEN_FILE"
cd "$(dirname "$0")/.."
[[ -f ./polarbot.jar ]] || { echo "./polarbot.jar not found (deploy.sh ships it next to this deploy/ folder)" >&2; exit 1; }
# The unit runs /usr/bin/java when it is Java 21 or newer, else the JRE that
# deploy/linux/deps.sh --jre put in /opt/polarsystems/jre (an older system Java cannot run
# the jar, and deps.sh leaves it in place when it cannot replace it).
# The major version of the java at $1 (first line of `java -version`: "21.0.x", "25"), or
# nothing; the same parse as deploy/linux/deps.sh.
java_major() {
  local line v
  line="$("$1" -version 2>&1 | sed -n 1p || true)"
  v="${line#*\"}"
  [[ "$v" != "$line" ]] || return 0
  v="${v%%\"*}"
  v="${v%%.*}"
  v="${v%%[!0-9]*}"
  printf '%s' "$v"
}
JAVA_BIN=
SYSTEM_JAVA_MAJOR=
if [[ -x /usr/bin/java ]]; then
  SYSTEM_JAVA_MAJOR="$(java_major /usr/bin/java)"
  if [[ -n "$SYSTEM_JAVA_MAJOR" && "$SYSTEM_JAVA_MAJOR" -ge 21 ]]; then JAVA_BIN=/usr/bin/java; fi
fi
if [[ -z "$JAVA_BIN" && -x /opt/polarsystems/jre/bin/java ]]; then JAVA_BIN=/opt/polarsystems/jre/bin/java; fi
if [[ -z "$JAVA_BIN" && -x /usr/bin/java ]]; then
  if [[ -n "$SYSTEM_JAVA_MAJOR" ]]; then
    echo "/usr/bin/java is Java $SYSTEM_JAVA_MAJOR, PolarBot needs 21 or newer (run deploy/linux/deps.sh --java)" >&2
  else
    echo "/usr/bin/java did not report a Java version, PolarBot needs 21 or newer (run deploy/linux/deps.sh --java)" >&2
  fi
  exit 1
fi
[[ -n "$JAVA_BIN" ]] || { echo "/usr/bin/java not found (the unit runs it; apt install openjdk-25-jre-headless or run deploy/linux/deps.sh --java)" >&2; exit 1; }
if [[ -n "$TOKEN_FILE" ]]; then
  [[ -f "$TOKEN_FILE" && -r "$TOKEN_FILE" ]] || { echo "token file $TOKEN_FILE not found or not readable" >&2; exit 1; }
fi

# Database backup before the new jar can migrate it. A new release may add
# migrations that an older jar refuses to start with, so rolling back means:
# stop the unit, put polarbot.jar.prev back, restore this backup. (The jar replaced
# the Rust binary in 0.4.0: an old /opt/polarbot/polarbot and polarbot.prev are left
# in place, and the unit it ran under is kept as /etc/systemd/system/N.service.rust,
# so going back to 0.3.x is: restore that unit and the binary, restore the backup.)
DB=/var/lib/private/$N/polarbot.db
if [[ -e "$DB" ]]; then
  STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
  BACKUP_DIR=/var/backups/$N
  echo "== Stopping $N and backing up the database -> $BACKUP_DIR/polarbot-$STAMP.db"
  systemctl stop "$N" 2>/dev/null || true
  install -d -m 0700 "$BACKUP_DIR"
  # The unit is stopped, so the WAL has been checkpointed or is copied alongside.
  for f in "$DB" "$DB-wal" "$DB-shm"; do
    [[ -e "$f" ]] && cp -a "$f" "$BACKUP_DIR/$(basename "$f" | sed "s/^polarbot\.db/polarbot-$STAMP.db/")"
  done
  chmod 0600 "$BACKUP_DIR"/polarbot-"$STAMP".db*
  # Keep the 10 newest backups.
  # shellcheck disable=SC2012 # the names are ours (polarbot-<stamp>.db), no odd characters
  ls -1t "$BACKUP_DIR"/polarbot-*.db 2>/dev/null | tail -n +11 | while read -r old; do
    rm -f "$old" "$old-wal" "$old-shm"
  done
fi

install -d -m 0755 "$OPT"
echo "== Jar -> $OPT"
install -m 0644 -D "$OPT/polarbot.jar" "$OPT/polarbot.jar.prev" 2>/dev/null || true
install -m 0644 ./polarbot.jar "$OPT/polarbot.jar.new"
mv -f "$OPT/polarbot.jar.new" "$OPT/polarbot.jar"

echo "== Config -> $ETC"
install -d -m 0755 "$ETC"
if [[ ! -e "$ETC/config.toml" ]]; then
  sed "s#@N@#$N#g" "$CONFIG_SRC" >"$ETC/config.toml.new"
  chmod 0644 "$ETC/config.toml.new"
  mv -f "$ETC/config.toml.new" "$ETC/config.toml"
else
  echo "   $ETC/config.toml exists, leaving it"
fi

# An explicit --token-file always sets the token (as --token does).
if [[ "$ACTION" == "--token" || -n "$TOKEN_FILE" || ! -e "$ETC/discord_token.cred" ]]; then
  if [[ -n "$TOKEN_FILE" ]]; then
    echo "== Discord bot token for $N (from $TOKEN_FILE)"
    # The whole file minus one trailing newline (and the CR before it); never echoed.
    TOKEN="$(cat -- "$TOKEN_FILE"; printf x)"
    TOKEN="${TOKEN%x}"
    TOKEN="${TOKEN%$'\n'}"
    TOKEN="${TOKEN%$'\r'}"
    [[ "$TOKEN" != *$'\n'* && "$TOKEN" != *$'\r'* ]] || { echo "token file must contain only the token" >&2; exit 1; }
    [[ -n "$TOKEN" ]] || { echo "empty token in $TOKEN_FILE" >&2; exit 1; }
  else
    echo "== Discord bot token for $N (input hidden, paste then Enter)"
    read -rsp "Token: " TOKEN; echo
    [[ -n "$TOKEN" ]] || { echo "empty token" >&2; exit 1; }
  fi
  printf '%s' "$TOKEN" | systemd-creds encrypt --name=discord_token - "$ETC/discord_token.cred"
  unset TOKEN
  chmod 0600 "$ETC/discord_token.cred"
  echo "   stored encrypted in $ETC/discord_token.cred"
fi

# The OAuth credentials are optional for the testing bot and with --no-oauth: without
# them command visibility sync and the web server are off. Ask only with --secrets there.
OAUTH_REQUIRED=1
[[ "$N" == polarbot && -z "$NO_OAUTH" ]] || OAUTH_REQUIRED=
if [[ "$ACTION" == "--secrets" || ( -n "$OAUTH_REQUIRED" && ! -e "$ETC/discord_client_secret.cred" ) ]]; then
  echo "== Discord OAuth2 client secret (Developer Portal > OAuth2; input hidden)"
  read -rsp "Client secret: " SECRET; echo
  [[ -n "$SECRET" ]] || { echo "empty client secret" >&2; exit 1; }
  printf '%s' "$SECRET" | systemd-creds encrypt --name=discord_client_secret - "$ETC/discord_client_secret.cred"
  unset SECRET
  chmod 0600 "$ETC/discord_client_secret.cred"
  echo "   stored encrypted in $ETC/discord_client_secret.cred"
fi

if [[ "$ACTION" == "--secrets" || ( -n "$OAUTH_REQUIRED" && ! -e "$ETC/oauth_key.cred" ) ]]; then
  # A new key invalidates stored OAuth tokens: guilds must run /perms authorize again.
  echo "== Generating oauth_key (32 random bytes)"
  od -An -N32 -tx1 /dev/urandom | tr -d ' \n' \
    | systemd-creds encrypt --name=oauth_key - "$ETC/oauth_key.cred"
  chmod 0600 "$ETC/oauth_key.cred"
  echo "   stored encrypted in $ETC/oauth_key.cred"
fi

echo "== systemd unit $N.service"
# The testing unit is the same unit with its own paths and state directory; a
# credential whose file does not exist is left out (the unit would not start).
UNIT_TMP="$(mktemp)"
# The unit says /usr/bin/java; point it at the bundled JRE only when that is what was found.
SED_JAVA=()
[[ "$JAVA_BIN" == /usr/bin/java ]] || SED_JAVA=(-e "s#^ExecStart=/usr/bin/java #ExecStart=$JAVA_BIN #")
sed ${SED_JAVA[@]+"${SED_JAVA[@]}"} -e "s#/opt/polarbot/#$OPT/#g" -e "s#/etc/polarbot/#$ETC/#g" \
    -e "s#^StateDirectory=polarbot\$#StateDirectory=$N#" \
    -e "s#^Description=PolarBot Discord bot\$#Description=$DESCRIPTION#" \
    "$UNIT_SRC" | while IFS= read -r line; do
  if [[ "$line" == LoadCredentialEncrypted=* ]]; then
    file="${line#*:}"
    [[ -e "$file" ]] || { echo "   (no $file, credential left out)" >&2; continue; }
  fi
  printf '%s\n' "$line"
done > "$UNIT_TMP"
# The first jar install over a Rust-era unit keeps that unit for a rollback to the binary.
if [[ -e "/etc/systemd/system/$N.service" && ! -e "/etc/systemd/system/$N.service.rust" ]] \
   && grep -q '^ExecStart=/opt/[^ ]*/polarbot --config' "/etc/systemd/system/$N.service"; then
  cp -a "/etc/systemd/system/$N.service" "/etc/systemd/system/$N.service.rust"
  echo "   kept the previous (binary) unit as /etc/systemd/system/$N.service.rust"
fi
install -m 0644 "$UNIT_TMP" "/etc/systemd/system/$N.service"
rm -f "$UNIT_TMP"
systemctl daemon-reload
systemctl reset-failed "$N" 2>/dev/null || true
systemctl enable "$N" >/dev/null
systemctl restart "$N"
sleep 3
systemctl --no-pager --lines=15 status "$N" || true

# Optional: /check and /scanner analyze read the text in screenshots with tesseract. Without it they work on text only
# (the bot logs one line at startup); this is a hint, not an error.
if [[ ! -x /usr/bin/tesseract ]]; then
  echo
  echo "== Optional: /usr/bin/tesseract not found, so PolarBot will not read the text in images (/check, /scanner analyze)."
  echo "   To enable it: apt install tesseract-ocr (Debian, Ubuntu) or dnf install tesseract (Fedora)   (then: systemctl restart $N)"
fi
