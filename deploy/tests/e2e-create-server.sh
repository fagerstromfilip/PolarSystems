#!/usr/bin/env bash
# Runs INSIDE the container as "tester" (see e2e-install.sh): create a game server with `polarmanager server create`,
# watch it come up and connect PolarBridge to PolarManager, control it, and check that the privilege boundary holds.
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$n"; else ok "$n"; fi; }
wait_for() { local i; for i in $(seq "${2:-60}"); do "${@:3}" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
installer() { curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- "$@"; }

# Container concessions (see e2e-install-inside.sh): a static bot user, no mount namespacing for any game unit.
sudo useradd --system --no-create-home polarbot
sudo mkdir -p /etc/systemd/system/polarbot.service.d /etc/systemd/system/polar-game@.service.d
printf '[Service]\nDynamicUser=no\nUser=polarbot\n' | sudo tee /etc/systemd/system/polarbot.service.d/e2e.conf >/dev/null
printf '[Service]\nTemporaryFileSystem=\nBindPaths=\n' | sudo tee /etc/systemd/system/polar-game@.service.d/99-e2e.conf >/dev/null

sudo apt-get update -qq >/dev/null 2>&1; sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq jq >/dev/null 2>&1 || sudo dnf install -y -q jq >/dev/null 2>&1   # a specific Paper version needs jq
installer --components polarbot,polarmanager,minecraft --yes --token-file ~/token >~/install.log 2>&1 && ok "install.sh exits 0" || { fail "install.sh exits 0"; tail -30 ~/install.log; echo DONE; exit 0; }
t "the helper's path unit is watching" systemctl is-active polar-game-create.path
t "the helper and its checkout are root-owned" bash -c '[ "$(stat -c %U /usr/local/lib/polarsystems/polar-game-create)" = root ] && [ "$(stat -c %U /usr/local/lib/polarsystems/checkout/deploy/games/install-paper.sh)" = root ]'
t "a PolarBridge jar is staged for new servers" test -s /usr/local/lib/polarsystems/checkout/PolarBridge-bukkit.jar

# --- the EULA is explicit
tn "no --accept-eula and no terminal: refused" sudo polarmanager server create mc2
t "...and nothing was queued or created" bash -c '! sudo test -e /srv/polar-games/mc2 && ! sudo ls /var/lib/polarmanager/create/*.req'
tn "a bad name is refused before anything happens" sudo polarmanager server create 'Bad Name' --accept-eula
tn "an existing server cannot be created again" sudo polarmanager server create mc1 --accept-eula

# --- create -> started -> PolarBridge connected
sudo polarmanager server create mc2 --accept-eula --memory 2G >~/create.log 2>&1 && ok "polarmanager server create mc2 exits 0" || { fail "polarmanager server create mc2 exits 0"; tail -20 ~/create.log; sudo journalctl -u polar-game-create --no-pager | tail -30; }
t "its own folder, env and a port of its own" bash -c 'sudo test -d /srv/polar-games/mc2 && sudo test -f /etc/polar-games/mc2.env && p="$(sudo sed -n "s/^server-port=//p" /srv/polar-games/mc2/server.properties)" && [ -n "$p" ] && [ "$p" != "$(sudo sed -n "s/^server-port=//p" /srv/polar-games/mc1/server.properties)" ]'
t "the EULA was accepted by the request" bash -c 'sudo grep -q "^eula=true" /srv/polar-games/mc2/eula.txt'
t "registered with PolarManager (client and game)" bash -c 'sudo grep -q "name = \"mc2\"" /etc/polarmanager/config.toml && sudo grep -q "id = \"mc2\"" /etc/polarmanager/config.toml'
t "PolarManager is up again" wait_for x 60 systemctl is-active polarmanager
t "the new server is running" wait_for x 60 bash -c '[ "$(systemctl is-active polar-game@mc2)" = active ]'
t "PolarBridge connects to PolarManager as mc2" wait_for x 300 bash -c 'sudo journalctl -u polarmanager --no-pager | grep -qE "client connected.*client=mc2 kind=polarcraft"'
t "server status sees it" bash -c 'sudo polarmanager server status mc2 | grep -q "mc2"'
t "server list shows both" bash -c 'sudo polarmanager server list | grep -q "^mc2" && sudo polarmanager server list | grep -q "^mc1"'

# --- server set: icon, a Paper version swap, a channel rename and back (mc3 is a 1.21.4 server, so 1.21.8 is a real upgrade)
python3 -I -c 'import struct, sys, zlib
w, h = 200, 100
c = lambda k, d: struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d) & 0xffffffff)
sys.stdout.buffer.write(b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress((b"\x00" + b"\xc0\x20\x20" * w) * h)) + c(b"IEND", b""))' >/tmp/icon.png
chmod 0644 /tmp/icon.png
sudo polarmanager server set mc2 --icon /tmp/icon.png >~/icon.log 2>&1 && ok "set --icon exits 0" || { fail "set --icon exits 0"; tail -5 ~/icon.log; }
t "server-icon.png: 64x64 PNG, the server user's, 0644, restart not needed" bash -c 'f=/srv/polar-games/mc2/server-icon.png; [ "$(sudo stat -c "%U %a" $f)" = "polargame 644" ] && [ "$(sudo od -An -tx1 -j16 -N8 $f | tr -d " \n")" = 0000004000000040 ] && [ "$(sudo stat -c %s $f)" -le 65536 ] && [ "$(systemctl is-active polar-game@mc2)" = active ]'
tn "an icon that is not a picture is refused by the manager" bash -c 'echo hello >/tmp/bad.png; sudo polarmanager server set mc2 --icon /tmp/bad.png'
tn "...and so is a PNG that claims to be gigantic" bash -c 'printf "\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR\x00\x01\x86\xa0\x00\x01\x86\xa0\x08\x02\x00\x00\x00\x00\x00\x00\x00" >/tmp/huge.png; sudo polarmanager server set mc2 --icon /tmp/huge.png'
t "a hostile set request (shell metacharacters in the version) is refused by the helper and nothing runs" bash -c '
  printf "id=mc2\nop=set\nversion=1.21;touch /tmp/pwned2\n" | sudo -u polarmanager tee /var/lib/polarmanager/create/mc2.req >/dev/null
  for i in $(seq 30); do grep -q "^failed" /run/polar-game-create/mc2.status 2>/dev/null && break; sleep 1; done
  grep -q "^failed: bad version" /run/polar-game-create/mc2.status && ! test -e /tmp/pwned2'

