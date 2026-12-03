#!/usr/bin/env bash
# Tests the `set` half of deploy/games/polar-game-create (version swap, channel rename, icon) and create with a channel,
# without root, systemd or the internet: fake scripts and systemctl record their calls, a local http server plays the
# release site. Hostile requests must change nothing; a failed or killed rename must leave the server as it was.
#   bash deploy/tests/set-helper.sh        (needs python3)
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
HELPER="$HERE/../games/polar-game-create"
T="$(mktemp -d)"
FAILS=0; ME="$(id -un)"
SRV=""
trap '[[ -z $SRV ]] || kill "$SRV" 2>/dev/null; chmod -R u+w "$T" 2>/dev/null; rm -rf "${T:?}"' EXIT
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else bad "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then bad "$n"; else ok "$n"; fi; }
command -v python3 >/dev/null || { echo "python3 missing: skipped"; exit 0; }

G="$T/srv/polar-games"; E="$T/env"; ETC="$T/etc"
mkdir -p "$T/bin" "$T/root/deploy/games" "$T/root/deploy/linux" "$T/site"
# --- fakes: they only log how they were called (the real scripts have their own tests)
for s in install-polarbridge register-game; do
  printf '#!/usr/bin/env bash\necho "%s $*" >>"%s/calls"\n[[ -z ${FAIL_AT:-} || ${FAIL_AT} != %s ]] || { [[ -z ${KILL_AT:-} ]] || kill -9 $PPID; exit 1; }\n' "$s" "$T" "$s" >"$T/root/deploy/games/$s.sh"
done
cat >"$T/root/deploy/games/install-paper.sh" <<EOF
#!/usr/bin/env bash
echo "install-paper \$*" >>"$T/calls"
[[ \${FAIL_AT:-} != install-paper ]] || exit 1
while [[ \$# -gt 0 ]]; do case "\$1" in --id) id="\$2"; shift 2 ;; --paper-version) v="\$2"; shift 2 ;; *) shift ;; esac; done
mkdir -p "$G/\$id"; [[ -f "$E/\$id.env" ]] || echo "WORKDIR=$G/\$id" >"$E/\$id.env"
[[ \${v:-latest} == latest ]] || ln -sfn "paper-\$v-9.jar" "$G/\$id/server.jar"
EOF
cat >"$T/root/deploy/linux/instances.sh" <<EOF
#!/usr/bin/env bash
echo "instances \$*" >>"$T/calls"
EOF
cat >"$T/bin/systemctl" <<EOF
#!/usr/bin/env bash
case "\$1" in
  is-active) [[ -e "$T/active-\$2" ]] && echo active || echo inactive ;;
  stop) echo "systemctl stop \$2" >>"$T/calls"; rm -f "$T/active-\$2" ;;
  start) echo "systemctl start \$2" >>"$T/calls"; touch "$T/active-\$2" ;;
  *) echo "systemctl \$*" >>"$T/calls" ;;
