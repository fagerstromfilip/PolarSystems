#!/usr/bin/env bash
# Argument handling of the Linux install scripts, without root: every option error must be
# reported before the "run with sudo" check, and nothing here changes the machine.
#   bash deploy/tests/linux-options.sh
set -uo pipefail
[[ $EUID -ne 0 ]] || { echo "run this test as a non-root user" >&2; exit 1; }
cd "$(dirname "$0")/../.." || exit 1

FAILS=0
# expect NAME EXPECTED_TEXT CMD...: the command must exit non-zero and print EXPECTED_TEXT.
expect() {
  local name="$1" want="$2" out rc
  shift 2
  out="$("$@" 2>&1)"; rc=$?
  if [[ $rc -ne 0 && "$out" == *"$want"* ]]; then
    echo "ok   $name"
  else
    echo "FAIL $name (exit $rc, wanted text '$want'): $out"
    FAILS=$((FAILS + 1))
  fi
}
# expect_ok NAME EXPECTED_TEXT CMD...: exit 0 and the text.
expect_ok() {
  local name="$1" want="$2" out rc
  shift 2
  out="$("$@" 2>&1)"; rc=$?
  if [[ $rc -eq 0 && "$out" == *"$want"* ]]; then
    echo "ok   $name"
  else
    echo "FAIL $name (exit $rc, wanted text '$want'): $out"
    FAILS=$((FAILS + 1))
  fi
}

BOT=deploy/install.sh
MGR=deploy/polarmanager/install.sh
DEPS=deploy/linux/deps.sh

expect "bot: unknown argument"            "unknown argument: --bogus" bash "$BOT" --bogus
expect "bot: --purge needs --uninstall"   "--purge needs --uninstall" bash "$BOT" --purge
expect "bot: --token-file needs a path"   "--token-file needs a path" bash "$BOT" --token-file
expect "bot: --token-file with --uninstall" "--token-file cannot be combined with --uninstall" bash "$BOT" --uninstall --token-file /x
expect "bot: --uninstall with --token"    "--uninstall cannot be combined with --token" bash "$BOT" --uninstall --token
expect "bot: root check comes after arguments" "run with sudo" bash "$BOT" --no-oauth
expect "mgr: unknown option"              "unknown option: --bogus" bash "$MGR" --bogus
expect "mgr: --purge needs --uninstall"   "--purge needs --uninstall" bash "$MGR" --purge
expect "mgr: --config-template needs a path" "--config-template needs a path" bash "$MGR" --config-template
expect "mgr: --uninstall with --rotate"   "--uninstall cannot be combined with --rotate" bash "$MGR" --uninstall --rotate x
expect "mgr: root check comes after arguments" "run with sudo" bash "$MGR" --uninstall
expect "deps: unknown option"             "unknown option: --bogus" bash "$DEPS" --bogus
expect "deps: --jre needs a path"         "--jre needs a path" bash "$DEPS" --jre
expect "deps: root check comes after arguments" "run with sudo" bash "$DEPS" --java
expect_ok "deps: --help"                  "Usage" bash "$DEPS" --help
expect_ok "bot: --help"                   "sudo ./deploy/install.sh" bash "$BOT" --help
expect_ok "mgr: --help"                   "--config-template" bash "$MGR" --help

# --uninstall must remove the PolarManager credential drop-in too (a reinstall would not start with it dangling).
if grep -q '50-polarmanager.conf' deploy/install.sh; then echo "ok   bot uninstall removes the polarmanager drop-in"; else echo "FAIL bot uninstall leaves the polarmanager drop-in"; FAILS=$((FAILS + 1)); fi

if [[ $FAILS -ne 0 ]]; then echo "$FAILS failed"; exit 1; fi
echo "all passed"