sudo polarmanager server create mc3 --accept-eula --memory 2G --version 1.21.4 >~/create3.log 2>&1 && ok "create mc3 --version 1.21.4 exits 0" || { fail "create mc3 --version 1.21.4 exits 0"; tail -20 ~/create3.log; }
t "mc3 runs 1.21.4 and the manager knows its version" bash -c 'sudo readlink /srv/polar-games/mc3/server.jar | grep -q "^paper-1.21.4-" && [ "$(cat /etc/polar-games/mc3.version)" = 1.21.4 ]'
t "mc3 has made its world" wait_for x 600 sudo test -f /srv/polar-games/mc3/world/level.dat
sudo polarmanager server set mc3 --version 1.21.8 >~/set3.log 2>&1 && ok "set --version 1.21.8 exits 0" || { fail "set --version 1.21.8 exits 0"; tail -20 ~/set3.log; sudo journalctl -u polar-game-create --no-pager | tail -30; }
t "the jar is swapped, the world and the config are kept" bash -c 'sudo readlink /srv/polar-games/mc3/server.jar | grep -q "^paper-1.21.8-" && sudo test -f /srv/polar-games/mc3/world/level.dat && sudo test -f /srv/polar-games/mc3/server.properties && [ "$(cat /etc/polar-games/mc3.version)" = 1.21.8 ]'
t "a backup of the world was made first" sudo bash -c 'ls /var/backups/polarsystems/game-mc3/*.tar.zst'
t "the server is running again" wait_for x 60 bash -c '[ "$(systemctl is-active polar-game@mc3)" = active ]'

