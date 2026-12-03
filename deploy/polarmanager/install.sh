#!/usr/bin/env bash
# Install or update PolarManager. Run ON THE SERVER, from the directory that contains the
# built `polarmanager.jar` and the deploy/ folder (~/deploy/polarbot/src, where
# `deploy.sh server rawhide` builds it; see docs/games.md):
#   sudo ./deploy/polarmanager/install.sh                    install/update binary, config,
#                                                            unit, polkit rule; create a
#                                                            token for every client in
#                                                            /etc/polarmanager/config.toml
#                                                            that has none yet
#   sudo ./deploy/polarmanager/install.sh --rotate NAME      also replace NAME's token
#   sudo ./deploy/polarmanager/install.sh --config-template F
#                                                            use F as the first config
#                                                            (only when /etc/polarmanager/
#                                                            config.toml does not exist)
#   sudo ./deploy/polarmanager/install.sh --uninstall [--purge]
#                                                            remove the unit, drop-in,
#                                                            polkit rule and
#                                                            /opt/polarmanager; --purge also
#                                                            /etc/polarmanager, /var/lib/
#                                                            polarmanager, /var/backups/
#                                                            polarmanager and the bot's
#                                                            polarmanager_token.cred
# The client list comes from the config itself (`polarmanager --list-clients --plain`), so the
# manager never starts with a configured client whose token is missing. To add a client, add
# a [[clients]] entry to the config and rerun this script.
# Each token is 32 random bytes as 64 hex characters, encrypted with systemd-creds as
# /etc/polarmanager/<token_credential>.cred (loaded by the unit as that credential) and
# handed to the client WITHOUT being printed:
#   kind bot          -> /etc/polarbot/polarmanager_token.cred (systemd-creds, credential
#                        polarmanager_token)
#   kind polarcraft   -> <WORKDIR of /etc/polar-games/<game>.env>/plugins/PolarBridge/
#                        polarmanager.token (written as polargame, mode 0600)
#   kind polarscript  -> /srv/polar-games/<game>/polarmanager.token (written as polargame,
#                        mode 0600); copied into the addon's CONFIG by the owner
#                        (docs/games.md), and read by polar-game-stop to ask for a save
#   kind web          -> /etc/polarmanager/handoff/<name>.token (below): PolarWeb's token, copied by
#                        the owner into its credentials
#   anything else, or a game whose /srv/polar-games/<game> does not exist yet
#                     -> /etc/polarmanager/handoff/<name>.token (root, 0600): copy it to the
#                        client, then delete it
# The script only prints where each token went.
set -euo pipefail

UNIT_SRC=deploy/polarmanager/polarmanager-jvm.service
NAME_RE='^[a-z0-9][a-z0-9_-]{0,31}$'
CRED_RE='^[a-z0-9_]{1,64}$'
ROTATE=()
CONFIG_TEMPLATE=
TOKENS_ONLY=
UNINSTALL=
PURGE=
while [[ $# -gt 0 ]]; do
  case "$1" in
    --rotate) ROTATE+=("${2:?--rotate needs a client name}"); shift 2 ;;
    --config-template)
      [[ -n "${2:-}" ]] || { echo "--config-template needs a path" >&2; exit 1; }
      CONFIG_TEMPLATE="$2"; shift 2 ;;
    --tokens-only) TOKENS_ONLY=1; shift ;;   # create/deliver the tokens of new clients and restart; jar, unit and config stay
    --uninstall) UNINSTALL=1; shift ;;
    --purge) PURGE=1; shift ;;
    --client)
      echo "--client is gone: add a [[clients]] entry to /etc/polarmanager/config.toml and rerun" >&2
      exit 1 ;;
    -h | --help) sed -n '2,39p' "$0"; exit 0 ;;
    *) echo "unknown option: $1 (see --help)" >&2; exit 1 ;;
  esac
