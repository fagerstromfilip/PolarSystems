#!/usr/bin/env bash
# Tests deploy/games/polar-game-create (the root helper behind `server create`) without root, systemd or a network:
# fake install scripts and systemctl record their arguments. Hostile request files must never reach them.
#   bash deploy/tests/create-helper.sh
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
HELPER="$HERE/../games/polar-game-create"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
FAILS=0
ME="$(id -un)"

# A fake checkout: the scripts only log how they were called; instances.sh says port 25570 is taken.
mkdir -p "$T/root/deploy/games" "$T/root/deploy/linux" "$T/bin"
for s in install-paper install-polarbridge register-game; do
  printf '#!/usr/bin/env bash\necho "%s $*" >>"%s/calls"\n[[ -z ${FAIL_AT:-} || ${FAIL_AT} != %s ]]\n' "$s" "$T" "$s" >"$T/root/deploy/games/$s.sh"
done
printf '#!/usr/bin/env bash\nif [[ $1 == port ]]; then [[ $2 == 25570 ]] && echo 25571 || echo "$2"; else echo "instances $*" >>"%s/calls"; fi\n' "$T" >"$T/root/deploy/linux/instances.sh"
printf '#!/usr/bin/env bash\necho "systemctl $*" >>"%s/calls"\n' "$T" >"$T/bin/systemctl"; chmod +x "$T/bin/systemctl"
touch "$T/root/PolarBridge-bukkit.jar"

run() { # run the helper once over whatever is in the spool
  PATH="$T/bin:$PATH" POLAR_CREATE_TEST=1 POLAR_CREATE_OWNER="$ME" POLAR_CREATE_SPOOL="$T/spool" POLAR_CREATE_STATUS="$T/status" \
    POLAR_CHECKOUT="$T/root" POLAR_MANAGER_CONFIG="$T/etc/config.toml" POLAR_GAMES_DIR="$T/games" POLAR_GAMES_ENV="$T/env" \
    POLAR_CREATE_STATE="$T/state" POLAR_BACKUP_HELPER="$T/backup" POLAR_GAME_APPLY="$T/apply" POLAR_PM="$T/pm" POLAR_INSTANCES="$T/instances" \
    POLAR_DROPIN_DIR="$T/dropins" \
    bash "$HELPER" >"$T/out" 2>&1
}
reset() { chmod -R u+w "$T/spool" 2>/dev/null; rm -rf "$T/spool" "$T/status" "$T/games" "$T/env" "$T/calls" "$T/state" "$T/etc" "$T/dropins" "$T/instances" "$T/pwned"; mkdir -p "$T/spool" "$T/games" "$T/env" "$T/etc" "$T/dropins"; : >"$T/etc/config.toml"; }
req() { printf '%s\n' "id=mc2" "type=paper" "version=latest" "memory_gb=4" "port=auto" "eula=accepted" "actor=alice" "$@" >"$T/spool/mc2.req"; }
check() { # name, want-status-prefix, calls expected (yes|no)
  local got; got="$(cat "$T/status/mc2.status" 2>/dev/null || echo none)"
  if [[ $got != "$2"* ]] || { [[ $3 == yes ]] && [[ ! -s $T/calls ]]; } || { [[ $3 == no ]] && [[ -s $T/calls ]]; } || [[ -e $T/spool/mc2.req ]]; then
    echo "FAIL $1: status '$got', calls: $(tr '\n' '|' <"$T/calls" 2>/dev/null)"; FAILS=$((FAILS + 1))
  else echo "ok   $1"; fi
}

reset; req; run; check "valid request" done yes
want='install-paper --id mc2 --heap 4G --port auto --accept-eula --no-start|install-polarbridge mc2 '"$T"'/root/PolarBridge-bukkit.jar|register-game minecraft --id mc2|systemctl enable polar-game@mc2|systemctl start polar-game@mc2|'
[[ "$(tr '\n' '|' <"$T/calls")" == "$want" ]] && echo "ok   fixed argv in order" || { echo "FAIL argv: $(tr '\n' '|' <"$T/calls")"; FAILS=$((FAILS + 1)); }

reset; req; sed -i 's/^port=auto/port=25580/; s/^version=latest/version=1.21.4/' "$T/spool/mc2.req"; run; check "explicit port + version" done yes
grep -q 'install-paper --id mc2 --heap 4G --port 25580 --accept-eula --no-start --rcon-port 25590 --paper-version 1.21.4' "$T/calls" || { echo "FAIL explicit args: $(head -1 "$T/calls")"; FAILS=$((FAILS + 1)); }