# A staging release on the site this machine was installed from: the same tarball under a pre-release tag and a pointer.
sudo bash -c 'cd /srv/rel && mkdir -p staging stable v0.0.2-rc.1 v0.0.3 && for d in v0.0.2-rc.1 v0.0.3; do cp polarsystems-deploy.tar.gz SHA256SUMS $d/; done && echo v0.0.2-rc.1 >staging/VERSION && echo v0.0.3 >stable/VERSION'
t "a rename onto a name that exists is refused and changes nothing" bash -c 'sudo mkdir /srv/polar-games/mc3-staging; if sudo polarmanager server set mc3 --channel staging; then r=1; else r=0; fi; sudo rmdir /srv/polar-games/mc3-staging; [ "$(systemctl is-active polar-game@mc3)" = active ] && exit $r; exit 1'
sudo polarmanager server set mc3 --channel staging >~/chan.log 2>&1 && ok "set --channel staging exits 0" || { fail "set --channel staging exits 0"; tail -20 ~/chan.log; sudo journalctl -u polar-game-create --no-pager | tail -40; }
t "mc3 became mc3-staging: folder (with its world), env, unit and manager config" bash -c 'sudo test -f /srv/polar-games/mc3-staging/world/level.dat && ! sudo test -e /srv/polar-games/mc3 && test -f /etc/polar-games/mc3-staging.env && ! test -e /etc/polar-games/mc3.env && sudo grep -q "^name = \"mc3-staging\"" /etc/polarmanager/config.toml && sudo grep -q "^id = \"mc3-staging\"" /etc/polarmanager/config.toml && sudo grep -q "client_mc3_staging" /etc/polarmanager/config.toml && ! sudo grep -q "\"mc3\"" /etc/polarmanager/config.toml'
t "the client token credential moved with it" bash -c 'sudo test -f /etc/polarmanager/client_mc3_staging.cred && ! sudo test -e /etc/polarmanager/client_mc3.cred'
t "PolarBridge is the one from the staging release and names the new client" bash -c 'sudo bash -c "ls /srv/polar-games/mc3-staging/plugins/PolarBridge-bukkit-*.jar" >/dev/null && sudo grep -q "client: \"mc3-staging\"" /srv/polar-games/mc3-staging/plugins/PolarBridge/config.yml'
t "PolarManager is up again and the renamed server runs" wait_for x 120 bash -c '[ "$(systemctl is-active polarmanager)" = active ] && [ "$(systemctl is-active polar-game@mc3-staging)" = active ]'
t "PolarBridge connects to PolarManager as mc3-staging (same token)" wait_for x 300 bash -c 'sudo journalctl -u polarmanager --no-pager | grep -qE "client connected.*client=mc3-staging kind=polarcraft"'
t "server list shows the new id and not the old one" bash -c 'sudo polarmanager server list | grep -q "^mc3-staging" && ! sudo polarmanager server list | grep -q "^mc3\s"'
# wrapper: every jar command passes, an icon in the caller's private home is readable, `update` refreshes PolarBridge from the channel
t "help and manual work through the wrapper" bash -c 'polarmanager help | grep -q . && polarmanager manual | grep -q .'
t "backup list passes through the wrapper" sudo polarmanager backup list
mkdir -m 0700 ~/priv && cp /tmp/icon.png ~/priv/i.png
t "set --icon from a private home folder works (read as the caller)" sudo polarmanager server set mc2 --icon ~/priv/i.png
t "...and the spool copy is gone" bash -c '! ls /tmp/polarmanager-icon.* 2>/dev/null'
sudo bash -c 'cd /srv/rel && mkdir -p v0.0.2-rc.2 && cp polarsystems-deploy.tar.gz SHA256SUMS v0.0.2-rc.2/ && echo v0.0.2-rc.2 >staging/VERSION'
sudo sh -c 'rm -f /srv/polar-games/mc3-staging/plugins/PolarBridge*.jar'
sudo polarmanager update mc3-staging >~/upd.log 2>&1 && ok "update mc3-staging exits 0" || { fail "update mc3-staging exits 0"; tail -20 ~/upd.log; }
sudo ls /srv/polar-games/mc3-staging/plugins >~/plugins.log 2>&1
t "PolarBridge was put back from the channel, and names the staging client (the join warning follows the name)" bash -c 'sudo sh -c "ls /srv/polar-games/mc3-staging/plugins/PolarBridge*.jar" >/dev/null && sudo grep -q "client: \"mc3-staging\"" /srv/polar-games/mc3-staging/plugins/PolarBridge/config.yml'
t "the server runs again after the update" wait_for x 120 bash -c '[ "$(systemctl is-active polar-game@mc3-staging)" = active ]'
sudo polarmanager log --since 1h >~/events2.log 2>&1 && ok "log --since 1h exits 0" || fail "log --since 1h exits 0"
t "the event log is short and has no status-poll lines" bash -c '[ "$(wc -l <~/events2.log)" -lt 100 ] && ! grep -qE "polarbot-status|	console	.*(tps|version)$" ~/events2.log'
sudo polarmanager server set mc3-staging --channel stable >~/chan2.log 2>&1 && ok "set --channel stable renames it back" || { fail "set --channel stable renames it back"; tail -20 ~/chan2.log; sudo journalctl -u polar-game-create --no-pager | tail -40; }
t "...mc3 again, world intact" bash -c 'sudo test -f /srv/polar-games/mc3/world/level.dat && ! sudo test -e /srv/polar-games/mc3-staging && sudo grep -q "client_mc3\"" /etc/polarmanager/config.toml'
t "...and runs with its old client name again" wait_for x 120 bash -c '[ "$(systemctl is-active polar-game@mc3)" = active ] && sudo grep -q "client: \"mc3\"" /srv/polar-games/mc3/plugins/PolarBridge/config.yml'
sudo polarmanager server stop mc3 >/dev/null 2>&1 || sudo systemctl stop polar-game@mc3