done
[[ -z "$PURGE" || -n "$UNINSTALL" ]] || { echo "--purge needs --uninstall" >&2; exit 1; }
[[ -z "$TOKENS_ONLY" || ( -z "$UNINSTALL" && -f /opt/polarmanager/polarmanager.jar && -f /etc/polarmanager/config.toml ) ]] || { echo "--tokens-only needs an installed PolarManager and cannot be combined with --uninstall" >&2; exit 1; }
if [[ -n "$UNINSTALL" ]]; then
  [[ ${#ROTATE[@]} -eq 0 ]] || { echo "--uninstall cannot be combined with --rotate" >&2; exit 1; }
  [[ -z "$CONFIG_TEMPLATE" ]] || { echo "--uninstall cannot be combined with --config-template" >&2; exit 1; }
fi

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
WRAPPER_MARK="Created by deploy/polarmanager/install.sh"

if [[ -n "$UNINSTALL" ]]; then
  echo "== Removing polarmanager"
  systemctl stop polarmanager 2>/dev/null || true
  systemctl disable polarmanager 2>/dev/null || true
  rm -f /etc/systemd/system/polarmanager.service
  rm -rf /etc/systemd/system/polarmanager.service.d
  rm -f /etc/polkit-1/rules.d/50-polarmanager.rules
  systemctl disable --now polar-game-create.path polar-backup.timer polar-backup-request.path 2>/dev/null || true
  rm -f /etc/systemd/system/polar-backup.service /etc/systemd/system/polar-backup.timer /etc/systemd/system/polar-backup-request.service /etc/systemd/system/polar-backup-request.path /usr/local/lib/polarsystems/polar-backup   # the archives in /var/backups/polarsystems stay
  rm -f /etc/systemd/system/polar-game-create.path /etc/systemd/system/polar-game-create.service /usr/local/lib/polarsystems/polar-game-create
  rm -rf /usr/local/lib/polarsystems/checkout
  rm -rf /opt/polarmanager
  # The command is removed only when this script made it.
  if grep -q "$WRAPPER_MARK" /usr/local/bin/polarmanager 2>/dev/null; then
    rm -f /usr/local/bin/polarmanager /usr/local/lib/polarsystems/instances.sh
    rmdir /usr/local/lib/polarsystems 2>/dev/null || true
  fi
  systemctl daemon-reload
  systemctl reset-failed polarmanager 2>/dev/null || true
  if [[ -n "$PURGE" ]]; then
    rm -rf /etc/polarmanager /var/lib/polarmanager /var/backups/polarmanager
    rm -f /etc/polarbot/polarmanager_token.cred
    rm -f /etc/systemd/system/polarbot*.service.d/50-polarmanager.conf
    rm -f /etc/polarbot-*/polarmanager_token.cred
    systemctl daemon-reload
    # The shared Java runtime goes only when no PolarBot instance remains (this unit is gone already).
    if [[ -z "$(ls /etc/systemd/system/polarbot*.service 2>/dev/null)" ]]; then
      rm -rf /opt/polarsystems/jre /opt/polarsystems/jre.new
      rmdir /opt/polarsystems 2>/dev/null || true
    fi
    echo "   removed the unit, drop-in, polkit rule, /opt/polarmanager, /etc/polarmanager, /var/lib/polarmanager, /var/backups/polarmanager and the bot's token credential"
  else
    echo "   removed the unit, drop-in, polkit rule and /opt/polarmanager; kept /etc/polarmanager, /var/lib/polarmanager and /var/backups/polarmanager (--purge removes them)"
  fi
  exit 0
fi

# Relative --config-template paths are meant relative to where the user ran this.
[[ -z "$CONFIG_TEMPLATE" || "$CONFIG_TEMPLATE" == /* ]] || CONFIG_TEMPLATE="$PWD/$CONFIG_TEMPLATE"
cd "$(dirname "$0")/../.."
# The hub ships as polarmanager.jar (deploy.sh).
[[ -n "$TOKENS_ONLY" || -f ./polarmanager.jar ]] || { echo "./polarmanager.jar not found (deploy.sh ships it next to this deploy/ folder)" >&2; exit 1; }
# The unit and the client list run /usr/bin/java when it is Java 21 or newer, else the JRE that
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
    echo "/usr/bin/java is Java $SYSTEM_JAVA_MAJOR, PolarManager needs 21 or newer (run deploy/linux/deps.sh --java)" >&2
  else
    echo "/usr/bin/java did not report a Java version, PolarManager needs 21 or newer (run deploy/linux/deps.sh --java)" >&2
  fi
  exit 1
fi
[[ -n "$JAVA_BIN" ]] || { echo "/usr/bin/java not found (the unit runs it; apt install openjdk-25-jre-headless or run deploy/linux/deps.sh --java)" >&2; exit 1; }
PM=("$JAVA_BIN" -jar /opt/polarmanager/polarmanager.jar)
[[ -z "$CONFIG_TEMPLATE" || -f "$CONFIG_TEMPLATE" ]] || { echo "config template $CONFIG_TEMPLATE not found" >&2; exit 1; }
command -v systemd-creds >/dev/null || { echo "systemd-creds not found (systemd >= 250 needed)" >&2; exit 1; }
command -v runuser >/dev/null || { echo "runuser not found (util-linux)" >&2; exit 1; }

echo "== User polarmanager"
if ! getent group polarmanager >/dev/null; then
  groupadd --system polarmanager
fi
if ! id polarmanager >/dev/null 2>&1; then
  useradd --system --gid polarmanager --home-dir /nonexistent --no-create-home \
    --shell /usr/sbin/nologin --comment "PolarManager" polarmanager
  echo "   created system user polarmanager"
else
  echo "   polarmanager exists"
fi
getent group systemd-journal >/dev/null || echo "   WARNING: group systemd-journal missing; journal access will fail" >&2

# Database backup before the new binary can migrate it. Rolling back means: stop the unit,
# put polarmanager.jar.prev back, restore this backup (docs/games.md, "Rollback").
DB=/var/lib/polarmanager/polarmanager.db
if [[ -e "$DB" && -z "$TOKENS_ONLY" ]]; then
  STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
  BACKUP_DIR=/var/backups/polarmanager
  echo "== Stopping polarmanager and backing up the database -> $BACKUP_DIR/polarmanager-$STAMP.db"
  systemctl stop polarmanager 2>/dev/null || true
  install -d -m 0700 "$BACKUP_DIR"
  for f in "$DB" "$DB-wal" "$DB-shm"; do
    [[ -e "$f" ]] && cp -a "$f" "$BACKUP_DIR/$(basename "$f" | sed "s/^polarmanager\.db/polarmanager-$STAMP.db/")"
  done
  chmod 0600 "$BACKUP_DIR"/polarmanager-"$STAMP".db*
  # Keep the 10 newest backups.
  # shellcheck disable=SC2012 # the names are ours (polarmanager-<stamp>.db), no odd characters
  ls -1t "$BACKUP_DIR"/polarmanager-*.db 2>/dev/null | tail -n +11 | while read -r old; do
    rm -f "$old" "$old-wal" "$old-shm"
  done
fi

install -d -m 0755 /opt/polarmanager
if [[ -z "$TOKENS_ONLY" ]]; then
  echo "== Jar -> /opt/polarmanager"
  if [[ -e /opt/polarmanager/polarmanager.jar ]]; then
    install -m 0644 /opt/polarmanager/polarmanager.jar /opt/polarmanager/polarmanager.jar.prev
  fi
  install -m 0644 ./polarmanager.jar /opt/polarmanager/polarmanager.jar.new
  mv -f /opt/polarmanager/polarmanager.jar.new /opt/polarmanager/polarmanager.jar
fi

echo "== Command /usr/local/bin/polarmanager"
if [[ -n "$TOKENS_ONLY" ]]; then
  echo "   (--tokens-only: left as it is)"
elif [[ -e /usr/local/bin/polarmanager ]] && ! grep -q "$WRAPPER_MARK" /usr/local/bin/polarmanager 2>/dev/null; then
  echo "   /usr/local/bin/polarmanager exists and was not made by this script; left alone"
else
  install -d -m 0755 /usr/local/bin
  WTMP="$(mktemp /usr/local/bin/.polarmanager.XXXXXX)"
  cat >"$WTMP" <<WRAPPER
#!/bin/sh
# $WRAPPER_MARK (removed by its --uninstall). Runs PolarManager's command line with the Java
# it was installed with. The service itself: systemctl status polarmanager.
JAR=/opt/polarmanager/polarmanager.jar
JAVA=$JAVA_BIN
[ -x "\$JAVA" ] || JAVA=/opt/polarsystems/jre/bin/java
[ -x "\$JAVA" ] || JAVA=/usr/bin/java
CONFIG=/etc/polarmanager/config.toml
case "\${1:-}" in
  "" | -h | --help)
    echo "polarmanager - the PolarSystems hub (game servers, chat relay, moderation, backups)"
    echo "usage: polarmanager --version | --help"
    echo "       polarmanager list | sudo polarmanager start|stop|restart NAME   (the instances PolarInstall installed)"
    echo "       sudo polarmanager update NAME|all   (an instance or a game server: refresh it from its channel; all = everything, one at a time)"
    "\$JAVA" -jar "\$JAR" --help 2>&1 || true   # the jar's own usage: every command it knows
    echo "link, links, unlink, log, server (except list) and backup run as the service user: use sudo."
    echo "The service runs in the background: systemctl status polarmanager, journalctl -u polarmanager."
    echo "Its configuration is /etc/polarmanager/config.toml (readable by root and group polarmanager); changing it needs sudo." ;;
  -V | --version) exec "\$JAVA" -jar "\$JAR" --version ;;
  --list-clients)
    if [ \$# -eq 1 ] && [ ! -r "\$CONFIG" ]; then
      echo "polarmanager: cannot read \$CONFIG; run: sudo polarmanager --list-clients" >&2; exit 1
    fi
    exec "\$JAVA" -jar "\$JAR" "\$@" ;;
  help | manual) exec "\$JAVA" -jar "\$JAR" "\$@" ;;
  list | start | stop | restart | update) exec /usr/local/lib/polarsystems/instances.sh "\$@" ;;
  -*) echo "polarmanager: unknown option \$1 (see polarmanager --help)" >&2; exit 2 ;;
  *)
    # Everything else is the jar's own command line (link, links, unlink, log, server, backup, ...): run as the service user, which owns the links and the database.
    if [ "\$(id -u)" = 0 ]; then
      # server ... --icon FILE: root reads the file (it may be in the caller's private home) and hands a copy to the service user.
      SPOOL=; PREV=; C=\$#
      while [ \$C -gt 0 ]; do
        A="\$1"; O="\$1"; shift; C=\$((C - 1))
        if [ "\$PREV" = --icon ] && [ -f "\$A" ]; then
          [ -n "\$SPOOL" ] || { SPOOL="\$(mktemp -d /tmp/polarmanager-icon.XXXXXX)" || exit 1; trap 'rm -rf "\$SPOOL"' EXIT; trap 'exit 130' INT TERM HUP; }
          # root-owned until the copy is in place (the service user cannot plant a link first), then handed over
          install -m 0600 "\$A" "\$SPOOL/icon" && chown polarmanager "\$SPOOL/icon" "\$SPOOL" && chmod 0700 "\$SPOOL" || exit 1
          A="\$SPOOL/icon"
        fi
        PREV="\$O"; set -- "\$@" "\$A"
      done
      if [ -n "\$SPOOL" ]; then
        runuser -u polarmanager -- "\$JAVA" -jar "\$JAR" "\$@"; exit \$?
      fi
      exec runuser -u polarmanager -- "\$JAVA" -jar "\$JAR" "\$@"
    elif [ "\$(id -un)" = polarmanager ]; then exec "\$JAVA" -jar "\$JAR" "\$@"
    else echo "polarmanager: run it with sudo: sudo polarmanager \$*" >&2; exit 1; fi ;;
esac
WRAPPER
  chmod 0755 "$WTMP"
  mv -f "$WTMP" /usr/local/bin/polarmanager
  install -D -m 0755 deploy/linux/instances.sh /usr/local/lib/polarsystems/instances.sh
  echo "   /usr/local/bin/polarmanager (polarmanager --version, --help)"
fi

echo "== Config -> /etc/polarmanager"
install -d -m 0755 /etc/polarmanager
if [[ ! -e /etc/polarmanager/config.toml ]]; then
  CONFIG_SRC="$CONFIG_TEMPLATE"
  if [[ -z "$CONFIG_SRC" ]]; then
    for c in deploy/polarmanager/config.toml kt/polarmanager/config.example.toml; do
      [[ -e "$c" ]] && { CONFIG_SRC="$c"; break; }
    done
  fi
  [[ -n "$CONFIG_SRC" ]] || { echo "no config template found (kt/polarmanager/config.example.toml)" >&2; exit 1; }
  install -m 0644 "$CONFIG_SRC" /etc/polarmanager/config.toml
  echo "   installed $CONFIG_SRC; review it: sudoedit /etc/polarmanager/config.toml"
else
  echo "   /etc/polarmanager/config.toml exists, leaving it"
fi

echo "== Client tokens"
# The configured clients: name, kind, game ("-" for none), credential. Reading the config
# also validates it, so a broken config stops the install here instead of at service start.
# A 0.7.x jar (an --instance install does not update the manager) has no --plain; its output is the same tab list.
CLIENT_LINES="$("${PM[@]}" --config /etc/polarmanager/config.toml --list-clients --plain 2>/dev/null \
  || "${PM[@]}" --config /etc/polarmanager/config.toml --list-clients)" \
  || { echo "/etc/polarmanager/config.toml is invalid (see above); fix it and rerun" >&2; exit 1; }
declare -A KIND GAME CRED
CLIENTS=()
while IFS=$'\t' read -r name kind game cred; do
  [[ -n "$name" ]] || continue
  [[ "$name" =~ $NAME_RE ]] || { echo "invalid client name '$name'" >&2; exit 1; }
  [[ "$cred" =~ $CRED_RE ]] || { echo "client $name: invalid token_credential '$cred'" >&2; exit 1; }
  [[ "$game" == - || "$game" =~ $NAME_RE ]] || { echo "client $name: invalid game '$game'" >&2; exit 1; }
  CLIENTS+=("$name"); KIND[$name]="$kind"; GAME[$name]="$game"; CRED[$name]="$cred"
done <<<"$CLIENT_LINES"
for r in "${ROTATE[@]}"; do
  [[ -n "${KIND[$r]:-}" ]] || { echo "--rotate $r: not a client in /etc/polarmanager/config.toml" >&2; exit 1; }
done

# Reads one KEY=value from a root-owned env file without executing it.
env_value() {
  local line
  line="$(grep -E "^[[:space:]]*$2=" "$1" 2>/dev/null | tail -n 1)" || true
  line="${line#*=}"
  line="${line%\"}"; line="${line#\"}"
  printf '%s' "$line"
}

# Writes stdin to $1 AS THE USER polargame (umask 077, temp file, atomic rename). Running as
# polargame instead of root means a symlink planted in a directory polargame owns can only
# redirect the write to a file polargame could write anyway: root never writes or chowns
# anything inside a polargame-owned directory. Symlinked directories or destinations are
# refused all the same, so a mistake shows up instead of being followed.
write_as_polargame() {
  # shellcheck disable=SC2016 # expanded by the inner shell
  runuser -u polargame -- bash -c '
    set -euo pipefail
    umask 077
    dest="$1"
    dir="${dest%/*}"
    mkdir -p -- "$dir"
    [[ -d "$dir" && ! -L "$dir" ]] || { echo "$dir is not a plain directory; refusing" >&2; exit 1; }
    [[ ! -L "$dest" ]] || { echo "$dest is a symlink; refusing" >&2; exit 1; }
    tmp="$(mktemp -- "$dir/.polarmanager.token.XXXXXX")"
    trap "rm -f -- \"\$tmp\"" EXIT
    cat >"$tmp"
    chmod 0600 -- "$tmp"
    mv -fT -- "$tmp" "$dest"
    trap - EXIT
  ' polar-token-write "$1"
}

# Where a game client's token goes; fails if its server directory does not exist yet.
game_token_path() {
  local kind="$1" game="$2" base workdir
  base="/srv/polar-games/$game"
  [[ -d "$base" && ! -L "$base" ]] || return 1
  case "$kind" in
    polarcraft)
      workdir="$(env_value "/etc/polar-games/$game.env" WORKDIR)"
      workdir="$(realpath -m -- "${workdir:-$base}")"
      [[ "$workdir" == "$base" || "$workdir" == "$base/"* ]] || return 1
      printf '%s' "$workdir/plugins/PolarBridge/polarmanager.token" ;;
    polarscript) printf '%s' "$base/polarmanager.token" ;;
    *) return 1 ;;
  esac
}

# Hands the token to its client. Reads the token on stdin, so it never appears in argv
# (visible in ps) or in this script's output.
deliver() {
  local name="$1" dest
  local kind="${KIND[$name]}" game="${GAME[$name]}"
  if [[ "$kind" == bot ]]; then
    # The client "polarbot" is the bot in /etc/polarbot; "polarbot-<instance>" is that instance's bot (/etc/polarbot-<instance>).
    local botetc=/etc/$name
    # A bot client named polarbot or polarbot-<instance> is that bot; any other `*-testing` belongs to the testing bot.
    if [[ "$name" =~ ^polarbot(-[a-z0-9]+)?$ ]]; then :
    elif [[ "$name" == *-testing ]]; then botetc=/etc/polarbot-testing
    else echo "bot client '$name': a bot client must be called polarbot or polarbot-<instance> (or end in -testing)" >&2; exit 1; fi
    install -d -m 0755 "$botetc"
    systemd-creds encrypt --name=polarmanager_token - "$botetc/polarmanager_token.cred"
    chmod 0600 "$botetc/polarmanager_token.cred"
    echo "   $name: $botetc/polarmanager_token.cred (systemd-creds, credential polarmanager_token)"
  elif [[ "$game" != - ]] && id polargame >/dev/null 2>&1 \
    && dest="$(game_token_path "$kind" "$game")"; then
    write_as_polargame "$dest"
    echo "   $name: $dest (polargame, 0600)"
  else
    install -d -m 0700 /etc/polarmanager/handoff
    ( umask 077; cat >"/etc/polarmanager/handoff/$name.token" )
    echo "   $name: /etc/polarmanager/handoff/$name.token (root, 0600) - copy it to the client, then delete it"
  fi
}

for name in "${CLIENTS[@]}"; do
  cred="/etc/polarmanager/${CRED[$name]}.cred"
  rotate=0
  for r in "${ROTATE[@]}"; do [[ "$r" == "$name" ]] && rotate=1; done
  if [[ -e "$cred" && $rotate -eq 0 ]]; then
    echo "   $name: token exists"
    continue
  fi
  # 32 random bytes as 64 hex characters, held only in this shell variable.
  TOKEN="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
  [[ ${#TOKEN} -eq 64 ]] || { echo "token generation failed" >&2; exit 1; }
  printf '%s' "$TOKEN" | systemd-creds encrypt --name="${CRED[$name]}" - "$cred.new"
  chmod 0600 "$cred.new"
  printf '%s' "$TOKEN" | deliver "$name"
  mv -f "$cred.new" "$cred"
  unset TOKEN
  if [[ $rotate -eq 1 ]]; then
    echo "   $name: token rotated; restart that client so it uses the new one"
  fi
done

echo "== Credentials drop-in"
DROPIN_DIR=/etc/systemd/system/polarmanager.service.d
install -d -m 0755 "$DROPIN_DIR"
{
  echo "# Generated by deploy/polarmanager/install.sh; rerun it instead of editing."
  echo "[Service]"
  for f in /etc/polarmanager/*.cred; do
    [[ -e "$f" ]] || continue
    echo "LoadCredentialEncrypted=$(basename "$f" .cred):$f"
  done
  # RCON passwords of the Minecraft servers (root-only plain files written by
  # install-paper.sh; systemd copies them into the manager's private credentials directory).
  if [[ -d /etc/polar-games/secrets ]]; then
    for f in /etc/polar-games/secrets/*.rcon; do
      [[ -e "$f" ]] || continue
      echo "LoadCredential=rcon_$(basename "$f" .rcon):$f"
    done
  fi
} >"$DROPIN_DIR/50-credentials.conf.new"
chmod 0644 "$DROPIN_DIR/50-credentials.conf.new"
mv -f "$DROPIN_DIR/50-credentials.conf.new" "$DROPIN_DIR/50-credentials.conf"
echo "   $DROPIN_DIR/50-credentials.conf"

# The bot reads the token it was given as the credential `polarmanager_token` (only where the credential exists, so
# bots without a manager keep starting). It connects once `[manager] url` is set in its config.
# Every bot unit (polarbot, polarbot-testing, polarbot-<instance>) loads ITS OWN token: /etc/<unit>/polarmanager_token.cred.
# The original testing bot, which has no client of its own, keeps loading the default bot's (as it always did).
for unit in /etc/systemd/system/polarbot*.service; do
  [[ -e "$unit" ]] || continue
  u="$(basename "$unit" .service)"
  [[ "$u" =~ ^polarbot(-[a-z0-9]+)?$ ]] || continue
  cred="/etc/$u/polarmanager_token.cred"
  [[ -e "$cred" ]] || { [[ "$u" == polarbot-testing && -e /etc/polarbot/polarmanager_token.cred ]] && cred=/etc/polarbot/polarmanager_token.cred; }
  [[ -e "$cred" ]] || continue
  install -d -m 0755 "/etc/systemd/system/$u.service.d"
  printf '# Generated by deploy/polarmanager/install.sh.\n[Service]\nLoadCredentialEncrypted=polarmanager_token:%s\n' "$cred" >"/etc/systemd/system/$u.service.d/50-polarmanager.conf"
  echo "   $u: token credential added (restart it; set [manager] url in its config)"
done

echo "== polkit rule (start/stop/restart of polar-game@*.service only)"
if [[ ! -d /etc/polkit-1/rules.d ]] && ! command -v pkaction >/dev/null; then
  echo "   WARNING: polkit is not installed (sudo apt install polkitd); PolarManager cannot control game servers until it is" >&2
fi
install -d -m 0755 /etc/polkit-1/rules.d
install -m 0644 deploy/polarmanager/50-polarmanager.rules /etc/polkit-1/rules.d/50-polarmanager.rules
# polkitd watches rules.d and reloads by itself.

echo "== systemd unit"
if [[ -n "$TOKENS_ONLY" ]]; then
  echo "   (--tokens-only: the unit stays as it is)"
elif [[ "$JAVA_BIN" == /usr/bin/java ]]; then
  install -m 0644 "$UNIT_SRC" /etc/systemd/system/polarmanager.service
else
  # Point the unit at the bundled JRE (deploy/linux/deps.sh --jre).
  sed "s#^ExecStart=/usr/bin/java #ExecStart=$JAVA_BIN #" "$UNIT_SRC" >/etc/systemd/system/polarmanager.service.new
  chmod 0644 /etc/systemd/system/polarmanager.service.new
  mv -f /etc/systemd/system/polarmanager.service.new /etc/systemd/system/polarmanager.service
fi
systemctl daemon-reload
systemctl reset-failed polarmanager 2>/dev/null || true
systemctl enable polarmanager >/dev/null
systemctl restart polarmanager
sleep 3
systemctl --no-pager --lines=15 status polarmanager || true

if [[ -z "$TOKENS_ONLY" && -f deploy/games/install-create-helper.sh ]]; then
  echo "== Root helper for creating game servers (polarmanager server create)"
  bash deploy/games/install-create-helper.sh
fi

if [[ -z "$TOKENS_ONLY" && -f deploy/polarmanager/install-backup-helper.sh ]]; then
  echo "== Daily backups (polarmanager backup now|list|restore)"
  bash deploy/polarmanager/install-backup-helper.sh
fi