esac
EOF
cat >"$T/bin/systemd-creds" <<EOF
#!/usr/bin/env bash
# decrypt logs first, encrypt only after its input ended: the two run in one pipeline, so the order is stable
case "\$1" in decrypt) echo "systemd-creds \$1 \$2" >>"$T/calls"; cat "\${@: -2:1}" ;; encrypt) cat >"\${@: -1}"; echo "systemd-creds \$1 \$2" >>"$T/calls" ;; esac
EOF
REALCURL="$(type -P curl)"
cat >"$T/bin/curl" <<EOF
#!/usr/bin/env bash
# DROP_REQ: while the helper downloads, note its status and let polarmanager queue a newer request for the same id
if [[ -n \${DROP_REQ:-} && ! -e "$T/seen" ]]; then cat "$T/status/mc2.status" >"$T/seen" 2>/dev/null; printf 'id=mc2\nop=set\nversion=9.9.9\n' >"$T/spool/mc2.req"; fi
exec "$REALCURL" "\$@"
EOF
printf '#!/usr/bin/env bash\necho "backup $*" >>"%s/calls"\n[[ -z ${BACKUP_FAIL:-} ]] || exit "$BACKUP_FAIL"\n' "$T" >"$T/backup"
printf '#!/usr/bin/env bash\necho "apply $*" >>"%s/calls"\nmkdir -p "%s/dropins/polar-game@$1.service.d"\n' "$T" "$T" >"$T/apply"
printf '#!/usr/bin/env bash\necho "pm $*" >>"%s/calls"\n[[ -z ${PM_FAIL:-} ]]\n' "$T" >"$T/pm"
chmod +x "$T"/bin/* "$T/backup" "$T/apply" "$T/pm"

# --- the release site: staging has v0.8.0-rc.1 with a PolarBridge jar inside polarsystems-deploy.tar.gz
mkdir -p "$T/pack/polarbridge" "$T/site/staging" "$T/site/v0.8.0-rc.1"
echo jar >"$T/pack/polarbridge/PolarBridge-bukkit-0.8.0-rc.1.jar"
tar -czf "$T/site/v0.8.0-rc.1/polarsystems-deploy.tar.gz" -C "$T/pack" polarbridge
(cd "$T/site/v0.8.0-rc.1" && sha256sum polarsystems-deploy.tar.gz >SHA256SUMS)
echo v0.8.0-rc.1 >"$T/site/staging/VERSION"
PORT="$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')"
python3 -m http.server "$PORT" --bind 127.0.0.1 -d "$T/site" >/dev/null 2>&1 &
SRV=$!
for _ in $(seq 50); do curl -fsS "http://127.0.0.1:$PORT/staging/VERSION" >/dev/null 2>&1 && break; sleep 0.1; done

# a valid 64x64 PNG (python writes the chunks), and a 65x64 one
png() { python3 -I -c 'import struct, sys, zlib
w, h = int(sys.argv[1]), int(sys.argv[2])
def c(k, d): return struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d) & 0xffffffff)
sys.stdout.buffer.write(b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress((b"\x00" + b"\x10\x20\x30" * w) * h)) + c(b"IEND", b""))' "$1" "$2"; }

CONF=$'[[clients]]\nname = "polarbot"\nkind = "bot"\ntoken_credential = "client_polarbot"\n\n[[clients]]\nname = "mc2"\nkind = "polarcraft"\ngame = "mc2"\ntoken_credential = "client_mc2"\n\n[[games]]\nid = "mc2"\nkind = "minecraft"\n'
fresh() { # a machine with one Paper server, mc2, running
  chmod -R u+w "$T/srv" "$T/spool" 2>/dev/null
  rm -rf "${T:?}/srv" "${T:?}/env" "${T:?}/etc" "${T:?}/spool" "${T:?}/status" "${T:?}/state" "${T:?}/dropins" "$T/calls" "$T"/active-* "$T/pwned" "$T/seen"
  mkdir -p "$G/mc2/plugins/PolarBridge" "$G/mc2/world" "$E/secrets" "$ETC" "$T/spool" "$T/dropins"
  touch "$G/mc2/paper-26.3-214.jar"; ln -s paper-26.3-214.jar "$G/mc2/server.jar"
  echo level >"$G/mc2/world/level.dat"; printf 'manager:\n  client: "mc2"\n' >"$G/mc2/plugins/PolarBridge/config.yml"
  printf '# /etc/polar-games/mc2.env\nWORKDIR=%s/mc2\n# sudo polar-game-apply mc2; and sudo systemctl restart polar-game@mc2\nRCON=/etc/polar-games/secrets/mc2.rcon\n' "$G" >"$E/mc2.env"
  echo secret >"$E/secrets/mc2.rcon"; echo 26.3 >"$E/mc2.version"
  printf '%s' "$CONF" >"$ETC/config.toml"; echo TOKEN-mc2 >"$ETC/client_mc2.cred"
  printf 'mc2\tminecraft\t-\tstable\tv0.8.0\thttp://127.0.0.1:%s\t25565\n' "$PORT" >"$T/instances"
  touch "$T/active-polar-game@mc2"
}
run() {
  PATH="$T/bin:$PATH" POLAR_CREATE_TEST=1 POLAR_CREATE_OWNER="$ME" POLAR_CREATE_SPOOL="$T/spool" POLAR_CREATE_STATUS="$T/status" \
    POLAR_CHECKOUT="$T/root" POLAR_MANAGER_CONFIG="$ETC/config.toml" POLAR_GAMES_DIR="$G" POLAR_GAMES_ENV="$E" POLAR_CREATE_STATE="$T/state" \
    POLAR_BACKUP_HELPER="$T/backup" POLAR_GAME_APPLY="$T/apply" POLAR_PM="$T/pm" POLAR_INSTANCES="$T/instances" POLAR_DROPIN_DIR="$T/dropins" \
    bash "$HELPER" >"$T/out" 2>&1
}
sreq() { printf '%s\n' "id=${ID:-mc2}" "op=set" "actor=alice" "$@" >"$T/spool/${ID:-mc2}.req"; }
status() { cat "$T/status/${1:-mc2}.status" 2>/dev/null || echo none; }
calls() { grep -v '^systemctl \(enable\|reset-failed\|disable\)' "$T/calls" 2>/dev/null | tr '\n' '|'; }
st() { [[ "$(status "${2:-mc2}")" == "$1"* ]] && ok "$3" || bad "$3: status '$(status "${2:-mc2}")'; calls: $(calls)"; }

# --- version
fresh; sreq version=1.21.4; run
st done mc2 "set version: done"
[[ "$(calls)" == "systemctl stop polar-game@mc2|backup one game-mc2|install-paper --id mc2 --paper-version 1.21.4 --no-start|systemctl start polar-game@mc2|" ]] && ok "version: stop, backup, swap jar, start (fixed argv)" || bad "version calls: $(calls)"
t "...the world and the config stay" bash -c "grep -q level '$G/mc2/world/level.dat' && grep -q 'name = \"mc2\"' '$ETC/config.toml'"
[[ "$(cat "$E/mc2.version")" == 1.21.4 ]] && ok "...the version fact is updated for the manager" || bad "version fact: $(cat "$E/mc2.version")"
[[ ! -e $T/spool/mc2.req ]] && ok "...and the request is gone" || bad "request left"

fresh; sreq version=1.21.4; BACKUP_FAIL=1 run
st "failed: the backup failed" mc2 "no backup, no change"
[[ "$(calls)" == "systemctl stop polar-game@mc2|backup one game-mc2|systemctl start polar-game@mc2|" ]] && ok "...the server that was running is started again" || bad "backup-fail calls: $(calls)"

fresh; sreq version=1.21.4; BACKUP_FAIL=3 run
st "failed: no room for a backup" mc2 "a skipped backup (no disk space) refuses the change"
t "...and says how to proceed" grep -q -- "--no-backup" "$T/status/mc2.status"
fresh; sreq version=1.21.4 nobackup=yes; BACKUP_FAIL=3 run
st "done" mc2 "nobackup=yes: the change is made without asking the helper for a backup"
[[ "$(calls)" == "systemctl stop polar-game@mc2|install-paper --id mc2 --paper-version 1.21.4 --no-start|systemctl start polar-game@mc2|" ]] && ok "...no backup call at all" || bad "nobackup calls: $(calls)"
fresh; sreq version=1.21.4 nobackup=maybe; run
st "failed: bad nobackup" mc2 "a bad nobackup value is refused"

fresh; sreq version=1.21.4; FAIL_AT=install-paper run
st "failed: Paper 1.21.4" mc2 "a failing jar install"
[[ "$(readlink "$G/mc2/server.jar")" == paper-26.3-214.jar && "$(calls)" == *"systemctl start polar-game@mc2|" ]] && ok "...the old jar stays and the server runs again" || bad "install fail: $(readlink "$G/mc2/server.jar") $(calls)"

for v in '1.21;touch /tmp/x' '1.21.4 --jar /etc/shadow' '$(id)' '1.2.3.4' 'v1.21'; do
  fresh; sreq "version=$v"; run
  [[ "$(status)" == "failed: bad version" && ! -e $T/calls ]] && ok "hostile version refused: $v" || bad "hostile version '$v': $(status) $(calls)"
done
rm -f "$T/backup"; fresh; sreq version=latest; run
st "failed: backups are not installed" mc2 "no backup helper: a server is never changed without one"
printf '#!/usr/bin/env bash\necho "backup $*" >>"%s/calls"\n[[ -z ${BACKUP_FAIL:-} ]] || exit "$BACKUP_FAIL"\n' "$T" >"$T/backup"; chmod +x "$T/backup"

# --- a request queued while another one for the same id is being worked on is not lost
fresh; sreq channel=staging; DROP_REQ=1 run
[[ "$(cat "$T/seen" 2>/dev/null)" == running ]] && ok "status is running while the release is downloaded (the manager refuses a second request then)" || bad "status during download: $(cat "$T/seen" 2>/dev/null)"
[[ -f $T/spool/mc2.req && "$(grep -c 9.9.9 "$T/spool/mc2.req")" == 1 ]] && ok "...and a newer request for the same id is left in the spool, not deleted" || bad "newer request lost"

# --- nothing big is copied into /run
fresh; { sreq version=1.21.4; head -c 600 /dev/zero | tr '\0' a >>"$T/spool/mc2.req"; }; run
[[ "$(status)" == failed:* && ! -e $T/status/work/mc2.req && ! -e $T/calls ]] && ok "an oversized request is refused before it is moved into /run" || bad "big request: $(status)"
fresh; { png 64 64; head -c 70000 /dev/zero; } >"$T/spool/mc2.icon"; sreq icon=yes; run
[[ "$(status)" == "failed: the icon is not a small 64x64 PNG" && ! -e $T/status/work/mc2.icon ]] && ok "an oversized icon is refused before it is moved into /run" || bad "big icon: $(status)"

# --- who may be changed
fresh; ID=nope sreq version=1.21.4; run
st "failed: no game server called nope" nope "an unknown server"
fresh; mkdir -p "$G/mc7"; printf 'WORKDIR=%s/mc7\n' "$G" >"$E/mc7.env"; ln -s paper-1.jar "$G/mc7/server.jar"; ID=mc7 sreq version=1.21.4; run
st "failed: no game server called mc7" mc7 "a folder that is not configured with the manager is left alone"
fresh; sreq; run; st "failed: nothing to change" mc2 "nothing to change"
fresh; sreq version=1.21.4 evil=1; run; st "failed: refused (unknown field" mc2 "unknown field"
fresh; printf 'id=mc2\nop=remove\n' >"$T/spool/mc2.req"; run; st "failed: bad op" mc2 "unknown op"
fresh; sreq channel=staging-x; run; st "failed: bad channel" mc2 "bad channel"
fresh; sreq 'channel=staging;x'; run; st "failed: bad channel" mc2 "shell metacharacters in channel"
fresh; sreq version=1.21.4 icon=maybe; run; st "failed: bad icon field" mc2 "bad icon field"
fresh; printf 'id=mc3\nop=set\nversion=1.21.4\n' >"$T/spool/mc2.req"; run; st "failed: id does not match" mc2 "id differs from the file name"
fresh; sreq version=1.21.4; mv "$T/spool/mc2.req" "$T/real"; ln -s "$T/real" "$T/spool/mc2.req"; run; st "failed: refused (not a regular file)" mc2 "a symlinked request"

# --- icon
fresh; png 64 64 >"$T/icon.png"; cp "$T/icon.png" "$T/spool/mc2.icon"; sreq icon=yes; run
st done mc2 "icon only: done"
[[ "$(calls)" == "" ]] && ok "...no stop, no backup (the server keeps running)" || bad "icon calls: $(calls)"
t "...server-icon.png in the server folder, a hash for the manager" bash -c "cmp -s '$T/icon.png' '$G/mc2/server-icon.png' && [ \"\$(stat -c %a '$G/mc2/server-icon.png')\" = 644 ] && [ \"\$(cat '$E/mc2.icon.sha256')\" = \"\$(sha256sum '$T/icon.png' | cut -d' ' -f1)\" ]"
for what in wide big text empty; do
  fresh
  case $what in wide) png 65 64 >"$T/spool/mc2.icon" ;; big) { png 64 64; head -c 70000 /dev/zero; } >"$T/spool/mc2.icon" ;; text) echo "not a picture" >"$T/spool/mc2.icon" ;; empty) : >"$T/spool/mc2.icon" ;; esac
  sreq icon=yes; run
  [[ "$(status)" == "failed: the icon is not a small 64x64 PNG" && ! -e $G/mc2/server-icon.png ]] && ok "bad icon refused: $what" || bad "bad icon $what: $(status)"
done
fresh; sreq icon=yes; run; st "failed: the icon is not" mc2 "icon=yes without an icon file"
fresh; png 64 64 >"$T/real.png"; ln -s "$T/real.png" "$T/spool/mc2.icon"; sreq icon=yes; run; st "failed: the icon is not" mc2 "a symlinked icon"
fresh; png 64 64 >"$T/spool/mc2.icon"; sreq icon=yes; run; [[ ! -e $T/spool/mc2.icon ]] && ok "the icon file does not stay in the spool" || bad "icon left"

# --- channel: rename
snap() { (cd "$T" && cat etc/config.toml etc/client_mc2.cred env/mc2.env env/secrets/mc2.rcon env/mc2.version srv/polar-games/mc2/plugins/PolarBridge/config.yml 2>/dev/null | sha256sum); }
fresh; sreq channel=staging; run
st done mc2 "channel staging: done (status under the old name)"
st done mc2-staging "...and under the new name"
t "server folder, env, rcon secret and facts moved; the world is intact" bash -c "[ -d '$G/mc2-staging' ] && [ ! -e '$G/mc2' ] && grep -q level '$G/mc2-staging/world/level.dat' && [ -f '$E/mc2-staging.env' ] && [ ! -e '$E/mc2.env' ] && [ -f '$E/secrets/mc2-staging.rcon' ] && [ -f '$E/mc2-staging.version' ]"
t "env file follows the new name" bash -c "grep -q 'WORKDIR=$G/mc2-staging\$' '$E/mc2-staging.env' && grep -q 'secrets/mc2-staging.rcon' '$E/mc2-staging.env' && ! grep -q 'mc2\\b[^-]' '$E/mc2-staging.env'"
t "manager config: client, game, token credential; other clients untouched" bash -c "grep -q '^name = \"mc2-staging\"' '$ETC/config.toml' && grep -q '^game = \"mc2-staging\"' '$ETC/config.toml' && grep -q '^id = \"mc2-staging\"' '$ETC/config.toml' && grep -q '^token_credential = \"client_mc2_staging\"' '$ETC/config.toml' && grep -q '^name = \"polarbot\"' '$ETC/config.toml' && ! grep -q '\"mc2\"' '$ETC/config.toml'"
t "the client token is kept under the new credential name" bash -c "[ \"\$(cat '$ETC/client_mc2_staging.cred')\" = TOKEN-mc2 ] && [ ! -e '$ETC/client_mc2.cred' ]"
t "PolarBridge's client name follows" bash -c "grep -q 'client: \"mc2-staging\"' '$G/mc2-staging/plugins/PolarBridge/config.yml'"
want="systemctl stop polar-game@mc2|backup one game-mc2|apply mc2-staging|pm --list-clients --plain --config $ETC/config.toml.new|systemd-creds decrypt --name=client_mc2|systemd-creds encrypt --name=client_mc2_staging|register-game minecraft --id mc2-staging|backup one game-mc2-staging|"
got="$(calls)"
[[ "$got" == "$want"install-polarbridge\ mc2-staging\ */work/jar/polarbridge/PolarBridge-bukkit-0.8.0-rc.1.jar\|instances\ remove\ mc2\|instances\ add\ mc2-staging\ minecraft\ -\ staging\ v0.8.0-rc.1\ http://127.0.0.1:"$PORT"\ 25565\|systemctl\ start\ polar-game@mc2-staging\| ]] && ok "steps in order, with the staging jar from the checksummed release, instances list updated, server started" || bad "rename calls: $got"
t "no journal, no leftovers" bash -c "[ ! -e '$T/state/rename.journal' ] && [ ! -e '$ETC/config.toml.before-rename' ] && [ ! -e '$ETC/config.toml.new' ]"

