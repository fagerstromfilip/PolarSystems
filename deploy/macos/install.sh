#!/bin/bash
# Install or update PolarBot on macOS as a LaunchDaemon running as the hidden user
# _polarbot. Run from the staging directory that holds polarbot.jar next to deploy/
# (PolarInstall lays it out like that):
#   sudo ./deploy/macos/install.sh --jre DIR
#                         install/update the JRE, jar, config and LaunchDaemon. DIR is a
#                         Temurin JRE root (with Contents/Home/bin/java) or a java.home
#                         (with bin/java); it is copied to /Library/PolarSystems/jre.
#                         Without --jre an installed /Library/PolarSystems/jre is kept.
#   sudo ./deploy/macos/install.sh --token
#                         also (re)set the Discord token
#   sudo ./deploy/macos/install.sh --token-file F
#                         set the Discord token from the file F (one line) instead of
#                         the prompt (implies --token)
#   sudo ./deploy/macos/install.sh --uninstall [--purge]
#                         stop and remove the LaunchDaemon, /Library/PolarSystems/polarbot
#                         and the JRE; --purge also removes the config, token, database
#                         and backups (/Library/Application Support/PolarSystems/polarbot),
#                         the logs (/Library/Logs/PolarSystems) and the _polarbot user/group
# The token is read with a hidden prompt (or from the file) and stored, never echoed, as
# credentials/discord_token (root:_polarbot 0640). It is not encrypted at rest.
# bash 3.2 (the macOS /bin/bash): no associative arrays, ${x,,}, mapfile or [[ -v ]].
set -euo pipefail

LABEL=net.polarsystems.polarbot
SVC_USER=_polarbot
PS_DIR=/Library/PolarSystems
JRE_DIR=$PS_DIR/jre
JAVA=$JRE_DIR/bin/java
OPT=$PS_DIR/polarbot
SUPPORT_PARENT="/Library/Application Support/PolarSystems"
SUPPORT="$SUPPORT_PARENT/polarbot"
CRED_DIR="$SUPPORT/credentials"
DATA_DIR="$SUPPORT/data"
BACKUP_DIR="$SUPPORT/backups"
LOG_DIR=/Library/Logs/PolarSystems
PLIST=/Library/LaunchDaemons/$LABEL.plist

JRE_ARG=
TOKEN_FILE=
SET_TOKEN=
UNINSTALL=
PURGE=
while [[ $# -gt 0 ]]; do
  case "$1" in
    --jre)
      [[ -n "${2:-}" ]] || { echo "--jre needs a path" >&2; exit 1; }
      JRE_ARG="$2"; shift 2 ;;
    --token) SET_TOKEN=1; shift ;;
    --token-file)
      [[ -n "${2:-}" ]] || { echo "--token-file needs a path" >&2; exit 1; }
      TOKEN_FILE="$2"; shift 2 ;;
    --uninstall) UNINSTALL=1; shift ;;
    --purge) PURGE=1; shift ;;
    -h | --help) sed -n '2,21p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 1 ;;
  esac
done
[[ -z "$PURGE" || -n "$UNINSTALL" ]] || { echo "--purge needs --uninstall" >&2; exit 1; }
if [[ -n "$UNINSTALL" ]]; then
  [[ -z "$SET_TOKEN" ]] || { echo "--uninstall cannot be combined with --token" >&2; exit 1; }
  [[ -z "$TOKEN_FILE" ]] || { echo "--token-file cannot be combined with --uninstall" >&2; exit 1; }
  [[ -z "$JRE_ARG" ]] || { echo "--jre cannot be combined with --uninstall" >&2; exit 1; }
fi

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
[[ "$(uname -s)" == Darwin ]] || { echo "this script is for macOS (on Linux use deploy/install.sh)" >&2; exit 1; }
for cmd in dscl launchctl ditto; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "$cmd not found (it is part of macOS)" >&2; exit 1; }
done