# --- stop / start from the CLI (the service user controls units through polkit, whose daemon cannot run in a rootless container)
if systemctl is-active polkit >/dev/null 2>&1; then
  sudo polarmanager server stop mc2 >/dev/null 2>&1 && ok "server stop exits 0" || fail "server stop exits 0"
  t "stopped" wait_for x 60 bash -c '[ "$(systemctl is-active polar-game@mc2)" != active ]'
  sudo polarmanager server start mc2 >/dev/null 2>&1 && ok "server start exits 0" || fail "server start exits 0"
  t "started again" wait_for x 60 bash -c '[ "$(systemctl is-active polar-game@mc2)" = active ]'
  sudo polarmanager server stop mc2 >/dev/null 2>&1
else
  echo "note server stop/start skipped: polkit does not run in this container (covered by the unit tests)"
  sudo polarmanager server stop mc2 >/dev/null 2>&1
fi
sudo polarmanager log --since 1h >~/events.log 2>&1
t "the event log has the set, with the actor"  bash -c 'grep -q "server_set" ~/events.log'
t "the event log has the create, with the actor" bash -c 'grep -q "server_create" ~/events.log && grep -q "cli:tester" ~/events.log'
grep -q "^note" /dev/null; t "...and the stop (when polkit ran)" bash -c 'systemctl is-active polkit >/dev/null || exit 0; grep -q "server_control" ~/events.log'

# --- the privilege boundary
tn "polarmanager (the service user) has no root: cannot write /etc" sudo -u polarmanager touch /etc/polarmanager/x
t "a hostile request file is refused and nothing runs" bash -c '
  printf "id=mc9\ntype=paper\nversion=latest;touch /tmp/pwned\nmemory_gb=4\nport=auto\neula=accepted\n" | sudo -u polarmanager tee /var/lib/polarmanager/create/mc9.req >/dev/null
  for i in $(seq 30); do [ "$(cat /run/polar-game-create/mc9.status 2>/dev/null)" ] && break; sleep 1; done
  grep -q "^failed" /run/polar-game-create/mc9.status && ! test -e /tmp/pwned && ! sudo test -e /srv/polar-games/mc9'
tn "the service user cannot start other units through polkit" sudo -u polarmanager systemctl --no-ask-password start systemd-journald-audit.socket
echo DONE