fresh; mkdir "$G/mc2-staging"; sreq channel=staging; run
[[ "$(status)" == "failed: mc2-staging already exists" && ! -e $T/calls ]] && ok "rename onto an existing server refused, nothing stopped" || bad "exists: $(status) $(calls)"
fresh; printf '[[clients]]\nname = "mc2-staging"\n' >>"$ETC/config.toml"; sreq channel=staging; run
[[ "$(status)" == "failed: mc2-staging already exists" ]] && ok "...also when the manager config has the name" || bad "exists in config: $(status)"
fresh; : >"$T/instances"; sreq channel=staging; POLAR_DEFAULT_SITE="" run
[[ "$(status)" == "failed: no release site"* && ! -e $T/calls ]] && ok "no release site recorded: refused before anything stops" || bad "no site: $(status) $(calls)"
fresh; sreq channel=nightly; run
[[ "$(status)" == "failed: the nightly channel has no release"* && ! -e $T/calls ]] && ok "a channel without a release: refused before anything stops" || bad "no release: $(status) $(calls)"
fresh; (cd "$T/site/v0.8.0-rc.1" && echo "0000000000000000000000000000000000000000000000000000000000000000  polarsystems-deploy.tar.gz" >SHA256SUMS); sreq channel=staging; run
[[ "$(status)" == "failed: the staging release v0.8.0-rc.1 does not match its checksum" && ! -e $T/calls ]] && ok "a release that fails its checksum is never used" || bad "checksum: $(status) $(calls)"
(cd "$T/site/v0.8.0-rc.1" && sha256sum polarsystems-deploy.tar.gz >SHA256SUMS)
fresh; printf '[[games]]\nid = "mc2-staging"\n' >>"$ETC/config.toml"; sreq channel=staging; run
[[ "$(status)" == "failed: mc2-staging already exists" ]] && ok "..a name in the config blocks a rename" || bad "dup: $(status)"
fresh; sreq channel=stable; run
[[ "$(status)" == "failed: no release site"* || "$(status)" == "failed: the stable channel"* ]] && ok "same channel with no stable release published: refused" || bad "same channel: $(status)"

