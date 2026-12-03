#!/usr/bin/env bash
# Runs INSIDE the container as user "tester" (with sudo), started by e2e-install.sh. The release is served on
# $POLARINSTALL_BASE_URL (http://127.0.0.1:8765), ~/token holds a fake Discord token. Prints "ok"/"FAIL" lines.
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$n"; else ok "$n"; fi; }
wait_for() { local i; for i in $(seq "${2:-60}"); do "${@:3}" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
installer() { curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- "$@"; }

# Container concession: DynamicUser (implied RemoveIPC / mount namespacing) cannot work inside a rootless
# container, so the unit runs as a static user there. Everything else in the unit stays as shipped.
sudo useradd --system --no-create-home polarbot
sudo mkdir -p /etc/systemd/system/polarbot.service.d
printf '[Service]\nDynamicUser=no\nUser=polarbot\n' | sudo tee /etc/systemd/system/polarbot.service.d/e2e.conf >/dev/null

# A command somebody else put at /usr/local/bin/polarmanager must survive the install.
echo foreign | sudo tee /usr/local/bin/polarmanager >/dev/null

# --- install: PolarBot + PolarManager + Minecraft (Paper + PolarBridge), no terminal, fake token
if installer --components polarbot,polarmanager,minecraft --yes --token-file ~/token >~/install.log 2>&1; then ok "install.sh exits 0"
else fail "install.sh exits 0"; tail -40 ~/install.log; exit 0; fi

t "polarbot unit enabled" systemctl is-enabled polarbot
t "polarmanager active" systemctl is-active polarmanager
t "polarmanager /healthz" wait_for x 30 curl -fs http://127.0.0.1:8080/healthz
# The bot cannot log in to Discord with a fake token; it must at least be running or retrying, not misconfigured.
t "polarbot reached Discord (fake token refused)" wait_for x 60 bash -c 'sudo journalctl -u polarbot --no-pager 2>&1 | grep -q "Discord closed the gateway"'
tn "polarbot: no config error" bash -c 'sudo journalctl -u polarbot --no-pager 2>&1 | grep -qiE "config(uration)? error|invalid config|unknown key"'
t "token not in any log" bash -c '! { sudo journalctl --no-pager; cat ~/install.log; } | grep -qF "$(cut -d. -f3 ~/token)"'

# --- PolarManager <-> game servers
t "polarmanager runs as polarmanager" bash -c '[ "$(ps -o user= -p "$(systemctl show -p MainPID --value polarmanager)")" = polarmanager ]'
t "game unit installed" test -f /etc/systemd/system/polar-game@.service
t "PolarBridge jar in plugins (version of the release)" sudo bash -c 'ls /srv/polar-games/mc1/plugins/PolarBridge-bukkit-*.jar'
t "its plugin.yml carries a version, not a placeholder" sudo python3 -I -c 'import zipfile,glob,re,sys; z=zipfile.ZipFile(glob.glob("/srv/polar-games/mc1/plugins/PolarBridge-bukkit-*.jar")[0]); sys.exit(0 if re.search(r"^version: .[0-9]+[.][0-9]+", z.read("plugin.yml").decode(), re.M) else 1)'
t "mc1 token handed over (where PolarBridge reads it)" sudo test -s /srv/polar-games/mc1/plugins/PolarBridge/polarmanager.token
t "manager config has mc1 client" sudo grep -q 'name = "mc1"' /etc/polarmanager/config.toml
t "a foreign /usr/local/bin/polarmanager is left alone" bash -c '[ "$(cat /usr/local/bin/polarmanager)" = foreign ]'
t "no EULA flag: eula is not accepted" bash -c '! sudo grep -q "^eula=true" /srv/polar-games/mc1/eula.txt'
sudo rm -f /usr/local/bin/polarmanager

# The update run accepts the Minecraft EULA with the explicit flag, which installs the command too; then Paper starts.
installer --components polarbot,polarmanager,minecraft --accept-minecraft-eula --yes --token-file ~/token >~/eula.log 2>&1 && ok "update run with --accept-minecraft-eula exits 0" || { fail "update run with --accept-minecraft-eula exits 0"; tail -20 ~/eula.log; }
t "eula=true after the flag" bash -c 'sudo grep -q "^eula=true" /srv/polar-games/mc1/eula.txt'
# Container concession (like polarbot): a bind mount inside the unit's tmpfs view needs real root.
sudo mkdir -p /etc/systemd/system/polar-game@mc1.service.d
printf '[Service]\nTemporaryFileSystem=\nBindPaths=\n' | sudo tee /etc/systemd/system/polar-game@mc1.service.d/99-e2e.conf >/dev/null
sudo systemctl daemon-reload
sudo systemctl start polar-game@mc1
t "paper starts and PolarBridge connects to PolarManager" wait_for x 240 bash -c 'sudo journalctl -u polarmanager --no-pager | grep -qE "client connected.*client=mc1 kind=polarcraft"'
t "PolarBridge reports connected to PolarManager" bash -c 'sudo journalctl -u polar-game@mc1 --no-pager | grep -q "PolarManager: connected as mc1"'

# A token delivered after the first start (rotation, reinstall) must land where PolarBridge reads it.
before="$(sudo sha256sum /srv/polar-games/mc1/plugins/PolarBridge/polarmanager.token | cut -d' ' -f1)"
mkdir -p ~/stage && curl -fsSL "$POLARINSTALL_BASE_URL/polarsystems-deploy.tar.gz" | tar xz -C ~/stage
curl -fsSL -o ~/stage/polarmanager.jar "$POLARINSTALL_BASE_URL/polarmanager.jar"
(cd ~/stage && sudo bash deploy/polarmanager/install.sh --rotate mc1) >~/rotate.log 2>&1 && ok "token rotation exits 0" || { fail "token rotation exits 0"; tail -8 ~/rotate.log; }
t "the rotated token is in plugins/PolarBridge/ (changed, and not left in plugins/PolarCraft/)" bash -c "[ \"\$(sudo sha256sum /srv/polar-games/mc1/plugins/PolarBridge/polarmanager.token | cut -d' ' -f1)\" != \"$before\" ] && ! sudo test -e /srv/polar-games/mc1/plugins/PolarCraft/polarmanager.token"

# --- the polarmanager command, from a fresh login shell of a normal user
t "polarmanager is on PATH in a login shell" bash -lc '[ "$(readlink -f "$(command -v polarmanager)")" = /usr/local/bin/polarmanager ]'
t "polarmanager --version" bash -lc 'polarmanager --version | grep -q "^polarmanager "'
t "polarmanager --help exits 0" bash -lc 'polarmanager --help | grep -q usage'
t "polarmanager --list-clients works or says how to elevate" bash -lc 'polarmanager --list-clients 2>&1 | grep -qE "mc1|sudo polarmanager"'
t "sudo polarmanager --list-clients lists the clients" bash -lc 'sudo polarmanager --list-clients | grep -q mc1'

# --- a second run (update) changes nothing that matters
installer --components polarbot,polarmanager --yes --token-file ~/token >~/update.log 2>&1 && ok "second install.sh run exits 0" || { fail "second install.sh run exits 0"; tail -20 ~/update.log; }
t "polarmanager still active after update" systemctl is-active polarmanager
# Rerun with --yes and nothing else is an update of what PolarInstall installed.
installer --yes --token-file ~/token >~/rerun.log 2>&1 && ok "plain rerun with --yes exits 0" || { fail "plain rerun with --yes exits 0"; tail -15 ~/rerun.log; }
t "the rerun found its own installation" grep -q "Installed by PolarInstall" ~/rerun.log
t "the rerun made a backup first" sudo bash -c 'ls /var/backups/polarinstall/*.tar.gz'
t "the bot keeps its stored token through an update" bash -c '[ "$(sudo ls /etc/polarbot/discord_token.cred | wc -l)" = 1 ]'

# --- release channels: <site>/staging/VERSION names a tag, whose install.sh (a marked copy here) runs; bad pointers are refused
sudo mkdir -p /srv/rel/staging /srv/rel/v9.9.9-rc.1 && sed '2i echo STAGING-SCRIPT-RAN >&2' /srv/rel/install.sh | sudo tee /srv/rel/v9.9.9-rc.1/install.sh >/dev/null
echo v9.9.9-rc.1 | sudo tee /srv/rel/staging/VERSION >/dev/null
sudo mkdir -p /srv/rel/nightly && echo v9.9.9-rc.1 | sudo tee /srv/rel/nightly/VERSION >/dev/null
sudo chmod -R a+rX /srv/rel
chan() { curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- --channel staging --plan "$@"; }
chan >~/chan.log 2>&1
t "--channel staging runs the release its VERSION names" grep -q STAGING-SCRIPT-RAN ~/chan.log
curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- --channel nightly --plan --no-countme >~/nightly.log 2>&1
t "--channel nightly resolves through its own pointer" grep -q STAGING-SCRIPT-RAN ~/nightly.log
t "--channel staging --plan still reaches PolarInstall" grep -q "Install PolarBot" ~/chan.log
t "countme (age bucket 1) is sent with the pointer request" bash -c '[ "$(grep -c "countme=1" /tmp/http.log)" = 1 ]'
chan >~/chan2.log 2>&1
t "the second request within a week carries no countme" bash -c '[ "$(grep -c "countme=" /tmp/http.log)" = 1 ]'
rm -f ~/.cache/polarinstall-countme; chan --no-countme >/dev/null 2>&1
t "--no-countme sends none" bash -c '[ "$(grep -c "countme=" /tmp/http.log)" = 1 ]'
echo 'v1.0; rm -rf /' | sudo tee /srv/rel/staging/VERSION >/dev/null
tn "a malformed VERSION pointer is refused" chan
tn "--channel bogus is refused" bash -c 'curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- --channel bogus --plan'

# --- an existing server: its platform is found and only the matching PolarBridge jar goes in
mk() { mkdir -p "$1" && (cd "$1" && shift && for f in "$@"; do mkdir -p "$(dirname "$f")"; : >"$f"; done); }
mk ~/srv/vel velocity.toml
mk ~/srv/fab server.properties fabric-server-launch.jar mods/fabric-api-1.jar
echo '{"currentVersion": "26.3.1"}' >~/srv/fab/version_history.json
mk ~/srv/neo server.properties libraries/net/neoforged/neoforge/26.3.0.1/x
mk ~/srv/pur server.properties purpur.yml
mk ~/srv/forge server.properties libraries/net/minecraftforge/x
mk ~/srv/old server.properties purpur.yml
echo '{"currentVersion": "1.21.4-1 (MC: 1.21.4)"}' >~/srv/old/version_history.json
for d in vel fab neo pur; do installer --components minecraft --minecraft-dir ~/srv/$d --yes >~/mc-$d.log 2>&1 && ok "--minecraft-dir $d exits 0" || { fail "--minecraft-dir $d exits 0"; tail -8 ~/mc-$d.log; }; done
t "fabric without Fabric API is warned about; with it, not" bash -c '! grep -q "no Fabric API" ~/mc-fab.log'
t "velocity needs no version" bash -c '! grep -q "could not read the Minecraft version" ~/mc-vel.log'
t "the jar is readable by the server user" bash -c 'cat ~/srv/vel/plugins/PolarBridge-velocity-*.jar >/dev/null'
t "the detected platform is named" bash -c 'grep -q "Purpur (bukkit)" ~/mc-pur.log && grep -q "fabric (fabric) 26.3.1" ~/mc-fab.log && grep -q "neoforge (neoforge) 26.3" ~/mc-neo.log'
installer --components minecraft --minecraft-dir ~/srv/forge --yes >~/mc-forge.log 2>&1; installer --components minecraft --minecraft-dir ~/srv/old --yes >~/mc-old.log 2>&1
t "velocity: jar in plugins/" bash -c 'ls ~/srv/vel/plugins/PolarBridge-velocity-*.jar'
t "fabric: jar in mods/" bash -c 'ls ~/srv/fab/mods/PolarBridge-fabric-*.jar'
t "neoforge: jar in mods/" bash -c 'ls ~/srv/neo/mods/PolarBridge-neoforge-*.jar'
t "purpur: the bukkit jar in plugins/" bash -c 'ls ~/srv/pur/plugins/PolarBridge-bukkit-*.jar'
t "the jar belongs to the server's owner" bash -c '[ "$(stat -c %U ~/srv/vel/plugins/PolarBridge-velocity-*.jar)" = tester ]'
t "nothing but the jar was added to the server folder" bash -c '[ "$(find ~/srv/vel -mindepth 1 | wc -l)" = 3 ]'
t "a Forge server is refused, with the reason" grep -q "Forge server: not supported" ~/mc-forge.log
t "Minecraft older than 26.x is refused, with the reason" grep -q "older than 26.x" ~/mc-old.log
t "nothing was written to the refused servers" bash -c '[ ! -e ~/srv/forge/plugins ] && [ ! -e ~/srv/forge/mods ] && [ ! -e ~/srv/old/plugins ]'

# A pseudo-terminal for the real flow: runs a command with a controlling tty, types the answers when their prompt shows.
cat > ~/pty.py <<'PY'
import os, pty, select, sys
cmd, pairs = sys.argv[1], sys.argv[2:]            # pairs: PROMPT TEXT, ANSWER, PROMPT TEXT, ANSWER ...
pid, fd = pty.fork()
if pid == 0:
    os.environ["TERM"] = "dumb"
    os.execvp("sh", ["sh", "-c", cmd])
seen = b""; todo = list(zip(pairs[0::2], pairs[1::2])); out = b""
while True:
    r, _, _ = select.select([fd], [], [], 60)
    if not r:
        os.kill(pid, 9); break
    try: d = os.read(fd, 4096)
    except OSError: break
    if not d: break
    out += d; seen += d
    if todo and todo[0][0].encode() in seen:
        os.write(fd, (todo[0][1] + "\n").encode()); seen = b""; todo.pop(0)
sys.stdout.write(out.decode(errors="replace"))
try: os.waitpid(pid, 0)
except ChildProcessError: pass
sys.exit(0 if not todo else 3)
PY
pty() { env -u POLARINSTALL_BASE_URL python3 -I ~/pty.py "$@"; }
# --- the interactive flow on a terminal (curl | sh with /dev/tty): the channel is the FIRST question, then the menu
sudo mkdir -p /srv/rel/stable && echo v9.9.9-rc.1 | sudo tee /srv/rel/stable/VERSION >/dev/null && sudo chmod -R a+rX /srv/rel
CMD='curl -fsSL "$POLARINSTALL_SITE/install.sh" | sh -s -- --no-countme'
pty "$CMD" "Release channel:" 1 "what now?" 5 >~/tty1.log 2>&1
t "the channel question comes first on a terminal (no --channel given)" grep -q "Release channel: 1) Stable (recommended)" ~/tty1.log
t "answering Stable runs the stable release's installer" grep -q STAGING-SCRIPT-RAN ~/tty1.log
t "a summary names what is already installed" grep -q "Already on this machine" ~/tty1.log
t "then the rerun menu follows (Quit changes nothing)" bash -c 'grep -q "what now?" ~/tty1.log && grep -q "Nothing was changed" ~/tty1.log'
t "the channel question precedes the rerun menu" bash -c '[ "$(grep -n "Release channel:" ~/tty1.log | head -1 | cut -d: -f1)" -lt "$(grep -n "what now?" ~/tty1.log | head -1 | cut -d: -f1)" ]'

# --- uninstall keeps config; --purge removes it
installer --uninstall --yes >~/uninstall.log 2>&1 && ok "--uninstall exits 0" || { fail "--uninstall exits 0"; tail -20 ~/uninstall.log; }
tn "polarbot unit gone" test -f /etc/systemd/system/polarbot.service
tn "polarmanager stopped" systemctl is-active polarmanager
tn "the polarmanager command is removed" test -e /usr/local/bin/polarmanager
tn "no polarmanager process left" pgrep -u polarmanager
tn "polarmanager unit gone" test -f /etc/systemd/system/polarmanager.service
t "config kept after plain uninstall" sudo test -d /etc/polarmanager
installer --uninstall --purge --yes >~/purge.log 2>&1 && ok "--uninstall --purge exits 0" || { fail "--uninstall --purge exits 0"; tail -20 ~/purge.log; }
tn "polarbot config purged" sudo test -e /etc/polarbot
tn "polarmanager config purged" sudo test -e /etc/polarmanager
tn "polarmanager data purged" sudo test -e /var/lib/polarmanager
echo DONE
