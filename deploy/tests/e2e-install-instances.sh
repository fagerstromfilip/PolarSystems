#!/usr/bin/env bash
# Runs INSIDE the container as "tester" (see e2e-install.sh): several instances side by side under ONE PolarManager.
# A default (stable) bot + manager + Minecraft server, then a "staging" instance (bot polarbot-staging, game mc-staging):
# own config, user, database and ports, registered in the manager, listed by `polarmanager list`, started, updated and
# removed on its own without touching the default instance.
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
tn() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then fail "$n"; else ok "$n"; fi; }
wait_for() { local i; for i in $(seq "${2:-60}"); do "${@:3}" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
installer() { curl -fsSL "$POLARINSTALL_BASE_URL/install.sh" | sh -s -- "$@"; }

# Container concessions (see e2e-install-inside.sh): static users for the bots, no mount namespacing for the game units.
for u in polarbot polarbot-staging; do
  sudo useradd --system --no-create-home "$u"
  sudo mkdir -p "/etc/systemd/system/$u.service.d"
  printf '[Service]\nDynamicUser=no\nUser=%s\n' "$u" | sudo tee "/etc/systemd/system/$u.service.d/e2e.conf" >/dev/null
done
sudo mkdir -p /etc/systemd/system/polar-game@.service.d
printf '[Service]\nTemporaryFileSystem=\nBindPaths=\n' | sudo tee /etc/systemd/system/polar-game@.service.d/99-e2e.conf >/dev/null
# The "staging" channel points at this very release, so no switch happens but the channel is recorded.
TAG="$(sed -n "s/^RELEASE='\(.*\)'/\1/p" <(curl -fsSL "$POLARINSTALL_BASE_URL/install.sh") | head -n1)"
sudo mkdir -p /srv/rel/staging && echo "$TAG" | sudo tee /srv/rel/staging/VERSION >/dev/null
sudo ln -sfn /srv/rel "/srv/rel/$TAG"   # root-run updates fetch <site>/<tag>/ (the jars sit at the root here)
sudo chmod -R a+rX /srv/rel

# --- the default instance
sudo mkdir -p /srv/rel/nightly && echo "$TAG" | sudo tee /srv/rel/nightly/VERSION >/dev/null && sudo chmod -R a+rX /srv/rel
installer --channel nightly --components polarbot,polarmanager,minecraft --yes --token-file ~/token >~/default.log 2>&1 && ok "default install exits 0" || { fail "default install exits 0"; tail -15 ~/default.log; echo DONE; exit 0; }
MJ=/opt/polarmanager/polarmanager.jar
before="$(sudo stat -c '%Y %s' $MJ)"

# --- a staging instance: bot + Minecraft server next to it
installer --instance staging --channel staging --components polarbot,minecraft --accept-minecraft-eula --yes --token-file ~/token >~/staging.log 2>&1 && ok "--instance staging install exits 0" || { fail "--instance staging install exits 0"; tail -25 ~/staging.log; }
t "polarbot-staging is its own unit" systemctl is-enabled polarbot-staging
t "the default polarbot is untouched and still enabled" systemctl is-enabled polarbot
t "own config, jar and state: /etc, /opt, database path" bash -c 'sudo test -f /etc/polarbot-staging/config.toml && sudo test -f /opt/polarbot-staging/polarbot.jar && sudo grep -q "/var/lib/polarbot-staging/polarbot.db" /etc/polarbot-staging/config.toml'
t "own token credential (not the default bot's file)" bash -c 'sudo test -f /etc/polarbot-staging/discord_token.cred && sudo test -f /etc/polarbot/discord_token.cred'
t "the staging bot starts and reaches Discord" wait_for x 60 bash -c 'sudo journalctl -u polarbot-staging --no-pager | grep -q "Discord closed the gateway"'
t "the game instance has its own env, folder and a different port" bash -c 'sudo test -f /etc/polar-games/mc-staging.env && sudo test -d /srv/polar-games/mc-staging && p="$(sudo sed -n "s/^server-port=//p" /srv/polar-games/mc-staging/server.properties)" && [ -n "$p" ] && [ "$p" != 25565 ] && [ "$(sudo sed -n "s/^server-port=//p" /srv/polar-games/mc1/server.properties)" = 25565 ]'
t "its RCON port is its own too" bash -c '[ "$(sudo sed -n "s/^rcon.port=//p" /srv/polar-games/mc-staging/server.properties)" != "$(sudo sed -n "s/^rcon.port=//p" /srv/polar-games/mc1/server.properties)" ]'
t "both clients are in the one PolarManager" bash -c 'sudo grep -q "name = \"polarbot-staging\"" /etc/polarmanager/config.toml && sudo grep -q "name = \"mc-staging\"" /etc/polarmanager/config.toml && [ "$(sudo grep -c "^\[\[games\]\]" /etc/polarmanager/config.toml)" = 2 ]'
t "each bot unit loads ITS OWN manager token (not the default bot's)" bash -c 'systemctl cat polarbot-staging | grep -q "polarmanager_token:/etc/polarbot-staging/polarmanager_token.cred" && systemctl cat polarbot | grep -q "polarmanager_token:/etc/polarbot/polarmanager_token.cred"'
t "the staging bot's manager token is its own" sudo test -f /etc/polarbot-staging/polarmanager_token.cred
t "PolarManager's jar was not replaced by the instance install" bash -c "[ \"$before\" = \"\$(sudo stat -c '%Y %s' $MJ)\" ]"
t "PolarManager is still up (restarted for the new tokens only)" systemctl is-active polarmanager
mpid="$(systemctl show -p MainPID --value polarmanager)"

# --- polarmanager list / start / update / stop
polarmanager list >~/list.log 2>&1
t "polarmanager list shows the default and the staging instances with their channels" bash -c 'grep -qE "^polarbot +bot +nightly" ~/list.log && grep -qE "^polarbot-staging +bot +staging" ~/list.log && grep -qE "^mc-staging +minecraft +staging" ~/list.log && grep -qE "^mc1 +minecraft +nightly" ~/list.log && grep -qE "^polarmanager +manager" ~/list.log'
t "a game's port is listed" bash -c 'grep -E "^mc-staging" ~/list.log | grep -qE "[0-9]{5}$"'
t "starting without root says how to elevate" bash -c 'polarmanager start mc-staging 2>&1 | grep -q "sudo polarmanager start mc-staging"'
t "...and starts nothing" bash -c '[ "$(systemctl is-active polar-game@mc-staging)" != active ]'
sudo polarmanager start mc-staging >~/start.log 2>&1
t "the staging game connects to the shared PolarManager as its own client" wait_for x 240 bash -c 'sudo journalctl -u polarmanager --no-pager | grep -qE "client connected.*client=mc-staging kind=polarcraft"'
t "the default game was not started by that" bash -c '[ "$(systemctl is-active polar-game@mc1)" != active ]'
sudo polarmanager stop mc-staging >~/stop.log 2>&1 && ok "sudo polarmanager stop exits 0" || fail "sudo polarmanager stop exits 0"
t "stopped" bash -c '[ "$(systemctl is-active polar-game@mc-staging)" != active ]'
sudo polarmanager update polarbot-staging >~/update.log 2>&1 && ok "sudo polarmanager update exits 0" || { fail "sudo polarmanager update exits 0"; tail -10 ~/update.log; }
t "update says which channel it uses" grep -q "Updating polarbot-staging from the staging channel" ~/update.log
t "polarmanager list still shows both after an update" bash -c 'polarmanager list | grep -q "^polarbot-staging" && polarmanager list | grep -q "^polarbot "'

# --- removing the instance leaves the rest alone
mpid="$(systemctl show -p MainPID --value polarmanager)"   # (an update re-registers the client, which restarts the manager once)
installer --instance staging --uninstall --purge --yes >~/unstaging.log 2>&1 && ok "--instance staging --uninstall --purge exits 0" || { fail "--instance staging --uninstall --purge exits 0"; tail -10 ~/unstaging.log; }
tn "the staging bot is gone" test -e /etc/systemd/system/polarbot-staging.service
tn "its config is purged" sudo test -e /etc/polarbot-staging
t "the default bot, the manager and the default game are intact" bash -c 'test -f /etc/systemd/system/polarbot.service && test -f /etc/systemd/system/polarmanager.service && sudo test -f /etc/polar-games/mc1.env && systemctl is-active polarmanager'
t "polarmanager list forgot the staging bot but keeps the default" bash -c '! polarmanager list | grep -q "^polarbot-staging" && polarmanager list | grep -q "^polarbot "'
t "PolarManager was not restarted by the removal" test "$mpid" = "$(systemctl show -p MainPID --value polarmanager)"
echo DONE
