#!/usr/bin/env bash
# Assertions for the installer end-to-end CI job (.github/workflows/ci.yml, installer-e2e) on
# Linux and macOS, after a real install through the rendered install.sh:
#   bash deploy/tests/e2e-check.sh PHASE TOKEN_FILE STATE_DIR
# PHASE is one of
#   installed    first install: service registered, files in place, token stored with the
#                right owner and mode, the token in no log
#   updated      second run: as installed, plus polarbot.jar.prev and the stored token file
#                unchanged (its hash is kept in STATE_DIR by the installed phase)
#   uninstalled  --uninstall: service and program files gone, configuration and token kept
#   purged       --uninstall --purge: configuration, token and data gone too
# TOKEN_FILE is the file given to --token-file; it is only ever read by grep -f or hashed,
# never printed or put in an argument. Runs as a user with passwordless sudo.
# bash 3.2 (the macOS /bin/bash): no associative arrays, ${x,,}, mapfile or [[ -v ]].
set -uo pipefail

[[ $# -eq 3 ]] || { echo "usage: e2e-check.sh installed|updated|uninstalled|purged TOKEN_FILE STATE_DIR" >&2; exit 2; }
PHASE="$1" TOKEN_FILE="$2" STATE_DIR="$3"
case "$PHASE" in installed | updated | uninstalled | purged) ;; *) echo "unknown phase: $PHASE" >&2; exit 2 ;; esac
[[ -s "$TOKEN_FILE" ]] || { echo "token file $TOKEN_FILE missing or empty" >&2; exit 2; }
mkdir -p "$STATE_DIR"

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
# check NAME CMD...: the command must succeed.
check() {
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then ok "$name"; else fail "$name"; fi
}
# check_not NAME CMD...: the command must fail.
check_not() {
  local name="$1"
  shift
  if "$@" >/dev/null 2>&1; then fail "$name"; else ok "$name"; fi
}

OS="$(uname -s)"
# owner:group and octal mode of a path (read as root: the parent may be closed to us).
owner_mode() {
  if [[ $OS == Darwin ]]; then sudo stat -f '%Su:%Sg %Lp' "$1"; else sudo stat -c '%U:%G %a' "$1"; fi
}
# expect_owner_mode NAME PATH WANT: owner_mode PATH must print WANT.
expect_owner_mode() {
  local got
  got="$(owner_mode "$2" 2>/dev/null)"
  if [[ "$got" == "$3" ]]; then ok "$1 ($3)"; else fail "$1: want $3, got '${got:-missing}'"; fi
}
sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then sudo sha256sum "$1" | cut -d' ' -f1
  else sudo shasum -a 256 "$1" | cut -d' ' -f1; fi
}
# no_token_in NAME CMD...: CMD (the log source) must succeed and its output must not contain
# the token. Only the verdict is printed, never a matching line.
no_token_in() {
  local name="$1" out rc
  shift
  out="$(mktemp)"
  "$@" > "$out" 2>/dev/null
  rc=$?
  if [[ $rc -ne 0 ]]; then fail "could not read $name (exit $rc)"
  elif grep -qFf "$TOKEN_FILE" "$out"; then fail "token found in log ($name)"
  else ok "token not in $name"; fi
  rm -f "$out"
}
# has_journal UNIT: the journal holds at least one entry for UNIT.
has_journal() {
  [[ -n "$(sudo journalctl --no-pager -q -n 1 -u "$1" 2>/dev/null)" ]]
}
# The stored token file's hash: written by installed, compared by updated.
token_hash() {
  local stored="$1" state="$STATE_DIR/stored-token.sha256" now
  now="$(sha256_of "$stored" 2>/dev/null)"
  [[ -n "$now" ]] || { fail "hash of $stored"; return; }
  if [[ $PHASE == installed ]]; then
    printf '%s\n' "$now" > "$state"
    ok "hash of $stored recorded"
  elif [[ -f "$state" && "$(cat "$state")" == "$now" ]]; then
    ok "$stored unchanged by the update"
  else
    fail "$stored changed by the update (or no hash from the installed phase)"
  fi
}

