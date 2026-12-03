#!/usr/bin/env bash
# Runs INSIDE the container as "tester" (see e2e-backup.sh).
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$n"; else ok "$n"; fi; }
wait_for() { local i; for i in $(seq "${1}"); do "${@:2}" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }

# Stand-ins: the service users, a fake manager CLI that records `backup event`, a game unit that is just a process.
sudo useradd --system --no-create-home polarmanager; sudo useradd --system --no-create-home polargame
sudo install -d -o polarmanager -m 0700 /var/lib/polarmanager /var/lib/polarmanager/backup
sudo install -d /etc/polarmanager /srv/polar-games/mc1/world /var/lib/polarbot /etc/polarbot
printf '[backup]\nkeep = 5\n' | sudo tee /etc/polarmanager/config.toml >/dev/null
echo original | sudo tee /srv/polar-games/mc1/world/level.dat >/dev/null; sudo chown -R polargame /srv/polar-games/mc1
sudo python3 -c 'import sqlite3; c=sqlite3.connect("/var/lib/polarmanager/polarmanager.db"); c.execute("create table t(v)"); c.execute("insert into t values (\"original\")"); c.commit()'
sudo chown polarmanager /var/lib/polarmanager/polarmanager.db
sudo touch /run/e2e-events; sudo chmod 666 /run/e2e-events
printf '#!/bin/sh\necho "$@" >> /run/e2e-events\n' | sudo tee /usr/local/bin/polarmanager >/dev/null; sudo chmod +x /usr/local/bin/polarmanager
printf '#!/bin/sh\nexit 0\n' | sudo tee /usr/local/sbin/polar-game-rcon >/dev/null; sudo chmod +x /usr/local/sbin/polar-game-rcon
printf '[Service]\nExecStart=/bin/sleep infinity\n' | sudo tee /etc/systemd/system/polar-game@.service >/dev/null
sudo systemctl daemon-reload

(cd /srv/checkout && sudo bash deploy/polarmanager/install-backup-helper.sh) >~/install.log 2>&1 && ok "install-backup-helper.sh exits 0" || { fail "install-backup-helper.sh exits 0"; tail ~/install.log; }
t "the daily timer is active and persistent" bash -c 'systemctl is-active polar-backup.timer && systemctl cat polar-backup.timer | grep -q "Persistent=true" && systemctl cat polar-backup.timer | grep -q "RandomizedDelaySec"'
t "the request path unit is watching" systemctl is-active polar-backup-request.path
t "the helper is root-owned" bash -c '[ "$(stat -c %U /usr/local/lib/polarsystems/polar-backup)" = root ]'

# the daily run (the timer's service), game stopped
sudo systemctl start polar-backup.service && ok "polar-backup.service (the daily run) exits 0" || { fail "daily run"; sudo journalctl -u polar-backup --no-pager | tail -20; }
t "archives for manager and the game, 0600, checksummed" bash -c 'sudo bash -c "ls /var/backups/polarsystems/manager/*.tar.zst /var/backups/polarsystems/game-mc1/*.tar.zst >/dev/null && [ \"\$(stat -c %a /var/backups/polarsystems/game-mc1/*.tar.zst)\" = 600 ] && cd /var/backups/polarsystems/game-mc1 && sha256sum -c *.sha256"'
t "the index is readable by anyone" bash -c 'grep -q "^game-mc1" /var/backups/polarsystems/index.txt'
t "outcomes were reported to the event log command" grep -q "^backup event ok game-mc1" /run/e2e-events
TS="$(cut -f2 < <(grep '^game-mc1' /var/backups/polarsystems/index.txt | head -1))"

# modify the world, then restore it through a request from the unprivileged user (path unit -> root helper), server running
sudo systemctl start polar-game@mc1; echo changed | sudo tee /srv/polar-games/mc1/world/level.dat >/dev/null; echo new | sudo tee /srv/polar-games/mc1/world/added.dat >/dev/null
printf 'op=restore\ntarget=game-mc1\nts=%s\nactor=e2e\n' "$TS" | sudo -u polarmanager tee /var/lib/polarmanager/backup/restore-1.req >/dev/null
t "the restore request is processed" wait_for 60 bash -c 'grep -q "^done" /run/polar-backup/restore-1.status'
t "original data is back, later files are gone" bash -c '[ "$(sudo cat /srv/polar-games/mc1/world/level.dat)" = original ] && ! sudo test -e /srv/polar-games/mc1/world/added.dat && ! sudo test -e /srv/polar-games/mc1.pre-restore'
t "the world keeps its owner" bash -c '[ "$(stat -c %U /srv/polar-games/mc1/world/level.dat)" = polargame ]'
t "the server was started again" bash -c '[ "$(systemctl is-active polar-game@mc1)" = active ]'
sudo systemctl stop polar-game@mc1

