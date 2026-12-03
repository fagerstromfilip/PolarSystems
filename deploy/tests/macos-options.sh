#!/usr/bin/env bash
# Argument handling of deploy/macos/install.sh, without root: every option error must be
# reported before the "run with sudo" check, and nothing here changes the machine.
#   bash deploy/tests/macos-options.sh   (runs on Linux too: it never gets past the root check)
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

MAC=deploy/macos/install.sh

expect "unknown argument"                "unknown argument: --bogus" bash "$MAC" --bogus
expect "--purge needs --uninstall"       "--purge needs --uninstall" bash "$MAC" --purge
expect "--jre needs a path"              "--jre needs a path" bash "$MAC" --jre
expect "--token-file needs a path"       "--token-file needs a path" bash "$MAC" --token-file
expect "--token-file with --uninstall"   "--token-file cannot be combined with --uninstall" bash "$MAC" --uninstall --token-file /x
expect "--jre with --uninstall"          "--jre cannot be combined with --uninstall" bash "$MAC" --uninstall --jre /x
expect "--uninstall with --token"        "--uninstall cannot be combined with --token" bash "$MAC" --uninstall --token
expect "root check after arguments (install)"   "run with sudo" bash "$MAC" --jre /nonexistent --token-file /nonexistent
expect "root check after arguments (uninstall)" "run with sudo" bash "$MAC" --uninstall --purge
expect_ok "--help"                       "sudo ./deploy/macos/install.sh --jre DIR" bash "$MAC" --help

if [[ $FAILS -ne 0 ]]; then echo "$FAILS failed"; exit 1; fi
echo "all passed"
