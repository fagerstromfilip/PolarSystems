#!/usr/bin/env bash
# Tests deploy/polarmanager/polar-backup (the root helper behind backups) without root, systemd or a network, in a fake
# filesystem: consistent archives, retention, restore, hostile requests and archives. Needs zstd and python3.
#   bash deploy/tests/backup-helper.sh
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
HELPER="$HERE/../polarmanager/polar-backup"
T="$(mktemp -d)"; trap 'rm -rf "${T:?}"' EXIT
FAILS=0; ME="$(id -un)"
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else bad "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then bad "$n"; else ok "$n"; fi; }

mkdir -p "$T/bin"
printf '#!/usr/bin/env bash\nshift 2; exec "$@"\n' >"$T/bin/runuser"
printf '#!/usr/bin/env bash\ncase "$1" in is-active) [[ -e "%s/active-$2" ]] && echo active || echo inactive ;; stop) echo "stop $2" >>"%s/calls"; rm -f "%s/active-$2" ;; start) echo "start $2" >>"%s/calls"; touch "%s/active-$2" ;; esac\n' "$T" "$T" "$T" "$T" "$T" >"$T/bin/systemctl"
printf '#!/usr/bin/env bash\necho "rcon $*" >>"%s/calls"\n[[ -z ${RCON_FAIL:-} ]]\n' "$T" >"$T/rcon"
printf '#!/usr/bin/env bash\necho "event $*" >>"%s/events"\n' "$T" >"$T/pm"
chmod +x "$T"/bin/* "$T/rcon" "$T/pm"

ROOT="$T/root"; DEST="$T/dest"
fresh() { # a fake machine: manager (config + database), bot, one game
  chmod -R u+w "$T/root" 2>/dev/null; rm -rf "${T:?}/root" "${T:?}/dest" "${T:?}/status" "${T:?}/spool" "$T"/active-* "$T/calls" "$T/events"
  mkdir -p "$ROOT/etc/polarmanager" "$ROOT/var/lib/polarmanager" "$ROOT/etc/polarbot" "$ROOT/var/lib/polarbot" "$ROOT/srv/polar-games/mc1/world" "$T/spool"
  printf '[backup]\nkeep = 5\n' >"$ROOT/etc/polarmanager/config.toml"; echo SECRET >"$ROOT/etc/polarmanager/token.cred"
  python3 -c 'import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.execute("pragma journal_mode=wal"); c.execute("create table t(v)"); c.execute("insert into t values (\"original\")"); c.commit()' "$ROOT/var/lib/polarmanager/m.db"
  echo original >"$ROOT/srv/polar-games/mc1/world/level.dat"; echo botdata >"$ROOT/var/lib/polarbot/bot.txt"
}
H() { # H TS args...: run the helper
  local ts="$1"; shift
  PATH="$T/bin:$PATH" POLAR_BACKUP_TEST=1 POLAR_BACKUP_TEST_TS="$ts" POLAR_BACKUP_ROOT="$ROOT" POLAR_BACKUP_DEST="$DEST" POLAR_BACKUP_SPOOL="$T/spool" POLAR_BACKUP_STATUS="$T/status" POLAR_BACKUP_LEGACY="$T/legacy" \
    POLAR_BACKUP_OWNER="$ME" POLAR_MANAGER_CONFIG="$ROOT/etc/polarmanager/config.toml" POLAR_BACKUP_RCON="$T/rcon" POLAR_BACKUP_PM="$T/pm" POLAR_BACKUP_SAVE_WAIT=0 \
    bash "$HELPER" "$@" >"$T/out" 2>&1
}
req() { printf '%s\n' "$@" >"$T/spool/$REQ.req"; } # REQ=name
status() { cat "$T/status/$REQ.status" 2>/dev/null || echo none; }
count() { ls "$DEST/$1"/*.tar.zst 2>/dev/null | wc -l; }

fresh; H 20260101T000000Z run
t "run: manager, bot and the game get an archive (web is not installed)" bash -c "[ \"\$(ls $DEST/manager/*.tar.zst $DEST/bot/*.tar.zst $DEST/game-mc1/*.tar.zst | wc -l)\" = 3 ] && [ ! -d $DEST/web ]"
t "archives are 0600, the index is readable" bash -c "[ \"\$(stat -c %a $DEST/manager/20260101T000000Z.tar.zst)\" = 600 ] && [ \"\$(stat -c %a $DEST/index.txt)\" = 644 ] && grep -q '^game-mc1.20260101T000000Z' $DEST/index.txt"
t "checksum file matches" bash -c "cd $DEST/manager && sha256sum -c 20260101T000000Z.tar.zst.sha256"
mkdir "$T/x"; tar --zstd -xf "$DEST/manager/20260101T000000Z.tar.zst" -C "$T/x"
t "the database in the archive is a consistent copy" bash -c "[ \"\$(python3 -c 'import sqlite3,sys; print(sqlite3.connect(sys.argv[1]).execute(\"select v from t\").fetchone()[0])' $T/x/var/lib/polarmanager/m.db)\" = original ] && [ ! -e $T/x/var/lib/polarmanager/m.db-wal ]"
t "the encrypted credential file is copied as it is" grep -q SECRET "$T/x/etc/polarmanager/token.cred"
t "outcomes reach the event log" grep -q "event ok game-mc1 backup 20260101T000000Z done" "$T/events"

# one TARGET: the helper that changes a server asks for exactly one archive and gets the exit status
fresh; H 20260102T000000Z one game-mc1
t "one: a single archive of the game, exit 0" bash -c "[ \"\$(ls $DEST/game-mc1/*.tar.zst | wc -l)\" = 1 ] && [ ! -d $DEST/manager ]"
tn "one: a bad target is refused" env PATH="$T/bin:$PATH" POLAR_BACKUP_TEST=1 POLAR_BACKUP_ROOT="$ROOT" POLAR_BACKUP_DEST="$DEST" POLAR_BACKUP_STATUS="$T/status" POLAR_BACKUP_OWNER="$ME" bash "$HELPER" one 'game-../x'

# retention
fresh; for d in 01 02 03 04 05 06 07; do H "202601${d}T000000Z" run; done
[[ "$(count game-mc1)" == 5 && ! -e $DEST/game-mc1/20260101T000000Z.tar.zst && -e $DEST/game-mc1/20260107T000000Z.tar.zst && ! -e $DEST/game-mc1/20260101T000000Z.tar.zst.sha256 ]] && ok "retention keeps the 5 newest per target" || bad "retention (5): $(count game-mc1)"
printf '[backup]\nkeep = 2\n' >"$ROOT/etc/polarmanager/config.toml"; H 20260108T000000Z run
[[ "$(count manager)" == 2 ]] && ok "[backup] keep is honoured" || bad "retention (2): $(count manager)"
printf '[backup]\nkeep = 0\n' >"$ROOT/etc/polarmanager/config.toml"; H 20260109T000000Z run
[[ "$(count manager)" == 5 || "$(count manager)" == 3 ]] && ok "an out-of-range keep falls back to 5" || bad "keep=0: $(count manager)"

# a running server is told save-off / save-all / save-on around the copy
fresh; touch "$T/active-polar-game@mc1"; H 20260101T000000Z run
[[ "$(grep -o 'rcon mc1 .*' "$T/calls" | tr '\n' '|')" == "rcon mc1 save-off|rcon mc1 save-all flush|rcon mc1 save-on|" ]] && ok "running server: save-off, save-all flush, copy, save-on" || bad "rcon order: $(tr '\n' '|' <"$T/calls")"
fresh; touch "$T/active-polar-game@mc1"; RCON_FAIL=1 H 20260101T000000Z run
t "console not answering: no game archive, a fail event" bash -c "! ls $DEST/game-mc1/*.tar.zst && grep -q 'event fail game-mc1' $T/events"

# disk guard: a fake df (DF_SIZE / DF_AVAIL bytes) so no real disk is needed
GB=1073741824
printf '#!/usr/bin/env bash\ncols="${*}"; [[ $cols == *size,avail* ]] && echo "Size Avail" && echo "$DF_SIZE $DF_AVAIL" && exit 0\n[[ $cols == *avail* ]] && echo Avail && echo "$DF_AVAIL" || { echo Size; echo "$DF_SIZE"; }\n' >"$T/bin/df"; chmod +x "$T/bin/df"
export DF_SIZE=$((100 * GB))
fresh; DF_AVAIL=$((GB)) H 20260101T000000Z run
t "low disk: nothing is written and an alert is logged" bash -c "! ls $DEST/manager/*.tar.zst 2>/dev/null; grep -q 'event alert manager backup skipped: low disk' $T/events"
fresh; DF_AVAIL=$((50 * GB)) H 20260101T000000Z run; t "enough room: archives are made" bash -c "ls $DEST/manager/*.tar.zst"
fresh; DF_AVAIL=$((6 * GB)) H 20260101T000000Z run   # the 10 % reserve (10 GB) beats the 5 GB floor on a 100 GB disk
t "the reserve is 10 % of a big disk" bash -c "! ls $DEST/manager/*.tar.zst 2>/dev/null"
printf '[backup]\nreserve_gb = 2\n' >"$ROOT/etc/polarmanager/config.toml"; DF_AVAIL=$((6 * GB)) H 20260101T000000Z run
t "[backup] reserve_gb is honoured" bash -c "ls $DEST/manager/*.tar.zst"
fresh; DF_AVAIL=$((GB)) H 20260101T000000Z one game-mc1; rc=$?
[[ $rc == 3 ]] && ok "one: a skipped backup exits 3" || bad "one exit code $rc"
# older archives survive a skipped run
fresh; DF_AVAIL=$((50 * GB)) H 20260101T000000Z run; DF_AVAIL=$((GB)) H 20260102T000000Z run
[[ "$(count manager)" == 1 ]] && ok "a skipped run keeps the older archives" || bad "older archives: $(count manager)"
# a write that fails (full disk): the partial archive goes
fresh; DF_AVAIL=$((50 * GB)) H 20260101T000000Z run
printf '#!/usr/bin/env bash\nfor a; do case $a in *.tmp) echo partial >"$a";; esac; done; exit 2\n' >"$T/bin/tar"; chmod +x "$T/bin/tar"
DF_AVAIL=$((50 * GB)) H 20260102T000000Z run; rm -f "$T/bin/tar"
t "a failing write leaves no partial file and the old archive" bash -c "[ \"\$(ls -A $DEST/game-mc1 | wc -l)\" = 2 ] && ls $DEST/game-mc1/20260101T000000Z.tar.zst && grep -q 'event fail game-mc1 backup 20260102T000000Z failed' $T/events"
# max_total: 1 % of 100 GB is far below the archives; the oldest go, the newest of each target stays
printf '[backup]\nmax_total = 1\n' >"$ROOT/etc/polarmanager/config.toml"; head -c 3000000 /dev/urandom >"$ROOT/srv/polar-games/mc1/world/big.dat"
export DF_SIZE=$((GB / 100))   # 1 % = ~10 MB
for d in 01 02 03; do DF_AVAIL=$((50 * GB)) DF_SIZE=$((GB / 100)) H "202601${d}T000000Z" run; done
unset DF_SIZE; export DF_SIZE=$((100 * GB))
t "max_total deletes the oldest but never the newest of a target" bash -c "[ \"\$(ls $DEST/game-mc1/*.tar.zst | wc -l)\" -ge 1 ] && [ \"\$(ls $DEST/game-mc1/*.tar.zst | wc -l)\" -lt 3 ] && ls $DEST/game-mc1/20260103T000000Z.tar.zst $DEST/manager/20260103T000000Z.tar.zst $DEST/bot/20260103T000000Z.tar.zst"
rm -f "$T/bin/df"

# the folder: root/user-owned, 0711, never a symlink
fresh; H 20260101T000000Z run
[[ "$(stat -c %a "$DEST")" == 711 && "$(stat -c %a "$DEST/.work")" == 700 ]] && ok "the backup folder is 0711 (work folder 0700)" || bad "dest mode $(stat -c %a "$DEST")"
fresh; mkdir -p "$T/elsewhere"; ln -s "$T/elsewhere" "$DEST"; H 20260101T000000Z run; rc=$?
t "a symlinked backup folder is refused" bash -c "[ -z \"\$(ls -A $T/elsewhere)\" ]"
rm -f "$DEST"

# a shared folder is refused untouched; a foreign archive next to ours is never pruned or indexed
fresh; mkdir -p "$DEST/photos"; echo x >"$DEST/photos/a.tar.zst"; echo x >"$DEST/notes.txt"; chmod 0755 "$DEST"; H 20260101T000000Z run
t "a folder with other files is refused and left as it was" bash -c "[ \"\$(stat -c %a $DEST)\" = 755 ] && [ ! -e $DEST/manager ] && [ -e $DEST/photos/a.tar.zst ]"
fresh; H 20260101T000000Z run; echo x >"$DEST/manager/photos.tar.zst"; touch "$DEST/manager/.old.tmp" "$DEST/manager/.old.mig"; H 20260102T000000Z run
t "foreign archives are not indexed, partial files are cleaned" bash -c "[ -e $DEST/manager/photos.tar.zst ] && ! grep -q photos $DEST/index.txt && [ ! -e $DEST/manager/.old.tmp ] && [ ! -e $DEST/manager/.old.mig ]"

# [backup] dir in the config; archives in the old folder are moved (checksum checked), and a damaged one is not
fresh; export POLAR_BACKUP_DEST="$DEST"; DEST="$T/legacy" H 20260101T000000Z run
cp "$ROOT/etc/polarmanager/config.toml" "$T/cfg.bak"; printf '[backup]\ndir = "%s"\n' "$T/newdir" >"$ROOT/etc/polarmanager/config.toml"
cp -r "$T/legacy" "$T/legacy.copy"
( unset POLAR_BACKUP_DEST; DEST="$T/newdir"
  PATH="$T/bin:$PATH" POLAR_BACKUP_TEST=1 POLAR_BACKUP_TEST_TS=20260102T000000Z POLAR_BACKUP_ROOT="$ROOT" POLAR_BACKUP_SPOOL="$T/spool" POLAR_BACKUP_STATUS="$T/status" POLAR_BACKUP_LEGACY="$T/legacy" \
    POLAR_BACKUP_OWNER="$ME" POLAR_MANAGER_CONFIG="$ROOT/etc/polarmanager/config.toml" POLAR_BACKUP_RCON="$T/rcon" POLAR_BACKUP_PM="$T/pm" POLAR_BACKUP_SAVE_WAIT=0 bash "$HELPER" run >"$T/out" 2>&1 )
unset POLAR_BACKUP_DEST
t "[backup] dir: new archives there, the old ones moved and verified, nothing left behind" bash -c "ls $T/newdir/manager/20260101T000000Z.tar.zst $T/newdir/manager/20260102T000000Z.tar.zst && (cd $T/newdir/manager && sha256sum -c 20260101T000000Z.tar.zst.sha256) && ! ls $T/legacy/*/*.tar.zst 2>/dev/null && grep -q '^manager.20260101T000000Z' $T/newdir/index.txt"
rm -rf "$T/newdir" "$T/legacy" "$T/legacy.copy"