# --- a failed rename is undone, every time
for at in register-game; do
  fresh; before="$(snap)"; sreq channel=staging; FAIL_AT=$at run
  [[ "$(status)" == "failed: renaming to mc2-staging failed at: registering mc2-staging with PolarManager (undone; the server is as it was)" ]] && ok "failing $at: reported" || bad "fail $at: $(status)"
  [[ "$(snap)" == "$before" && -d $G/mc2 && ! -e $G/mc2-staging && ! -e $E/mc2-staging.env && ! -e $ETC/client_mc2_staging.cred && ! -e $T/dropins/polar-game@mc2-staging.service.d && ! -e $T/state/rename.journal ]] && ok "...config, credential, env, plugin config and folders are exactly as before" || bad "rollback after $at left a difference"
  [[ "$(calls)" == *"systemctl start polar-game@mc2|" ]] && ok "...the server that was running is started again" || bad "no restart after rollback: $(calls)"
done
fresh; before="$(snap)"; sreq channel=staging; PM_FAIL=1 run
[[ "$(status)" == *"the manager configuration (undone"* && "$(snap)" == "$before" && -d $G/mc2 ]] && ok "a config the manager does not accept is never installed (undone)" || bad "pm fail: $(status)"
fresh; before="$(snap)"; sreq channel=staging; { KILL_AT=1 FAIL_AT=register-game run; } 2>/dev/null   # the helper is killed in the middle of the rename
[[ -f $T/state/rename.journal && -d $G/mc2-staging && ! -d $G/mc2 ]] && ok "a killed helper leaves the journal and a half-done rename" || bad "kill did not leave a half-done rename"
run 2>/dev/null   # the next run (any request, or none) recovers first
[[ "$(snap)" == "$before" && -d $G/mc2 && ! -e $G/mc2-staging && ! -e $T/state/rename.journal && "$(status)" == "failed: an interrupted rename to mc2-staging was undone" ]] && ok "...and the next run undoes it from the journal" || bad "recovery: $(status)"
fresh; sreq channel=staging; FAIL_AT=install-polarbridge run
st "failed: now mc2-staging, but its PolarBridge jar did not install" mc2 "a failing jar install after the rename is reported with how to finish"
[[ -d $G/mc2-staging && "$(calls)" == *"systemctl start polar-game@mc2-staging|" ]] && ok "...the rename stands and the server runs" || bad "post-commit failure: $(calls)"