# Waits until launchd no longer knows the service (bootout returns before the job is gone).
stop_daemon() {
  launchctl bootout "system/$LABEL" 2>/dev/null || true
  local i=0
  while launchctl print "system/$LABEL" >/dev/null 2>&1 && [[ $i -lt 20 ]]; do
    sleep 1; i=$((i + 1))
  done
}

if [[ -n "$UNINSTALL" ]]; then
  echo "== Removing PolarBot"
  stop_daemon
  rm -f "$PLIST"
  rm -rf -- "$OPT" "$JRE_DIR" "$JRE_DIR.new" "$JRE_DIR.old"
  rmdir "$PS_DIR" 2>/dev/null || true
  if [[ -n "$PURGE" ]]; then
    rm -rf -- "$SUPPORT" "$LOG_DIR"
    rmdir "$SUPPORT_PARENT" 2>/dev/null || true
    if dscl . -read "/Users/$SVC_USER" >/dev/null 2>&1; then dscl . -delete "/Users/$SVC_USER"; fi
    if dscl . -read "/Groups/$SVC_USER" >/dev/null 2>&1; then dscl . -delete "/Groups/$SVC_USER"; fi
    echo "   removed $PLIST, $OPT, $JRE_DIR, $SUPPORT, $LOG_DIR and the user $SVC_USER"
  else
    echo "   removed $PLIST, $OPT and $JRE_DIR; kept $SUPPORT, $LOG_DIR and the user $SVC_USER (--purge removes them)"
  fi
  exit 0
fi