# restore
fresh; H 20260101T000000Z run; touch "$T/active-polar-game@mc1"
echo changed >"$ROOT/srv/polar-games/mc1/world/level.dat"; echo new >"$ROOT/srv/polar-games/mc1/world/added.dat"
REQ=restore-1; req op=restore target=game-mc1 ts=20260101T000000Z actor=cli:alice; H 20260102T000000Z requests
[[ "$(status)" == done && "$(cat "$ROOT/srv/polar-games/mc1/world/level.dat")" == original && ! -e $ROOT/srv/polar-games/mc1/world/added.dat && ! -e $ROOT/srv/polar-games/mc1.pre-restore && ! -e $T/spool/restore-1.req ]] && ok "restore: original back, later files gone, nothing left behind" || bad "restore: $(status) $(cat "$T/out")"
[[ "$(grep -E '^(stop|start) ' "$T/calls" | tr '\n' '|')" == "stop polar-game@mc1|start polar-game@mc1|" ]] && ok "restore stops the unit and starts it again" || bad "unit calls: $(tr '\n' '|' <"$T/calls")"
echo changed >"$ROOT/var/lib/polarbot/bot.txt"; REQ=restore-2; req op=restore target=bot ts=20260101T000000Z actor=cli:alice; H 20260102T000000Z requests
[[ "$(status)" == done && "$(cat "$ROOT/var/lib/polarbot/bot.txt")" == botdata ]] && ok "restore of a service target" || bad "restore bot: $(status)"
python3 -c 'import sqlite3,sys; c=sqlite3.connect(sys.argv[1]); c.execute("update t set v=\"changed\""); c.commit()' "$ROOT/var/lib/polarmanager/m.db"
REQ=restore-3; req op=restore target=manager ts=20260101T000000Z actor=cli:alice; H 20260102T000000Z requests
t "restore of the manager database" bash -c "[ \"\$(python3 -c 'import sqlite3,sys; print(sqlite3.connect(sys.argv[1]).execute(\"select v from t\").fetchone()[0])' $ROOT/var/lib/polarmanager/m.db)\" = original ]"
REQ=restore-4; req op=restore target=game-mc1 ts=20250101T000000Z actor=x; H 20260102T000000Z requests
[[ "$(status)" == "failed: no such backup" ]] && ok "restore of a missing backup is refused" || bad "missing: $(status)"