# the manager's own database: online backup, restore
sudo python3 -c 'import sqlite3; c=sqlite3.connect("/var/lib/polarmanager/polarmanager.db"); c.execute("update t set v=\"changed\""); c.commit()'
MTS="$(grep '^manager' /var/backups/polarsystems/index.txt | head -1 | cut -f2)"
printf 'op=restore\ntarget=manager\nts=%s\nactor=e2e\n' "$MTS" | sudo -u polarmanager tee /var/lib/polarmanager/backup/restore-2.req >/dev/null
t "manager restore is processed" wait_for 60 bash -c 'grep -q "^done" /run/polar-backup/restore-2.status'
t "the database is the original again, still owned by polarmanager" bash -c '[ "$(sudo python3 -c "import sqlite3; print(sqlite3.connect(\"/var/lib/polarmanager/polarmanager.db\").execute(\"select v from t\").fetchone()[0])")" = original ] && [ "$(sudo stat -c %U /var/lib/polarmanager/polarmanager.db)" = polarmanager ]'

# retention through the real timer unit: 8 more runs, a different second each; only the newest 5 stay
for i in $(seq 8); do sleep 1.1; sudo systemctl start polar-backup.service; done
t "retention keeps exactly 5 per target" sudo bash -c 'cd /var/backups/polarsystems && [ "$(ls game-mc1/*.tar.zst | wc -l)" = 5 ] && [ "$(ls manager/*.tar.zst | wc -l)" = 5 ] && [ "$(ls game-mc1/*.sha256 | wc -l)" = 5 ]'
t "the index lists exactly those" bash -c '[ "$(grep -c "^game-mc1" /var/backups/polarsystems/index.txt)" = 5 ]'

# privilege boundary
tn "polarmanager cannot read the archives" sudo -u polarmanager sh -c 'cat /var/backups/polarsystems/manager/*.tar.zst'
tn "polarmanager cannot write into the backup folder" sudo -u polarmanager touch /var/backups/polarsystems/x
t "a hostile request is refused and nothing runs" bash -c '
  printf "op=now\ntarget=game-mc1;touch /tmp/pwned\nts=none\nactor=x\n" | sudo -u polarmanager tee /var/lib/polarmanager/backup/now-9.req >/dev/null
  for i in $(seq 30); do [ -s /run/polar-backup/now-9.status ] && break; sleep 1; done
  grep -q "^failed" /run/polar-backup/now-9.status && ! test -e /tmp/pwned'
t "a restore of a tampered archive is refused" bash -c '
  f=$(sudo bash -c "ls /var/backups/polarsystems/game-mc1/*.tar.zst" | head -1); ts=$(basename "$f" .tar.zst); echo junk | sudo tee -a "$f" >/dev/null
  printf "op=restore\ntarget=game-mc1\nts=%s\nactor=x\n" "$ts" | sudo -u polarmanager tee /var/lib/polarmanager/backup/restore-3.req >/dev/null
  for i in $(seq 30); do [ -s /run/polar-backup/restore-3.status ] && break; sleep 1; done
  grep -q "checksum" /run/polar-backup/restore-3.status'
# a full disk: [backup] dir on a tiny filesystem (a 64 MB tmpfs mounted by e2e-backup.sh). Nothing may be written there, the old archives stay where they are.
t "install-backup-helper.sh wrote [backup] dir into the config" grep -q '^dir = "/' /etc/polarmanager/config.toml
sudo sed -i 's|^dir = .*|dir = "/srv/tiny/b"|' /etc/polarmanager/config.toml
BEFORE="$(sudo ls /var/backups/polarsystems/game-mc1 | wc -l)"
: >/run/e2e-events
sudo systemctl start polar-backup.service && fail "a run with no room fails" || ok "a run with no room fails (the service exits non-zero)"
t "nothing was written to the tiny disk" bash -c '! sudo find /srv/tiny -name "*.tar.zst" | grep -q .'
t "the old archives were not touched" bash -c '[ "$(sudo ls /var/backups/polarsystems/game-mc1 | wc -l)" = '"$BEFORE"' ]'
t "an alert reached the event log" grep -q "^backup event alert" /run/e2e-events
# a roomy dir: the old archives move there (checksum checked) and new ones land there
sudo sed -i 's|^dir = .*|dir = "/srv/polar-backups"|' /etc/polarmanager/config.toml
sudo systemctl start polar-backup.service && ok "the run with room succeeds" || { fail "the run with room"; sudo journalctl -u polar-backup --no-pager | tail -8; }
t "old archives moved (the tampered one stays behind), folder 0711 root-owned" bash -c 'sudo bash -c "ls /srv/polar-backups/game-mc1/*.tar.zst >/dev/null && [ \"\$(ls /var/backups/polarsystems/game-mc1/*.tar.zst | wc -l)\" = 1 ] && [ \"\$(stat -c %a /srv/polar-backups)\" = 711 ] && [ \"\$(stat -c %U /srv/polar-backups)\" = root ] && cd /srv/polar-backups/game-mc1 && sha256sum -c *.sha256"'
t "the index follows the new folder" grep -q "^game-mc1" /srv/polar-backups/index.txt
echo DONE
