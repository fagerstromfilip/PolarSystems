#!/usr/bin/env bash
# Install or update polarweb (accounts, dashboard, docs search). Run ON THE SERVER, from the directory that
# contains the built `polarweb.jar` and the deploy/ folder (~/deploy/polarweb/src,
# where `deploy.sh polarweb` puts them):
#   sudo ./deploy/polarweb/install.sh               install/update jar, config, unit and the command
#                                                     `polarweb` for account and role
#                                                     commands; create the credentials that are missing
#   sudo ./deploy/polarweb/install.sh --reset NAME    also replace credential NAME (session_key: every
#                                                     sign-in ends; bot_api_key: replaced in the bot's too)
#   sudo ./deploy/polarweb/install.sh --uninstall [--purge]
#                                                     remove the unit, command and /opt/N; --purge also
#                                                     /etc/N, /var/lib/N and /var/backups/N (the config,
#                                                     credentials, database and backups)
# Random secrets (session_key, device_key, audit_key, pepper, totp_key, and bot_api_key when the config has
# [bot]) are generated here, never printed, and encrypted with systemd-creds. discord_client_secret and
# manager_token (when the config has [discord] / [manager]) are typed into a hidden prompt; the manager token
# is taken from /etc/polarmanager/handoff/<client_name>.token instead when that file exists, and that file is
# then deleted. bot_api_key is written to /etc/N/ and to the bot's directory in one run (same value).
# The tables that are enabled decide which secrets are asked for: edit /etc/N/config.toml, then run this again.
set -euo pipefail

N=polarweb
BOT=polarbot
UNINSTALL=
PURGE=
RESET=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --reset) RESET+=("${2:?--reset needs a credential name}"); shift 2 ;;
    --uninstall) UNINSTALL=1; shift ;;
    --purge) PURGE=1; shift ;;
    -h | --help) sed -n '2,19p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1 (see --help)" >&2; exit 1 ;;
  esac