# a damaged archive and hostile archives (they hold data a game wrote)
fresh; H 20260101T000000Z run; echo junk >>"$DEST/game-mc1/20260101T000000Z.tar.zst"
REQ=restore-5; req op=restore target=game-mc1 ts=20260101T000000Z actor=x; H 20260102T000000Z requests
[[ "$(status)" == failed:*checksum* && "$(cat "$ROOT/srv/polar-games/mc1/world/level.dat")" == original ]] && ok "a damaged archive is refused" || bad "checksum: $(status)"
evil() { # evil NAME python-statement-adding-members: a valid, checksummed archive with a hostile member
  fresh; mkdir -p "$DEST/game-mc1"
  python3 - "$DEST/game-mc1/20260103T000000Z.tar" "$1" <<'PY'
import tarfile, io, sys
t = tarfile.open(sys.argv[1], "w")
d = tarfile.TarInfo("srv/polar-games/mc1"); d.type = tarfile.DIRTYPE; d.mode = 0o755; t.addfile(d)
kind = sys.argv[2]
if kind == "dotdot": i = tarfile.TarInfo("srv/polar-games/mc1/../../../etc/evil"); i.size = 1; t.addfile(i, io.BytesIO(b"x"))
if kind == "abs": i = tarfile.TarInfo("/etc/evil"); i.size = 1; t.addfile(i, io.BytesIO(b"x"))
if kind == "other": i = tarfile.TarInfo("etc/shadow"); i.size = 1; t.addfile(i, io.BytesIO(b"x"))
if kind == "link": i = tarfile.TarInfo("srv/polar-games/mc1/escape"); i.type = tarfile.SYMTYPE; i.linkname = "/etc"; t.addfile(i)
if kind == "linkup": i = tarfile.TarInfo("srv/polar-games/mc1/escape"); i.type = tarfile.SYMTYPE; i.linkname = "../../../etc"; t.addfile(i)
if kind == "ok-link": i = tarfile.TarInfo("srv/polar-games/mc1/world.link"); i.type = tarfile.SYMTYPE; i.linkname = "world"; t.addfile(i)
t.close()
PY
  zstd -q --rm "$DEST/game-mc1/20260103T000000Z.tar" -o "$DEST/game-mc1/20260103T000000Z.tar.zst"
  (cd "$DEST/game-mc1" && printf '%s  20260103T000000Z.tar.zst\n' "$(sha256sum 20260103T000000Z.tar.zst | cut -d' ' -f1)" >20260103T000000Z.tar.zst.sha256)
  REQ=restore-6; req op=restore target=game-mc1 ts=20260103T000000Z actor=x; H 20260104T000000Z requests
}
for k in dotdot abs other link linkup; do
  evil $k; [[ "$(status)" == failed:* && "$(cat "$ROOT/srv/polar-games/mc1/world/level.dat")" == original && ! -e $ROOT/etc/evil && ! -e $T/root/../evil ]] && ok "hostile archive ($k) refused, live data untouched" || bad "hostile archive $k: $(status)"
