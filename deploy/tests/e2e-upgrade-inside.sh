#!/usr/bin/env bash
# Runs INSIDE the container as "tester" (see e2e-upgrade.sh). MODE=A: the deploy scripts; MODE=B: PolarInstall --adopt.
set -uo pipefail
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; }
t() { local n="$1"; shift; if "$@" >/dev/null 2>&1; then ok "$n"; else fail "$n"; fi; }
wait_for() { local i; for i in $(seq "${2:-60}"); do "${@:3}" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
ST=/srv/stage
run_in() { local d="$1"; shift; (cd "$ST/$d" && sudo bash "$@"); }
# (new web client tokens are legitimate; checked on their own. 0.8 appends a missing [backup] dir to the manager config.)
snapcfg() { { sudo bash -c 'cd / && sha256sum etc/polarbot/config.toml etc/polarbot/*.cred etc/polarmanager/*.cred 2>/dev/null | grep -v client_web'
  sudo cat /etc/polarmanager/config.toml | grep -v -e '^\[backup\]$' -e '^dir = ' | awk NF | sha256sum | sed 's|-$|manager config without [backup] dir|'; } | sort; }
botdb() { sudo find /var/lib -name polarbot.db 2>/dev/null | head -n1; }
mgrdb() { sudo find /var/lib -name polarmanager.db 2>/dev/null | head -n1; }

# Container concession (as in e2e-install-inside.sh): a static user instead of DynamicUser.
sudo useradd --system --no-create-home polarbot
sudo mkdir -p /etc/systemd/system/polarbot.service.d
printf '[Service]\nDynamicUser=no\nUser=polarbot\n' | sudo tee /etc/systemd/system/polarbot.service.d/e2e.conf >/dev/null
sudo bash "$ST/stable/deploy/linux/deps.sh" --java >~/deps.log 2>&1 || { fail "java"; tail -5 ~/deps.log; echo DONE; exit 0; }

# --- the owner-like old state: v0.4.0 bot with OAuth and [web], v0.4.0 manager with mc1 and stormworks
sudo mkdir -p /etc/polarbot /etc/polarmanager
mkcred() { printf '%s' "$2" | sudo systemd-creds encrypt --name="$1" - "/etc/polarbot/$1.cred" && sudo chmod 0600 "/etc/polarbot/$1.cred"; }
mkcred discord_token "MTIzNDU2Nzg5MDEyMzQ1Njc4.GfakeX.fakefakefakefakefakefakefakefakefakefake"
mkcred discord_client_secret "fake-client-secret"
mkcred oauth_key "$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
{ cat "$ST/old/deploy/config.toml"; printf '\n[web]\nbind = "127.0.0.1:8787"\npublic_url = "https://bot.example.test"\n'; } | sudo tee /etc/polarbot/config.toml >/dev/null
sudo install -m 0644 "$ST/old/kt/polarmanager/config.example.toml" /etc/polarmanager/config.toml
run_in old deploy/install.sh >~/old-bot.log 2>&1 && ok "v0.4.0 bot installed" || { fail "v0.4.0 bot installed"; tail -8 ~/old-bot.log; }
run_in old deploy/polarmanager/install.sh >~/old-mgr.log 2>&1 && ok "v0.4.0 manager installed" || { fail "v0.4.0 manager installed"; tail -8 ~/old-mgr.log; }
wait_for x 60 curl -fs http://127.0.0.1:8080/healthz || fail "the v0.4.0 manager answers"
wait_for x 60 bash -c 'sudo journalctl -u polarbot --no-pager | grep -q "Discord closed the gateway"' || fail "the v0.4.0 bot starts"
sudo systemctl stop polarbot polarmanager
t "bot and manager databases exist" bash -c '[ -n "$(sudo find /var/lib -name polarbot.db)" ] && [ -n "$(sudo find /var/lib -name polarmanager.db)" ]'
sudo sqlite3 "$(botdb)" "INSERT INTO bot_meta(key,value) VALUES('e2e_marker','kept');"
sudo sqlite3 "$(mgrdb)" "INSERT INTO identities(created_at) VALUES (1700000001); INSERT INTO links(platform,account,identity_id,name,linked_at) VALUES ('discord','4242',(SELECT max(id) FROM identities),'e2e',1700000002);"
sudo systemctl start polarmanager polarbot
snapcfg >~/cfg.before
sudo polarmanager --list-clients --plain >/dev/null 2>&1 || true
# v0.4.0/v0.7.x jars reject --plain (their list is already the plain tab format)
clients() { { sudo java -jar /opt/polarmanager/polarmanager.jar --config /etc/polarmanager/config.toml --list-clients --plain 2>/dev/null || sudo java -jar /opt/polarmanager/polarmanager.jar --config /etc/polarmanager/config.toml --list-clients; } | sort; }
export -f clients
CLIENTS_BEFORE="$(clients)"; export CLIENTS_BEFORE

add_web_clients() {
  sudo tee -a /etc/polarmanager/config.toml >/dev/null <<'TOML'

[[clients]]
name = "web"
kind = "web"
capabilities = ["server_read", "server_control", "link_confirm", "link_remove"]
token_credential = "client_web"

[[clients]]
name = "web-testing"
kind = "web"
allowed_discord_ids = [100000000000000000]
capabilities = ["server_read", "link_confirm", "link_remove"]
token_credential = "client_web_testing"
TOML
}

check() { # label version t0
  local l="$1" v="${2#v}" t0="$3"
  wait_for x 90 curl -fs http://127.0.0.1:8080/healthz && ok "$l: the manager answers" || fail "$l: the manager answers"
  t "$l: the manager is active" systemctl is-active polarmanager
  wait_for x 90 bash -c "sudo journalctl -u polarbot --since '$t0' --no-pager | grep -q 'starting polarbot version=$v'" && ok "$l: the bot runs $v" || fail "$l: the bot runs $v"
  wait_for x 60 bash -c "sudo journalctl -u polarbot --since '$t0' --no-pager | grep -q 'Discord closed the gateway'" && ok "$l: the bot reached Discord (fake token refused)" || fail "$l: the bot reached Discord"
  t "$l: OAuth stays on (the web server and command sync were not switched off)" bash -c "! sudo journalctl -u polarbot --since '$t0' --no-pager | grep -q 'OAuth credentials not configured'"
  t "$l: the unit still loads the OAuth credentials" bash -c 'systemctl cat polarbot | grep -q discord_client_secret && systemctl cat polarbot | grep -q oauth_key'
  t "$l: the manager reports $v" bash -c "polarmanager --version | grep -q 'polarmanager $v'"
  t "$l: bot data kept" bash -c "[ \"\$(sudo sqlite3 '$(botdb)' \"SELECT value FROM bot_meta WHERE key='e2e_marker'\")\" = kept ]"
  t "$l: manager data kept (identity and link)" bash -c "[ \"\$(sudo sqlite3 '$(mgrdb)' \"SELECT name FROM links WHERE account='4242'\")\" = e2e ]"
  t "$l: both databases pass the integrity check" bash -c "[ \"\$(sudo sqlite3 '$(botdb)' 'PRAGMA integrity_check')\" = ok ] && [ \"\$(sudo sqlite3 '$(mgrdb)' 'PRAGMA integrity_check')\" = ok ]"
  snapcfg >~/cfg.after
  t "$l: configs and credentials are byte for byte the same" diff -q ~/cfg.before ~/cfg.after
  t "$l: the manager's clients are the same" bash -c "[ \"\$(clients)\" = \"\$CLIENTS_BEFORE\" ]" 
  [[ $v == 0.7.* ]] || t "$l: backups go to a [backup] dir" sudo grep -q '^\[backup\]$' /etc/polarmanager/config.toml
}
export CLIENTS_BEFORE

if [[ $MODE == A ]]; then
  for pair in "stable:$STABLE" "rc:$RC"; do
    d="${pair%%:*}" v="${pair#*:}"
    t0="$(date '+%Y-%m-%d %H:%M:%S')"; sleep 1
    run_in "$d" deploy/install.sh >~/up-bot-$d.log 2>&1 && ok "$d: deploy/install.sh exits 0" || { fail "$d: deploy/install.sh exits 0"; tail -8 ~/up-bot-$d.log; }
    run_in "$d" deploy/polarmanager/install.sh >~/up-mgr-$d.log 2>&1 && ok "$d: polarmanager/install.sh exits 0" || { fail "$d: polarmanager/install.sh exits 0"; tail -8 ~/up-mgr-$d.log; }
    check "$d $v" "$v" "$t0"
    if [[ $d == stable ]]; then
      # the owner adds the web clients to the manager's config later and reruns the script: only new tokens appear
      add_web_clients
      run_in stable deploy/polarmanager/install.sh >~/up-web.log 2>&1 && ok "web clients added and the script rerun" || { fail "web clients added and the script rerun"; tail -8 ~/up-web.log; }
      t "the web clients got tokens (handoff) and the old tokens stayed" bash -c 'sudo test -f /etc/polarmanager/client_web.cred && sudo test -f /etc/polarmanager/client_web_testing.cred && sudo test -f /etc/polarmanager/client_polarbot.cred && grep -q client_polarbot ~/cfg.before'
      wait_for x 60 curl -fs http://127.0.0.1:8080/healthz && ok "the manager runs with the web clients" || fail "the manager runs with the web clients"
      snapcfg >~/cfg.before   # the new baseline: the added config and credentials
      CLIENTS_BEFORE="$(clients)"; export CLIENTS_BEFORE
    fi
  done
  # --- polarweb: installed from its first release (v0.7.0), then upgraded to stable and staging
  sudo apt-get install -y --no-install-recommends openssl >/dev/null 2>&1
  { sed -e '/^\[discord\]/,$d' -e '/^docs_index/d' "$ST/web070/deploy/polarweb/config.toml"; } | sudo tee ~/web-config.toml >/dev/null
  sudo mkdir -p /etc/polarweb && sudo install -m 0644 ~/web-config.toml /etc/polarweb/config.toml
  webchk() { # label
    local l="$1"
    wait_for x 60 bash -c 'systemctl is-active --quiet polarweb && [ "$(curl -s -o /dev/null -w %{http_code} http://127.0.0.1:8790/)" != 000 ]' && ok "$l: polarweb is up and answers" || { fail "$l: polarweb is up and answers"; sudo journalctl -u polarweb --no-pager | tail -6; }
    got="$(sudo sqlite3 /var/lib/polarweb/polarweb.db "SELECT display_name FROM accounts WHERE email_norm='e2e@example.test'" 2>&1)"
    [[ $got == e2e ]] && ok "$l: polarweb's account was kept" || { fail "$l: polarweb's account was kept (got: ${got:-nothing})"; sudo ls -la /var/lib/polarweb | head -8; }
    t "$l: polarweb's database passes the integrity check" bash -c '[ "$(sudo sqlite3 /var/lib/polarweb/polarweb.db "PRAGMA integrity_check")" = ok ]'
    sudo bash -c 'cd / && sha256sum etc/polarweb/config.toml etc/polarweb/*.cred | sort' >~/web.after
    t "$l: polarweb's config and credentials are byte for byte the same" diff -q ~/web.before ~/web.after
  }
  run_in web070 deploy/polarweb/install.sh >~/web070.log 2>&1 && ok "polarweb v0.7.0 installed (token taken from the manager's handoff)" || { fail "polarweb v0.7.0 installed"; tail -10 ~/web070.log; }
  sudo systemctl stop polarweb
  sudo sqlite3 /var/lib/polarweb/polarweb.db "INSERT INTO accounts(id,email_norm,email_display,display_name,created_at,verified_at) VALUES (randomblob(16),'e2e@example.test','e2e@example.test','e2e',strftime('%s','now'),strftime('%s','now'));  -- verified and new: the retention purge removes old unverified accounts, as it should"
  sudo systemctl start polarweb
  sudo bash -c 'cd / && sha256sum etc/polarweb/config.toml etc/polarweb/*.cred | sort' >~/web.before
  for d in stable rc; do
    run_in "$d" deploy/polarweb/install.sh >~/web-$d.log 2>&1 && ok "$d: polarweb/install.sh exits 0" || { fail "$d: polarweb/install.sh exits 0"; tail -10 ~/web-$d.log; }
    webchk "polarweb -> $d"
  done
else
  for pair in "stable:$STABLE:" "rc:$RC:--channel staging"; do
    IFS=: read -r d v ch <<<"$pair"
    t0="$(date '+%Y-%m-%d %H:%M:%S')"; sleep 1
    # shellcheck disable=SC2086
    curl -fsSL https://get.polarsystems.net/install.sh | sh -s -- $ch --components polarbot,polarmanager --adopt --yes >~/adopt-$d.log 2>&1 && ok "$d: install.sh --adopt exits 0" || { fail "$d: install.sh --adopt exits 0"; tail -15 ~/adopt-$d.log; }
    t "$d: it installed the release $v" grep -q "Release:    $v" ~/adopt-$d.log
    t "$d: a backup was made first" sudo bash -c 'ls /var/backups/polarinstall/*.tar.gz'
    t "$d: the bot's token was not asked for or replaced" bash -c '! grep -q "Token:  *new token" ~/adopt-'"$d"'.log'
    check "$d $v" "$v" "$t0"
    if [[ $d == stable ]]; then
      add_web_clients
      snapcfg >~/cfg.before   # the config now has the web clients; the old credentials are the baseline
      CLIENTS_BEFORE="$(clients)"; export CLIENTS_BEFORE
    fi
  done
  t "the rc adopt gave the web clients tokens" bash -c 'sudo test -f /etc/polarmanager/client_web.cred && sudo test -f /etc/polarmanager/client_web_testing.cred'
fi
echo DONE