done
[[ -z "$PURGE" || -n "$UNINSTALL" ]] || { echo "--purge needs --uninstall" >&2; exit 1; }
[[ -z "$UNINSTALL" || ${#RESET[@]} -eq 0 ]] || { echo "--uninstall cannot be combined with --reset" >&2; exit 1; }
for r in ${RESET[@]+"${RESET[@]}"}; do
  [[ "$r" =~ ^(session_key|device_key|audit_key|pepper|totp_key|bot_api_key|manager_token|discord_client_secret)$ ]] \
    || { echo "--reset $r: not a polarweb credential" >&2; exit 1; }
done
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
ETC=/etc/$N
OPT=/opt/$N
CLI=/usr/local/sbin/$N

if [[ -n "$UNINSTALL" ]]; then
  echo "== Removing $N"
  systemctl disable --now "$N" 2>/dev/null || true
  rm -f "/etc/systemd/system/${N:?}.service" "${CLI:?}"
  systemctl daemon-reload
  systemctl reset-failed "$N" 2>/dev/null || true
  if [[ -n "$PURGE" ]]; then
    rm -rf -- "${OPT:?}" "${ETC:?}" "/var/lib/${N:?}" "/var/backups/${N:?}"
    rm -f "/etc/${BOT:?}/bot_api_key.cred"
    echo "   removed $OPT, $ETC, /var/lib/$N, /var/backups/$N and the bot's bot_api_key.cred"
  else
    rm -rf -- "${OPT:?}"
    echo "   removed the unit, the command and $OPT; kept $ETC, /var/lib/$N and /var/backups/$N (--purge removes them)"
  fi
  echo "   the user polarweb and the group polarweb-bot stay (the other instance and the bot unit use them)"
  exit 0
fi

cd "$(dirname "$0")/../.."
[[ -f ./polarweb.jar ]] || { echo "./polarweb.jar not found (deploy.sh polarweb ships it next to this deploy/ folder)" >&2; exit 1; }
command -v systemd-creds >/dev/null || { echo "systemd-creds not found (systemd >= 250 needed)" >&2; exit 1; }
command -v openssl >/dev/null || { echo "openssl not found" >&2; exit 1; }

# Java 21 or newer: /usr/bin/java, else the bundled runtime from deploy/linux/deps.sh --jre.
java_major() {
  local line v
  line="$("$1" -version 2>&1 | sed -n 1p || true)"
  v="${line#*\"}"; [[ "$v" != "$line" ]] || return 0
  v="${v%%\"*}"; v="${v%%.*}"; v="${v%%[!0-9]*}"
  printf '%s' "$v"
}
JAVA_BIN=
if [[ -x /usr/bin/java ]]; then m="$(java_major /usr/bin/java)"; [[ -n "$m" && "$m" -ge 21 ]] && JAVA_BIN=/usr/bin/java; fi
if [[ -z "$JAVA_BIN" && -x /opt/polarsystems/jre/bin/java ]]; then JAVA_BIN=/opt/polarsystems/jre/bin/java; fi
[[ -n "$JAVA_BIN" ]] || { echo "Java 21 or newer not found (sudo apt install openjdk-25-jre-headless, or deploy/linux/deps.sh --java)" >&2; exit 1; }

echo "== User polarweb and group polarweb-bot"
getent group polarweb >/dev/null || groupadd --system polarweb
getent group polarweb-bot >/dev/null || groupadd --system polarweb-bot
if ! id polarweb >/dev/null 2>&1; then
  useradd --system --gid polarweb --groups polarweb-bot --home-dir /nonexistent --no-create-home \
    --shell /usr/sbin/nologin --comment "polarweb" polarweb
  echo "   created system user polarweb"
else
  usermod -a -G polarweb-bot polarweb
  echo "   polarweb exists"
fi

# Database backup before the new jar can migrate it (rollback: stop, put polarweb.jar.prev back, restore this).
DB=/var/lib/$N/polarweb.db
if [[ -e "$DB" ]]; then
  STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
  echo "== Stopping $N and backing up the database -> /var/backups/$N/polarweb-$STAMP.db"
  # Start it again if the script aborts before the final restart, but only if it was running before.
  if systemctl is-active --quiet "$N"; then trap 'systemctl start "$N" 2>/dev/null || true' EXIT; fi
  systemctl stop "$N" 2>/dev/null || true
  install -d -m 0700 "/var/backups/$N"
  for f in "$DB" "$DB-wal" "$DB-shm"; do
    [[ -e "$f" ]] && cp -a "$f" "/var/backups/$N/$(basename "$f" | sed "s/^polarweb\.db/polarweb-$STAMP.db/")"
  done
  chmod 0600 /var/backups/"$N"/polarweb-"$STAMP".db*
  # Keep the 10 newest backups.
  # shellcheck disable=SC2012 # our own names
  ls -1t /var/backups/"$N"/polarweb-*.db 2>/dev/null | tail -n +11 | while read -r old; do rm -f "${old:?}" "${old:?}-wal" "${old:?}-shm"; done
fi

install -d -m 0755 "$OPT"
echo "== Jar -> $OPT"
[[ ! -e "$OPT/polarweb.jar" ]] || install -m 0644 "$OPT/polarweb.jar" "$OPT/polarweb.jar.prev"
install -m 0644 ./polarweb.jar "$OPT/polarweb.jar.new"
mv -f "$OPT/polarweb.jar.new" "$OPT/polarweb.jar"

echo "== Config -> $ETC"
install -d -m 0755 "$ETC"
if [[ ! -e "$ETC/config.toml" ]]; then
  install -m 0644 "deploy/polarweb/config.toml" "$ETC/config.toml"
  echo "   installed the template (it asks for the secrets of its enabled tables below); edit it later with sudoedit $ETC/config.toml and run this script again or restart $N"
else
  echo "   $ETC/config.toml exists, leaving it"
fi
has_table() { grep -qE "^\[$1\]" "$ETC/config.toml"; }

for r in ${RESET[@]+"${RESET[@]}"}; do
  rm -f "${ETC:?}/${r:?}.cred"
  [[ "$r" != bot_api_key ]] || rm -f "/etc/${BOT:?}/bot_api_key.cred"
done

# Reads a secret from a hidden prompt and stores it as $ETC/$1.cred.
ask() {
  local name="$1" min="$2" what="$3" value
  IFS= read -rsp "$what: " value; echo
  [[ ${#value} -ge $min ]] || { echo "$name must be at least $min characters" >&2; exit 1; }
  printf '%s' "$value" | systemd-creds encrypt --name="$name" - "$ETC/$name.cred"
  chmod 0600 "$ETC/$name.cred"
  echo "   $name: stored encrypted"
}

echo "== Credentials"
for name in session_key device_key audit_key pepper totp_key; do
  if [[ ! -e "$ETC/$name.cred" ]]; then
    # 32 random bytes as 64 hex characters, no newline; never printed.
    openssl rand -hex 32 | tr -d '\n' | systemd-creds encrypt --name="$name" - "$ETC/$name.cred"
    chmod 0600 "$ETC/$name.cred"
    echo "   $name: generated and stored encrypted"
  fi
done
if has_table bot; then
  install -d -m 0755 "/etc/$BOT"
  if [[ ! -e "$ETC/bot_api_key.cred" ]]; then
    KEY="$(openssl rand -hex 32 | tr -d '\n')"
    printf '%s' "$KEY" | systemd-creds encrypt --name=bot_api_key - "$ETC/bot_api_key.cred"
    printf '%s' "$KEY" | systemd-creds encrypt --name=bot_api_key - "/etc/$BOT/bot_api_key.cred"
    unset KEY
    chmod 0600 "$ETC/bot_api_key.cred" "/etc/$BOT/bot_api_key.cred"
    echo "   bot_api_key: generated and stored encrypted for polarweb and $BOT (same value)"
  elif [[ ! -e "/etc/$BOT/bot_api_key.cred" ]]; then
    systemd-creds decrypt --name=bot_api_key "$ETC/bot_api_key.cred" - | systemd-creds encrypt --name=bot_api_key - "/etc/$BOT/bot_api_key.cred"
    chmod 0600 "/etc/$BOT/bot_api_key.cred"
    echo "   bot_api_key: copied to $BOT (same value)"
  fi
fi
if has_table discord && [[ ! -e "$ETC/discord_client_secret.cred" ]]; then
  ask discord_client_secret 16 "Discord client secret (Developer Portal > OAuth2; input hidden)"
fi
if has_table manager; then
  client="$(sed -n '/^\[manager\]/,/^\[/{s/^client_name *= *"\(.*\)".*/\1/p}' "$ETC/config.toml" | head -n 1)"
  [[ -z "$client" || "$client" =~ ^[a-z0-9-]+$ ]] || { echo "[manager] client_name must match [a-z0-9-]+ (got '$client')" >&2; exit 1; }
  handoff="/etc/polarmanager/handoff/$client.token"
  if [[ -n "$client" && -f "$handoff" ]]; then
    # A fresh handoff file always wins: it replaces an existing (possibly wrong) manager_token.cred.
    systemd-creds encrypt --name=manager_token "$handoff" "$ETC/manager_token.cred"
    chmod 0600 "$ETC/manager_token.cred"
    rm -f "${handoff:?}"
    echo "   manager_token: taken from $handoff (deleted) and stored encrypted"
  elif [[ ! -e "$ETC/manager_token.cred" ]]; then
    ask manager_token 32 "PolarManager token of client '${client:-web}' (input hidden)"
  fi
fi

echo "== systemd unit $N.service"
UNIT_TMP="$(mktemp)"
SED_JAVA=(-e "")
[[ "$JAVA_BIN" == /usr/bin/java ]] || SED_JAVA=(-e "s#^ExecStart=/usr/bin/java #ExecStart=$JAVA_BIN #")
# A credential whose file does not exist is left out (the unit would not start).
sed "${SED_JAVA[@]}" "deploy/polarweb/$N.service" | while IFS= read -r line; do
  if [[ "$line" == LoadCredentialEncrypted=* && ! -e "${line#*:}" ]]; then
    echo "   (no ${line#*:}, credential left out)" >&2; continue
  fi
  printf '%s\n' "$line"
done > "$UNIT_TMP"
install -m 0644 "$UNIT_TMP" "/etc/systemd/system/$N.service"
rm -f "${UNIT_TMP:?}"

echo "== Command $CLI (account and role commands, as the service user, with its credentials)"
{
  echo '#!/usr/bin/env bash'
  echo "# Generated by deploy/polarweb/install.sh. Usage: sudo $N account make-owner|demote-owner|recover <email> | role grant|revoke <email> game_admin [--game ID] | audit verify"
  echo 'set -euo pipefail'
  echo '[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }'
  echo 'P=()'
  echo "for f in $ETC/*.cred; do [[ -e \"\$f\" ]] && P+=(-p \"LoadCredentialEncrypted=\$(basename \"\$f\" .cred):\$f\"); done"
  echo "exec systemd-run --quiet --pipe --wait --collect -p User=polarweb -p Group=polarweb -p SupplementaryGroups=polarweb-bot \\"
  echo "  -p StateDirectory=$N -p StateDirectoryMode=0700 -p UMask=0077 -p NoNewPrivileges=yes -p ProtectSystem=strict -p ProtectHome=yes -p PrivateTmp=yes \\"
  echo "  -p CapabilityBoundingSet= \"\${P[@]}\" $JAVA_BIN -XX:+UseSerialGC -Djava.awt.headless=true -jar $OPT/polarweb.jar --config $ETC/config.toml \"\$@\""
} > "$CLI.new"
chmod 0755 "$CLI.new"
mv -f "$CLI.new" "$CLI"

systemctl daemon-reload
systemctl reset-failed "$N" 2>/dev/null || true
systemctl enable "$N" >/dev/null
systemctl restart "$N"
trap - EXIT
sleep 3
systemctl --no-pager --lines=15 status "$N" || true
