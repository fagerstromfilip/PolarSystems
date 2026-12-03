#!/usr/bin/env bash
# Runs INSIDE the container as "tester" (see e2e-install.sh). The owner's real server has hand-deployed instances;
# this seeds that layout with the deploy scripts (polarbot, polarbot-testing, polarmanager, a game unit), then checks
# that PolarInstall changes none of it: a run, --uninstall --purge, and (with --adopt) a backup before updating in place.
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$n"; else ok "$n"; fi; }
installer() { curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- "$@"; }

# Container concession (see e2e-install-inside.sh): static users instead of DynamicUser, no mount namespacing for games.
for u in polarbot polarbot-testing; do
  sudo useradd --system --no-create-home "$u"
  sudo mkdir -p "/etc/systemd/system/$u.service.d"
  printf '[Service]\nDynamicUser=no\nUser=%s\n' "$u" | sudo tee "/etc/systemd/system/$u.service.d/e2e.conf" >/dev/null
done

# --- the hand-deployed layout, as deploy.sh + install scripts leave it
mkdir -p ~/stage && cd ~/stage || exit 1
for f in polarbot.jar polarmanager.jar polarsystems-deploy.tar.gz; do curl -fsSL -o "$f" "$POLARINSTALL_BASE_URL/$f"; done
tar xzf polarsystems-deploy.tar.gz
jre="$(curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | grep -o "OpenJDK25U-jre_$(uname -m | sed 's/x86_64/x64/')_linux[A-Za-z0-9._-]*" | head -1)"
mkdir -p jre.x && curl -fsSL "$POLARINSTALL_SITE/jre/$jre" | tar xz -C jre.x && mv jre.x/* jre
{
  sudo bash deploy/linux/deps.sh --java --jre ~/stage/jre &&
  sudo bash deploy/install.sh --no-oauth --token-file ~/token &&
  sudo bash deploy/install.sh --instance testing --no-oauth --token-file ~/token &&
  sudo bash deploy/polarmanager/install.sh --config-template deploy/polarmanager/config-standalone.toml &&
  sudo bash deploy/games/install-paper.sh --accept-eula --heap 1G --no-start --jre ~/stage/jre &&
  sudo bash deploy/games/install-polarbridge.sh mc1 polarbridge &&
  sudo bash deploy/games/register-game.sh minecraft
} >~/seed.log 2>&1 && ok "seeded the hand-deployed layout" || { fail "seeded the hand-deployed layout"; tail -20 ~/seed.log; echo DONE; exit 0; }
cd ~ || exit 1

# Everything PolarInstall could touch, as hashes (databases and logs change by themselves, so they are listed, not hashed).
snap() {
  sudo bash -c '
    cd /
    find etc/polarbot etc/polarbot-testing etc/polarmanager etc/polar-games etc/systemd/system/polar* \
      opt/polarbot opt/polarbot-testing opt/polarmanager usr/local/lib/polar-games \
      srv/polar-games/mc1/server.properties srv/polar-games/mc1/eula.txt srv/polar-games/mc1/plugins/PolarBridge* srv/polar-games/mc1/plugins/PolarCraft* \
      usr/local/sbin/polar-game-apply usr/local/sbin/polar-game-rcon usr/local/bin/polarmanager \
      -xdev -print0 2>/dev/null | sort -z | while IFS= read -r -d "" f; do
        if [ -f "$f" ]; then echo "$(stat -c "%a %U:%G" "$f") $(sha256sum "$f")"; else echo "$(stat -c "%a %U:%G %n" "$f")"; fi
      done
    find opt/polarsystems var/lib/polarbot var/lib/polarbot-testing var/lib/private/polarbot var/lib/private/polarbot-testing var/lib/polarmanager -xdev 2>/dev/null | sort'
}
snap >~/before.snap
mpid="$(systemctl show -p MainPID --value polarmanager)"
t "seed is not empty" test "$(wc -l <~/before.snap)" -gt 40

# --- default run: existing components are found and left alone
installer --components polarbot,polarmanager,minecraft --yes --token-file ~/token >~/run.log 2>&1 && ok "run exits 0" || { fail "run exits 0"; tail -15 ~/run.log; }
t "it says what it found and left alone" grep -q "left alone" ~/run.log
snap >~/after.snap
t "nothing changed after the run" diff -q ~/before.snap ~/after.snap
t "polarmanager was not restarted" test "$mpid" = "$(systemctl show -p MainPID --value polarmanager)"
tn "no ownership marker written (nothing was installed)" sudo test -e /var/lib/polarinstall/installed
installer --components polarbot,polarmanager,minecraft --plan >~/plan.log 2>&1
t "--plan lists what is left alone and changes nothing" grep -q "left alone" ~/plan.log
snap | diff -q ~/before.snap - >/dev/null && ok "nothing changed after --plan" || fail "nothing changed after --plan"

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
# --- the interactive flow with hand-deployed components present: channel first, a summary, then the plain menu
sudo mkdir -p /srv/rel/stable /srv/rel/v9.9.9-rc.1 && sed '2i echo STAGING-SCRIPT-RAN >&2' /srv/rel/install.sh | sudo tee /srv/rel/v9.9.9-rc.1/install.sh >/dev/null
echo v9.9.9-rc.1 | sudo tee /srv/rel/stable/VERSION >/dev/null; sudo chmod -R a+rX /srv/rel
pty 'curl -fsSL "$POLARINSTALL_SITE/install.sh" | sh -s -- --no-countme' "Release channel:" 1 "what should be installed" 5 >~/tty1.log 2>&1
t "channel question first, then the menu" bash -c '[ "$(grep -n "Release channel:" ~/tty1.log | head -1 | cut -d: -f1)" -lt "$(grep -n "what should be installed" ~/tty1.log | head -1 | cut -d: -f1)" ]'
t "the summary says the hand-deployed components are left alone" grep -q "not installed by PolarInstall: left alone" ~/tty1.log
t "Everything says it leaves out the game servers" grep -q "not the game servers" ~/tty1.log
snap | diff -q ~/before.snap - >/dev/null && ok "the interactive plan changed nothing" || fail "the interactive plan changed nothing"

# --- uninstall never removes what it did not install
installer --uninstall --purge --yes >~/un.log 2>&1 && ok "--uninstall --purge exits 0" || { fail "--uninstall --purge exits 0"; tail -15 ~/un.log; }
t "uninstall says nothing was installed by PolarInstall" grep -q "Nothing installed by PolarInstall" ~/un.log
snap >~/after2.snap
t "nothing changed after uninstall --purge" diff -q ~/before.snap ~/after2.snap
t "polarbot.service, polarbot-testing and polarmanager still exist" bash -c 'for u in polarbot polarbot-testing polarmanager; do test -f /etc/systemd/system/$u.service || exit 1; done'

# --- --adopt: updates in place with a backup, keeps config, credentials and data
installer --components polarbot,polarmanager --adopt --yes --token-file ~/token >~/adopt.log 2>&1 && ok "--adopt exits 0" || { fail "--adopt exits 0"; tail -15 ~/adopt.log; }
t "a backup was made first" sudo bash -c 'ls /var/backups/polarinstall/*.tar.gz'
snap >~/after3.snap
same() { diff <(grep -- "$1" ~/before.snap) <(grep -- "$1" ~/after3.snap); }
t "config.toml of the bot is unchanged" same " etc/polarbot/config.toml"
t "credentials are unchanged" same "\.cred"
t "polarbot-testing is untouched" same "polarbot-testing"
t "the seed had those files to compare" bash -c 'grep -c "\.cred" ~/before.snap | grep -qv "^0"'
t "config.toml existed in the seed (the comparison is not vacuous)" grep -q " etc/polarbot/config.toml" ~/before.snap
tn "adopted components are not recorded as installed by PolarInstall" sudo test -e /var/lib/polarinstall/installed
# ...so a later uninstall --purge still removes nothing of theirs
installer --uninstall --purge --yes >~/un2.log 2>&1 && ok "--uninstall --purge after --adopt exits 0" || fail "--uninstall --purge after --adopt exits 0"
snap >~/after4.snap
t "nothing changed by uninstall --purge after --adopt" diff -q ~/after3.snap ~/after4.snap
echo DONE