check_linux() {
  local cred=/etc/polarbot/discord_token.cred
  case "$PHASE" in
    installed | updated)
      check "polarbot.service enabled" systemctl is-enabled polarbot
      check "polarmanager.service enabled" systemctl is-enabled polarmanager
      check "/opt/polarbot/polarbot.jar" test -f /opt/polarbot/polarbot.jar
      check "/opt/polarmanager/polarmanager.jar" test -f /opt/polarmanager/polarmanager.jar
      check "/etc/polarbot/config.toml" test -f /etc/polarbot/config.toml
      check "/etc/polarmanager/config.toml" test -f /etc/polarmanager/config.toml
      check "PolarManager client token credential" sudo test -f /etc/polarmanager/client_polarbot.cred
      check "PolarBot's PolarManager token credential" sudo test -f /etc/polarbot/polarmanager_token.cred
      check "$cred exists" sudo test -f "$cred"
      expect_owner_mode "$cred owner and mode" "$cred" "root:root 600"
      # systemd-creds encrypted: the token must not be readable in it.
      check_not "plain token not in $cred" sudo grep -qaFf "$TOKEN_FILE" "$cred"
      token_hash "$cred"
      no_token_in "journalctl -u polarbot -u polarmanager" sudo journalctl --no-pager -u polarbot -u polarmanager
      if [[ $PHASE == updated ]]; then
        check "journal has entries for polarbot" has_journal polarbot
        check "journal has entries for polarmanager" has_journal polarmanager
        check "/opt/polarbot/polarbot.jar.prev" test -f /opt/polarbot/polarbot.jar.prev
        check "/opt/polarmanager/polarmanager.jar.prev" test -f /opt/polarmanager/polarmanager.jar.prev
      fi
      ;;
    uninstalled)
      check_not "polarbot.service gone" test -e /etc/systemd/system/polarbot.service
      check_not "polarmanager.service gone" test -e /etc/systemd/system/polarmanager.service
      check_not "polarbot not enabled" systemctl is-enabled polarbot
      check_not "polarmanager not enabled" systemctl is-enabled polarmanager
      check_not "/opt/polarbot gone" test -e /opt/polarbot
      check_not "/opt/polarmanager gone" test -e /opt/polarmanager
      check "/etc/polarbot/config.toml kept" test -f /etc/polarbot/config.toml
      check "$cred kept" sudo test -f "$cred"
      check "/etc/polarmanager/config.toml kept" test -f /etc/polarmanager/config.toml
      no_token_in "journalctl -u polarbot -u polarmanager" sudo journalctl --no-pager -u polarbot -u polarmanager
      ;;
    purged)
      check_not "/etc/polarbot gone" sudo test -e /etc/polarbot
      check_not "/etc/polarmanager gone" sudo test -e /etc/polarmanager
      check_not "/var/lib/private/polarbot gone" sudo test -e /var/lib/private/polarbot
      check_not "/var/lib/polarmanager gone" sudo test -e /var/lib/polarmanager
      check_not "/var/backups/polarbot gone" sudo test -e /var/backups/polarbot
      check_not "/opt/polarbot gone" test -e /opt/polarbot
      check_not "polarbot.service gone" test -e /etc/systemd/system/polarbot.service
      ;;
  esac
}

check_mac() {
  local label=net.polarsystems.polarbot
  local plist=/Library/LaunchDaemons/$label.plist
  local opt=/Library/PolarSystems/polarbot
  local jre=/Library/PolarSystems/jre
  local support="/Library/Application Support/PolarSystems/polarbot"
  local creds="$support/credentials"
  local token="$creds/discord_token"
  local logdir=/Library/Logs/PolarSystems
  case "$PHASE" in
    installed | updated)
      check "launchd knows system/$label" sudo launchctl print "system/$label"
      expect_owner_mode "$plist owner and mode" "$plist" "root:wheel 644"
      check "$opt/polarbot.jar" test -f "$opt/polarbot.jar"
      check "$jre/bin/java runs" "$jre/bin/java" -version
      check "$support/config.toml" test -f "$support/config.toml"
      expect_owner_mode "$creds owner and mode" "$creds" "root:_polarbot 750"
      expect_owner_mode "$token owner and mode" "$token" "root:_polarbot 640"
      if [[ "$(sha256_of "$token" 2>/dev/null)" == "$(sha256_of "$TOKEN_FILE")" ]]; then
        ok "stored token matches the token file"
      else
        fail "stored token does not match the token file"
      fi
      token_hash "$token"
      expect_owner_mode "$support/data owner and mode" "$support/data" "_polarbot:_polarbot 700"
      if sudo test -f "$logdir/polarbot.log"; then
        no_token_in "$logdir/polarbot.log" sudo cat "$logdir/polarbot.log"
      elif [[ $PHASE == updated ]]; then
        fail "$logdir/polarbot.log exists (the bot has run since the first install)"
      else
        echo "note $logdir/polarbot.log not written yet"
      fi
      if [[ $PHASE == updated ]]; then
        check "$opt/polarbot.jar.prev" test -f "$opt/polarbot.jar.prev"
      fi
      ;;
    uninstalled)
      check_not "launchd no longer knows system/$label" sudo launchctl print "system/$label"
      check_not "$plist gone" test -e "$plist"
      check_not "$opt gone" test -e "$opt"
      check_not "$jre gone" test -e "$jre"
      check "$support/config.toml kept" test -f "$support/config.toml"
      check "$token kept" sudo test -f "$token"
      if sudo test -f "$logdir/polarbot.log"; then
        no_token_in "$logdir/polarbot.log" sudo cat "$logdir/polarbot.log"
      fi
      ;;
    purged)
      check_not "$support gone" sudo test -e "$support"
      check_not "$logdir gone" sudo test -e "$logdir"
      check_not "user _polarbot gone" dscl . -read /Users/_polarbot
      check_not "group _polarbot gone" dscl . -read /Groups/_polarbot
      check_not "$plist gone" test -e "$plist"
      ;;
  esac
}

echo "== e2e-check $PHASE ($OS)"
case "$OS" in
  Linux) check_linux ;;
  Darwin) check_mac ;;
  *) echo "unsupported OS: $OS" >&2; exit 2 ;;
esac

if [[ $FAILS -ne 0 ]]; then echo "$FAILS failed"; exit 1; fi
echo "all passed"