reset; req; sed -i '/^eula=/d' "$T/spool/mc2.req"; run; check "no EULA is refused" "failed" no
reset; req; sed -i 's/^version=.*/version=1.2;touch \/tmp\/pwned/' "$T/spool/mc2.req"; run; check "shell metacharacters in version" "failed" no
reset; req; sed -i 's/^memory_gb=.*/memory_gb=4 --jar \/etc\/shadow/' "$T/spool/mc2.req"; run; check "argument injection in memory" "failed" no
reset; req; sed -i 's/^memory_gb=.*/memory_gb=99/' "$T/spool/mc2.req"; run; check "memory out of range" "failed" no
reset; req; sed -i 's/^port=.*/port=02000/' "$T/spool/mc2.req"; run; check "leading-zero port" "failed" no
reset; req; mkdir -p "$T/games/a" "$T/games/b"; POLAR_MAX_GAMES=2 run; check "server count limit" "failed" no
reset; req; mv "$T/spool" "$T/real"; ln -s "$T/real" "$T/spool"; run; [[ ! -s $T/calls && -e $T/real/mc2.req ]] && echo "ok   a symlinked spool folder is refused" || { echo "FAIL symlinked spool"; FAILS=$((FAILS + 1)); }; rm -rf "$T/real" "$T/spool"
reset; req; sed -i 's/^port=.*/port=80/' "$T/spool/mc2.req"; run; check "privileged port" "failed" no
reset; req; sed -i 's/^port=.*/port=25570/' "$T/spool/mc2.req"; run; check "port in use" "failed" no
reset; req; sed -i 's/^type=.*/type=stormworks/' "$T/spool/mc2.req"; run; check "other type" "failed" no
reset; req "evil=1"; run; check "unknown field" "failed" no
reset; req; sed -i 's/^id=.*/id=mc3/' "$T/spool/mc2.req"; run; check "id differs from the file name" "failed" no
reset; req; mkdir "$T/games/mc2"; run; check "server folder exists" "failed" no
reset; req; touch "$T/env/mc2.env"; run; check "env file exists" "failed" no
reset; req; printf '[[clients]]\nname = "mc2"\n' >"$T/etc/config.toml"; run; check "name already in the manager config" "failed" no
reset; req; head -c 600 /dev/zero | tr '\0' 'a' >>"$T/spool/mc2.req"; run; check "oversized request" "failed" no
reset; mkdir "$T/spool/mc2.req"; run; [[ ! -e $T/spool/mc2.req && ! -s $T/calls ]] && echo "ok   a folder named like a request is removed" || { echo "FAIL folder request"; FAILS=$((FAILS + 1)); }
reset; echo "id=mc2" >"$T/other"; ln -s "$T/other" "$T/spool/mc2.req"; run; check "symlink request" "failed" no
reset; req; rm "$T/root/PolarBridge-bukkit.jar"; run; check "no PolarBridge jar" "failed" no; touch "$T/root/PolarBridge-bukkit.jar"
reset; req; FAIL_AT=install-polarbridge run; check "a failing step" "failed: install-polarbridge" yes
grep -q 'register-game\|systemctl start' "$T/calls" && { echo "FAIL steps continued after a failure"; FAILS=$((FAILS + 1)); }
reset; printf 'id=../x\n' >"$T/spool/..x.req"; run; [[ -z "$(ls "$T/status" 2>/dev/null | grep -vE '^(\.lock|work)$')" && ! -s $T/calls ]] && echo "ok   bad file name ignored" || { echo "FAIL bad file name"; FAILS=$((FAILS + 1)); }
reset; printf 'id=x_y\n' >"$T/spool/x_y.req"; run; [[ ! -e $T/spool/x_y.req ]] && echo "ok   a stray request with a bad name is removed" || { echo "FAIL stray .req stays"; FAILS=$((FAILS + 1)); }
reset; mkdir -p "$T/status"; echo running >"$T/status/mc9.status"; run; [[ "$(cat "$T/status/mc9.status")" == "failed: interrupted"* ]] && echo "ok   a stale running status is freed" || { echo "FAIL stale running"; FAILS=$((FAILS + 1)); }
[[ ! -e /tmp/pwned ]] || { echo "FAIL injection ran"; FAILS=$((FAILS + 1)); }

[[ $FAILS -eq 0 ]] && echo "all create-helper tests passed" || { echo "$FAILS failed"; exit 1; }