# --- version and channel in one request: a failed rename also puts the old jar back; the hint names the new id
fresh; sreq version=1.21.4 channel=staging; FAIL_AT=register-game run
[[ "$(readlink "$G/mc2/server.jar")" == paper-26.3-214.jar && -d $G/mc2 ]] && ok "failed rename after a version change: the old Paper jar is back" || bad "jar after failed rename: $(readlink "$G/mc2/server.jar" 2>/dev/null)"
fresh; sreq channel=staging; FAIL_AT=install-polarbridge run
[[ "$(status)" == *"polarmanager server set mc2-staging --channel staging"* ]] && ok "the retry hint names the new id" || bad "hint: $(status)"
t "the path unit also fires on a leftover rename journal (recovery at boot)" grep -q '^PathExists=/var/lib/polar-game-create/rename.journal$' "$HERE/../games/polar-game-create.path"

# --- create with a channel
creq() { printf '%s\n' "id=$1" "type=paper" "version=latest" "memory_gb=4" "port=auto" "eula=accepted" "actor=alice" "${@:2}" >"$T/spool/$1.req"; }
fresh; touch "$T/root/PolarBridge-bukkit.jar"; creq mc3-staging channel=staging; run
st done mc3-staging "create on staging: done"
grep -q "install-polarbridge mc3-staging .*/work/jar/polarbridge/PolarBridge-bukkit-0.8.0-rc.1.jar" "$T/calls" && ok "...with the staging jar, not the stable one" || bad "create jar: $(calls)"
fresh; creq mc3 channel=staging; run; st "failed: the name must match the channel" mc3 "a staging server needs the -staging name"
fresh; creq mc3-staging; run; st "failed: the name must match the channel" mc3-staging "a -staging name needs the staging channel"
fresh; creq mc3-staging channel=bogus; run; st "failed: bad channel" mc3-staging "bad channel on create"
fresh; creq mc3-staging channel=staging icon=yes; png 64 64 >"$T/spool/mc3-staging.icon"; run
st done mc3-staging "create with an icon: done"
grep -q "install-paper" "$T/calls" && ok "...icon requests on create are validated too (bad ones refused above)" || bad "create icon calls"

[[ ! -e /tmp/x && ! -e $T/pwned ]] || { echo "FAIL injection ran"; FAILS=$((FAILS + 1)); }
[[ $FAILS -eq 0 ]] && echo "all set-helper tests passed" || { echo "$FAILS failed"; exit 1; }