done
evil ok-link; [[ "$(status)" == done ]] && ok "a harmless relative link inside the world restores" || bad "ok-link: $(status) $(cat "$T/out")"

# hostile requests never reach tar or systemctl
hostile() { fresh; REQ="$1"; shift; req "$@"; H 20260101T000000Z requests; [[ "$(status)" == failed* && ! -s $T/calls && ! -d $DEST/game-mc1 ]] && ok "request refused: $REQ $*" || bad "request accepted: $REQ $* ($(status))"; }
hostile now-1 op=now 'target=game-../etc' actor=x
hostile now-2 op=now 'target=game-mc1;touch /tmp/pwned' actor=x
hostile now-3 op=now 'target=$(id)' actor=x
hostile restore-4 op=restore target=game-mc1 'ts=../../etc' actor=x
hostile restore-5 op=restore target=game-mc1 ts=20260101T000000Z extra=1 actor=x
hostile now-6 op=restore target=game-mc1 ts=20260101T000000Z actor=x
hostile restore-7 op=wipe target=all actor=x
fresh; REQ=now-8; req op=now target=game-mc1 actor=bob; H 20260101T000000Z requests
[[ "$(status)" == done && "$(count game-mc1)" == 1 ]] && ok "a valid backup request runs" || bad "now request: $(status)"
fresh; REQ=now-9; req op=now target=all actor=bob; H 20260101T000000Z requests
[[ "$(status)" == done && "$(count manager)" == 1 && "$(count bot)" == 1 ]] && ok "target all backs up everything" || bad "now all: $(status)"
fresh; mv "$T/spool" "$T/real"; ln -s "$T/real" "$T/spool"; REQ=now-10; req op=now target=all actor=x; H 20260101T000000Z requests
[[ ! -d $DEST/manager ]] && ok "a symlinked spool folder is refused" || bad "symlinked spool"
rm -rf "${T:?}/real" "${T:?}/spool"

echo "DONE ($FAILS failed)"; exit $((FAILS > 0))