# Paths given on the command line are relative to the caller's directory, not the stage.
if [[ -n "$TOKEN_FILE" ]]; then
  [[ "$TOKEN_FILE" == /* ]] || TOKEN_FILE="$PWD/$TOKEN_FILE"
  [[ -f "$TOKEN_FILE" && -r "$TOKEN_FILE" ]] || { echo "token file $TOKEN_FILE not found or not readable" >&2; exit 1; }
fi
JRE_HOME_SRC=
if [[ -n "$JRE_ARG" ]]; then
  [[ -d "$JRE_ARG" ]] || { echo "--jre: $JRE_ARG is not a directory" >&2; exit 1; }
  JRE_ARG="$(cd "$JRE_ARG" && pwd -P)"
  if [[ -x "$JRE_ARG/Contents/Home/bin/java" ]]; then
    JRE_HOME_SRC="$JRE_ARG/Contents/Home"
  elif [[ -x "$JRE_ARG/bin/java" ]]; then
    JRE_HOME_SRC="$JRE_ARG"
  else
    echo "--jre: no Contents/Home/bin/java or bin/java in $JRE_ARG" >&2; exit 1
  fi
  # Already the installed JRE (e.g. --jre /Library/PolarSystems/jre): nothing to copy.
  if [[ -d "$JRE_DIR" && "$JRE_HOME_SRC" == "$(cd "$JRE_DIR" && pwd -P)" ]]; then
    JRE_HOME_SRC=
  fi
elif [[ ! -x "$JAVA" ]]; then
  echo "no JRE: $JAVA not found; pass --jre DIR (a Temurin JRE root or a java.home)" >&2; exit 1
fi

cd "$(dirname "$0")/../.."
[[ -f ./polarbot.jar ]] || { echo "./polarbot.jar not found (it belongs next to the deploy/ folder)" >&2; exit 1; }
PLIST_SRC=deploy/macos/$LABEL.plist
CONFIG_SRC=deploy/macos/config.toml
[[ -f "$PLIST_SRC" && -f "$CONFIG_SRC" ]] || { echo "$PLIST_SRC or $CONFIG_SRC missing" >&2; exit 1; }

# The first free id in 400-499 that is neither a user's UniqueID nor a group's PrimaryGroupID.
free_id() {
  local used i
  used=" $( { dscl . -list /Users UniqueID; dscl . -list /Groups PrimaryGroupID; } | awk '{print $NF}' | tr '\n' ' ') "
  i=400
  while [[ $i -le 499 ]]; do
    case "$used" in *" $i "*) ;; *) echo "$i"; return 0 ;; esac
    i=$((i + 1))
  done
  echo "no free id in 400-499 for $SVC_USER" >&2
  return 1
}
# The value of one attribute of a dscl record, empty when the record or attribute is missing.
dscl_attr() {
  { dscl . -read "$1" "$2" 2>/dev/null || true; } | awk -v k="$2:" '$1 == k {print $2; exit}'
}

echo "== User $SVC_USER"
GID="$(dscl_attr "/Groups/$SVC_USER" PrimaryGroupID)"
if [[ -z "$GID" ]]; then
  GID="$(free_id)"
  dscl . -create "/Groups/$SVC_USER"
  dscl . -create "/Groups/$SVC_USER" PrimaryGroupID "$GID"
  echo "   created group $SVC_USER ($GID)"
fi
dscl . -create "/Groups/$SVC_USER" RealName "PolarBot"
dscl . -create "/Groups/$SVC_USER" Password '*'
USER_ID="$(dscl_attr "/Users/$SVC_USER" UniqueID)"
if [[ -z "$USER_ID" ]]; then
  # The same number as the group when no user has it, else the next free one.
  UIDS=" $(dscl . -list /Users UniqueID | awk '{print $NF}' | tr '\n' ' ') "
  case "$UIDS" in
    *" $GID "*) USER_ID="$(free_id)" ;;
    *) USER_ID="$GID" ;;
  esac
  dscl . -create "/Users/$SVC_USER"
  dscl . -create "/Users/$SVC_USER" UniqueID "$USER_ID"
  echo "   created user $SVC_USER ($USER_ID)"
fi
dscl . -create "/Users/$SVC_USER" PrimaryGroupID "$GID"
dscl . -create "/Users/$SVC_USER" UserShell /usr/bin/false
dscl . -create "/Users/$SVC_USER" NFSHomeDirectory /var/empty
dscl . -create "/Users/$SVC_USER" RealName "PolarBot"
dscl . -create "/Users/$SVC_USER" Password '*'
dscl . -create "/Users/$SVC_USER" IsHidden 1

# Temp files that may hold the token or a half-written plist; removed on any exit.
TOKEN_TMP=
PLIST_TMP=
trap 'rm -f -- ${TOKEN_TMP:+"$TOKEN_TMP"} ${PLIST_TMP:+"$PLIST_TMP"}' EXIT
BACKUP=
# fail_stopped MSG: the daemon is stopped at this point; say how to get the old version back.
fail_stopped() {
  echo "$1" >&2
  echo "   PolarBot is stopped. To go back to the previous version:" >&2
  if [[ -f "$OPT/polarbot.jar.prev" ]]; then
    echo "     sudo cp '$OPT/polarbot.jar.prev' '$OPT/polarbot.jar'" >&2
  fi
  if [[ -n "$BACKUP" ]]; then
    echo "     restore the database from $BACKUP (owner $SVC_USER)" >&2
  fi
  echo "     sudo launchctl bootstrap system $PLIST   (log: $LOG_DIR/polarbot.log)" >&2
  exit 1
}

echo "== Stopping $LABEL"
stop_daemon

# Database backup before the new jar can migrate it. Rolling back means: bootout,
# put polarbot.jar.prev back, restore this backup, bootstrap.
DB="$DATA_DIR/polarbot.db"
if [[ -f "$DB" && ! -L "$DB" ]]; then
  STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
  BACKUP="$BACKUP_DIR/polarbot-$STAMP.db"
  echo "== Backing up the database -> $BACKUP"
  install -d -m 0700 "$BACKUP_DIR"
  # The daemon is stopped, so the WAL has been checkpointed or is copied alongside.
  # The data directory belongs to _polarbot: only regular files, never a link.
  for f in "$DB" "$DB-wal" "$DB-shm"; do
    if [[ -f "$f" && ! -L "$f" ]]; then cp -p "$f" "$BACKUP_DIR/$(basename "$f" | sed "s/^polarbot\.db/polarbot-$STAMP.db/")"; fi
  done
  chmod 0600 "$BACKUP_DIR"/polarbot-"$STAMP".db*
  # Keep the 10 newest backups.
  # shellcheck disable=SC2012 # the names are ours (polarbot-<stamp>.db), no odd characters
  ls -1t "$BACKUP_DIR"/polarbot-*.db 2>/dev/null | tail -n +11 | while read -r old; do
    rm -f "$old" "$old-wal" "$old-shm"
  done
fi

install -d -m 0755 "$PS_DIR"
if [[ -n "$JRE_HOME_SRC" ]]; then
  echo "== JRE $JRE_HOME_SRC -> $JRE_DIR"
  rm -rf -- "$JRE_DIR.new" "$JRE_DIR.old"
  ditto "$JRE_HOME_SRC" "$JRE_DIR.new"
  chown -R root:wheel "$JRE_DIR.new"
  chmod -R go-w "$JRE_DIR.new"
  # A JRE unpacked from a download may carry the quarantine flag; launchd cannot answer Gatekeeper.
  xattr -dr com.apple.quarantine "$JRE_DIR.new" 2>/dev/null || true
  if [[ -e "$JRE_DIR" ]]; then mv "$JRE_DIR" "$JRE_DIR.old"; fi
  mv "$JRE_DIR.new" "$JRE_DIR"
  # The previous JRE stays as jre.old until the new one is known to run.
  if ! "$JAVA" -version >/dev/null 2>&1; then
    rm -rf -- "$JRE_DIR"
    if [[ -e "$JRE_DIR.old" ]]; then mv "$JRE_DIR.old" "$JRE_DIR"; fi
    fail_stopped "the new JRE ($JAVA) does not run; the previous JRE (if any) was put back"
  fi
  rm -rf -- "$JRE_DIR.old"
else
  echo "== JRE: keeping $JRE_DIR"
  "$JAVA" -version >/dev/null 2>&1 || fail_stopped "$JAVA does not run; pass --jre DIR"
fi

echo "== Jar -> $OPT"
install -d -m 0755 "$OPT"
if [[ -f "$OPT/polarbot.jar" ]]; then install -m 0644 "$OPT/polarbot.jar" "$OPT/polarbot.jar.prev"; fi
install -m 0644 ./polarbot.jar "$OPT/polarbot.jar.new"
mv -f "$OPT/polarbot.jar.new" "$OPT/polarbot.jar"

echo "== Config -> $SUPPORT"
install -d -m 0755 "$SUPPORT_PARENT" "$SUPPORT"
if [[ ! -e "$SUPPORT/config.toml" ]]; then
  install -m 0644 "$CONFIG_SRC" "$SUPPORT/config.toml"
else
  echo "   $SUPPORT/config.toml exists, leaving it"
fi
for d in "$DATA_DIR" "$CRED_DIR" "$LOG_DIR"; do
  [[ ! -L "$d" ]] || { echo "$d is a symbolic link; remove it and run again" >&2; exit 1; }
done
mkdir -p "$DATA_DIR" "$CRED_DIR" "$LOG_DIR"
# Only the directories themselves change owner, never what is in them: _polarbot can
# put links (hard or symbolic) to other files there, and root must not chown those.
chown "$SVC_USER:$SVC_USER" "$DATA_DIR"
chmod 0700 "$DATA_DIR"
# launchd opens the log as _polarbot, so the log directory belongs to it.
chown "$SVC_USER:$SVC_USER" "$LOG_DIR"
chmod 0755 "$LOG_DIR"
# The credentials belong to root and are only readable by the group _polarbot, so the
# service account cannot replace the token or plant links next to it.
chown root:"$SVC_USER" "$CRED_DIR"
chmod 0750 "$CRED_DIR"

TOKEN_DEST="$CRED_DIR/discord_token"
[[ ! -d "$TOKEN_DEST" || -L "$TOKEN_DEST" ]] || { echo "$TOKEN_DEST is a directory; remove it and run again" >&2; exit 1; }
# An explicit --token-file always sets the token (as --token does).
if [[ -n "$SET_TOKEN" || -n "$TOKEN_FILE" || ! -e "$TOKEN_DEST" ]]; then
  if [[ -n "$TOKEN_FILE" ]]; then
    echo "== Discord bot token (from $TOKEN_FILE)"
    # The whole file minus one trailing newline (and the CR before it); never echoed.
    TOKEN="$(cat -- "$TOKEN_FILE"; printf x)"
    TOKEN="${TOKEN%x}"
    TOKEN="${TOKEN%$'\n'}"
    TOKEN="${TOKEN%$'\r'}"
    [[ "$TOKEN" != *$'\n'* && "$TOKEN" != *$'\r'* ]] || { echo "token file must contain only the token" >&2; exit 1; }
    [[ -n "$TOKEN" ]] || { echo "empty token in $TOKEN_FILE" >&2; exit 1; }
  else
    echo "== Discord bot token (input hidden, paste then Enter)"
    read -rsp "Token: " TOKEN || { echo; echo "no token entered" >&2; exit 1; }
    echo
    [[ -n "$TOKEN" ]] || { echo "empty token" >&2; exit 1; }
  fi
  # A new file in the root-owned directory, renamed over the old entry (a link there is
  # replaced, never followed). printf is a builtin: the token is in no argv. No newline.
  TOKEN_TMP="$(umask 077; mktemp "$CRED_DIR/.discord_token.XXXXXX")"
  (umask 077; printf '%s' "$TOKEN" > "$TOKEN_TMP")
  unset TOKEN
  chown root:"$SVC_USER" "$TOKEN_TMP"
  chmod 0640 "$TOKEN_TMP"
  mv -f "$TOKEN_TMP" "$TOKEN_DEST"
  TOKEN_TMP=
  echo "   stored in $TOKEN_DEST (root:$SVC_USER 0640)"
else
  # Kept as it is: an existing entry is not chowned or chmodded, since an older install
  # had this directory owned by _polarbot. Its owner must already be root.
  if [[ -L "$TOKEN_DEST" || ! -f "$TOKEN_DEST" || "$(stat -f %u "$TOKEN_DEST")" != 0 ]]; then
    echo "$TOKEN_DEST is not a root-owned file; set the token again with --token or --token-file" >&2
    exit 1
  fi
  echo "   keeping the stored token in $TOKEN_DEST"
fi

echo "== LaunchDaemon $PLIST"
PLIST_TMP="$(mktemp)"
# '|' cannot occur in these paths (they are fixed above).
sed -e "s|@JAVA@|$JAVA|g" -e "s|@HOME@|$SUPPORT|g" "$PLIST_SRC" > "$PLIST_TMP"
if command -v plutil >/dev/null 2>&1; then
  plutil -lint "$PLIST_TMP" >/dev/null || fail_stopped "rendered plist is invalid"
fi
# launchd refuses a daemon plist not owned by root:wheel or writable by others.
install -m 0644 -o root -g wheel "$PLIST_TMP" "$PLIST"
rm -f "$PLIST_TMP"
PLIST_TMP=
# KeepAlive {SuccessfulExit: false} restarts after every non-zero exit, exit 78 (a
# configuration error) included: launchd has no RestartPreventExitStatus. ThrottleInterval
# 30 limits that to one start every 30 s; the log says what to fix.
launchctl enable "system/$LABEL"
launchctl bootstrap system "$PLIST" || fail_stopped "launchctl bootstrap system $PLIST failed"
sleep 3
launchctl print "system/$LABEL" | head -n 15 || true

echo
echo "== Done. Config: $SUPPORT/config.toml, data: $DATA_DIR, log: $LOG_DIR/polarbot.log"
echo "   restart: sudo launchctl kickstart -k system/$LABEL"
