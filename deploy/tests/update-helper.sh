#!/usr/bin/env bash
# Tests `polarmanager update` (deploy/linux/instances.sh): a game server id, an unknown id, usage errors,
# and unknown ids, usage errors; a fake polarmanager answers `server list` / `server set` (mc1 fails on purpose); the root check is stripped.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
T="$(mktemp -d)"; trap 'rm -rf "${T:?}"' EXIT
FAILS=0
ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
cat >"$T/pm" <<EOF2
#!/usr/bin/env bash
if [[ \$1 == server && \$2 == list ]]; then printf 'mc3-staging\tminecraft\trunning\nmc1\tminecraft\tstopped\nsw\tstormworks\trunning\n'
elif [[ \$1 == server && \$2 == set ]]; then echo "set \$*" >>"$T/calls"; [[ \$3 != mc1 ]]
else exit 9; fi
EOF2
chmod +x "$T/pm"
sed "s/\[\[ \$EUID -eq 0 \]\]/true/; s#^F=.*#F=\"$T/instances\"#" "$HERE/../linux/instances.sh" >"$T/instances.sh"
u() { POLARMANAGER="$T/pm" bash "$T/instances.sh" update "$@" 2>&1; echo "rc=$?"; }
out="$(u mc3-staging)"; [[ $out == *"rc=0"* && "$(cat "$T/calls")" == "set server set mc3-staging --channel staging" ]] && ok "game server refreshes from its channel" || bad "game server: $out"
: >"$T/calls"; out="$(u mc1)"; [[ "$(cat "$T/calls")" == "set server set mc1 --channel stable" && $out == *"rc=1"* ]] && ok "stable id uses stable" || bad "stable: $out"
out="$(u nope)"; [[ $out == *"no instance or game server called nope"* && $out == *"rc=1"* ]] && ok "unknown id says so (no instances file)" || bad "unknown: $out"
out="$(u)"; [[ $out == *usage* && $out == *"rc=2"* ]] && ok "no name: usage" || bad "usage: $out"
out="$(u sw)"; [[ $out == *"no instance or game server called sw"* ]] && ok "non-minecraft id is not a game server we can set" || bad "sw: $out"
: >"$T/calls"; out="$(u all)"; [[ $out == *"1 updated (mc3-staging), 1 failed (mc1)"* ]] && ok "all: summary, failure reported" || bad "all: $out"
[[ $(grep -c "^set" "$T/calls") -eq 2 ]] && ok "all: each server once" || bad "all calls: $(cat "$T/calls")"
# update of an instance: runs the site's installer under pipefail; passes the EULA flag only when the owner already accepted
mkdir -p "$T/games/mc-x"; printf 'x\tminecraft\tx\tstable\t-\thttp://127.0.0.1:1\t25565\n' >"$T/instances"
mkdir -p "$T/bin"; printf '#!/bin/sh\nexit 22\n' >"$T/bin/curl"; chmod +x "$T/bin/curl"
out="$(PATH="$T/bin:$PATH" POLARMANAGER="$T/pm" bash "$T/instances.sh" update x 2>&1; echo "rc=$?")"
[[ $out != *"rc=0"* ]] && ok "a failed download is a failure" || bad "download failure counted as success: $out"
printf '#!/bin/sh\nprintf '"'"'echo "$@" >>%s/args\n'"'"'\n' "$T" >"$T/bin/curl"; sed -i "s#%s#$T#" "$T/bin/curl"
run_up() { rm -f "$T/args"; PATH="$T/bin:$PATH" POLAR_GAMES_DIR="$T/games" POLARMANAGER="$T/pm" bash "$T/instances.sh" update x >/dev/null 2>&1; cat "$T/args" 2>/dev/null; }
[[ "$(run_up)" != *accept-minecraft-eula* && -s $T/args ]] && ok "no eula.txt: the EULA is not accepted for the owner" || bad "eula passed without acceptance: $(cat "$T/args" 2>&1)"
echo eula=false >"$T/games/mc-x/eula.txt"; [[ "$(run_up)" != *accept-minecraft-eula* ]] && ok "eula=false stays unaccepted" || bad "eula=false accepted"
echo eula=true >"$T/games/mc-x/eula.txt"; [[ "$(run_up)" == *--accept-minecraft-eula* ]] && ok "eula=true is kept" || bad "eula=true dropped"
# install-paper.sh keeps a server.jar that `server set --version` moved (the snippet is cut out of the script)
mkdir -p "$T/b"; : >"$T/b/paper-26.4-1.jar"; ln -s paper-26.4-1.jar "$T/b/server.jar"
keep() { BASE="$T/b" WANT_VERSION=latest LOCAL_JAR="" bash -c "$(sed -n "/^# keep-jar begin/,/^# keep-jar end/p" "$HERE/../games/install-paper.sh")"$'\n'"echo \$KEEP_JAR"; }
[[ -z "$(keep)" ]] && ok "install-paper follows the pin without the owner's marker" || bad "kept without marker: $(keep)"
touch "$T/b/.paper-chosen"
[[ "$(keep)" == paper-26.4-1.jar ]] && ok "install-paper keeps a version the owner chose" || bad "keep-jar: $(keep)"
rm "$T/b/server.jar"; [[ -z "$(keep)" ]] && ok "install-paper pins on a first install" || bad "first install kept a jar"
# install.sh --tokens-only: an old jar without --plain still lists the clients
printf '#!/bin/sh\n[ "$*" = "--config c --list-clients" ] && echo "bot\tbot\t-\tcred" || { echo unknown argument >&2; exit 2; }\n' >"$T/oldpm"; chmod +x "$T/oldpm"
snip="$(sed -n '/^CLIENT_LINES=/,/exit 1; }$/p' "$HERE/../polarmanager/install.sh" | sed 's#/etc/polarmanager/config.toml#c#g')"
out="$(PM=("$T/oldpm") bash -c "PM=($T/oldpm); $snip; printf '%s' \"\$CLIENT_LINES\"" 2>&1)"; [[ $out == bot* ]] && ok "tokens-only falls back without --plain" || bad "tokens-only: $out"
[[ $FAILS -eq 0 ]] || { echo "$FAILS failed"; exit 1; }
