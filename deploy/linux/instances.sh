#!/usr/bin/env bash
# The instances PolarInstall installed on this machine (one PolarManager, several bots and game servers, each on a
# channel), kept in /var/lib/polarinstall/instances: tab-separated
#   name  kind  instance  channel  release  site  port
# kind: bot | minecraft | stormworks | manager; instance: the --instance name or "-".
# Installed as /usr/local/lib/polarsystems/instances.sh; the `polarmanager` command calls it:
#   polarmanager list                          what is installed, on which channel, and whether it runs
#   sudo polarmanager start|stop|restart NAME
#   sudo polarmanager update NAME              reinstall NAME from its channel (PolarInstall, keeps config and data); a game server made
#                                              with `server create` gets its PolarBridge refreshed from its channel (`server set ID --channel CH`)
#   sudo polarmanager update all               every instance, then every game server, one at a time, with a summary
# For PolarInstall (root; `port` for anyone):
#   instances.sh port [BASE]                  a free game port (and RCON port +10) from BASE
#   instances.sh add NAME KIND INSTANCE CHANNEL RELEASE SITE [PORT]   |   instances.sh remove NAME
set -euo pipefail

F=/var/lib/polarinstall/instances
NAME_RE='^[a-z0-9][a-z0-9_@-]{0,40}$'

unit_of() { # name kind -> systemd unit
  case "$2" in
    bot | manager) printf '%s' "$1" ;;
    *) printf 'polar-game@%s' "$1" ;;
  esac
}
state_of() { systemctl is-active "$(unit_of "$1" "$2")" 2>/dev/null || true; }
row() { awk -F'\t' -v n="$1" '$1 == n' "$F" 2>/dev/null || true; }   # (no file: awk fails, set -e must not end the script silently)
PM="${POLARMANAGER:-/usr/local/bin/polarmanager}"
chan_of() { case "$1" in *-staging) echo staging ;; *-nightly) echo nightly ;; *-rawhide) echo rawhide ;; *) echo stable ;; esac; }
game_ids() { "$PM" server list 2>/dev/null | awk -F'\t' '$2 == "minecraft" { print $1 }' || true; }
need_root() { [[ $EUID -eq 0 ]] || { echo "needs root: run  sudo polarmanager $1" >&2; exit 1; }; }

case "${1:-}" in
  list)
    [[ -s $F ]] || { echo "no instances recorded (nothing installed by PolarInstall)"; exit 0; }
    printf '%-22s %-11s %-9s %-9s %-10s %s\n' NAME KIND CHANNEL RELEASE STATE PORT
    while IFS=$'\t' read -r name kind inst channel release site port; do
      [[ -n $name ]] || continue
      printf '%-22s %-11s %-9s %-9s %-10s %s\n' "$name" "$kind" "$channel" "$release" "$(state_of "$name" "$kind")" "${port:--}"
    done <"$F" ;;
  start | stop | restart)
    [[ -n ${2:-} ]] || { echo "usage: polarmanager $1 NAME" >&2; exit 2; }
    r="$(row "$2")"; [[ -n $r ]] || { echo "no instance called $2 (polarmanager list)" >&2; exit 1; }
    kind="$(cut -f2 <<<"$r")"
    need_root "$1 $2"
    exec systemctl "$1" "$(unit_of "$2" "$kind")" ;;
  update)
    [[ -n ${2:-} && ( $# -eq 2 || ( $# -eq 3 && $3 == --no-backup ) ) ]] || { echo "usage: polarmanager update NAME [--no-backup] | all   (NAME: see polarmanager list and polarmanager server list)" >&2; exit 2; }
    need_root "update $2"
    if [[ $2 == all ]]; then
      names=(); [[ ! -s $F ]] || mapfile -t names < <(awk -F'\t' '$2 != "manager" { print $1 }' "$F")
      for g in $(game_ids); do [[ -n "$(row "$g")" ]] || names+=("$g"); done
      [[ ! -s $F ]] || mapfile -t -O "${#names[@]}" names < <(awk -F'\t' '$2 == "manager" { print $1 }' "$F")   # the manager last: its restart must not hit the rest
      [[ ${#names[@]} -gt 0 ]] || { echo "nothing to update (no instances, no game servers)"; exit 0; }
      okn=(); failn=()
      for n in "${names[@]}"; do
        if bash "$0" update "$n" "${@:3}"; then okn+=("$n"); else failn+=("$n"); fi
      done
      echo "== Summary: ${#okn[@]} updated${okn:+ (${okn[*]})}, ${#failn[@]} failed${failn:+ (${failn[*]})}"
      [[ ${#failn[@]} -eq 0 ]]; exit ;
    fi
    r="$(row "$2")"
    [[ $# -eq 2 || -z $r ]] || { echo "polarmanager: --no-backup only applies to game servers made with polarmanager server create" >&2; exit 2; }
    if [[ -z $r ]]; then   # not a PolarInstall instance: a game server made by `polarmanager server create`?
      if grep -qxF -- "$2" < <(game_ids); then
        ch="$(chan_of "$2")"
        echo "== Updating $2: PolarBridge from the $ch channel"
        exec "$PM" server set "$2" --channel "$ch" "${@:3}"
      fi
      echo "polarmanager: no instance or game server called $2 (polarmanager list, polarmanager server list)" >&2; exit 1
    fi
    IFS=$'\t' read -r name kind inst channel release site port <<<"$r"
    case "$kind" in bot) comp=polarbot ;; minecraft) comp=minecraft ;; stormworks) comp=stormworks ;; manager) comp=polarmanager ;; *) echo "cannot update a $kind" >&2; exit 1 ;; esac
    args=(--channel "$channel" --components "$comp" --yes)
    [[ $inst == - ]] || args+=(--instance "$inst")
    # an update keeps what the owner accepted, never accepts for them
    if [[ $kind == minecraft ]]; then
      gid=mc1; [[ $inst == - ]] || gid="mc-$inst"
      ! grep -q '^eula=true' "${POLAR_GAMES_DIR:-/srv/polar-games}/$gid/eula.txt" 2>/dev/null || args+=(--accept-minecraft-eula)
    fi
    # root runs what this site serves: only https (http just for this machine, tests)
    [[ $site =~ ^https:// || $site =~ ^http://(127\.0\.0\.1|localhost)(:[0-9]+)?(/|$) ]] || { echo "refusing to update from $site: not https" >&2; exit 1; }
    echo "== Updating $name from the $channel channel ($site)"
    exec env POLARINSTALL_SITE="$site" bash -c 'set -o pipefail; curl -fsSL "$1/install.sh" | sh -s -- "${@:2}"' _ "$site" "${args[@]}" ;;
  port)  # the first game port >= BASE (default 25565) that, with its RCON port (+10), is neither recorded nor in use
    p="${2:-25565}"
    # recorded game ports and their RCON ports (+10), the ports of every server under /srv/polar-games (also hand-made or stopped ones), and what listens
    used=" $(cut -f7 "$F" 2>/dev/null | awk '{print $1, $1 + 10}' | tr '\n' ' ') $(cat /srv/polar-games/*/server.properties 2>/dev/null | sed -n 's/^\(server-port\|rcon.port\)=\([0-9]*\)$/\2/p' | tr '\n' ' ') $( { ss -ltnH 2>/dev/null || true; } | awk '{n=split($4,a,":"); print a[n]}' | tr '\n' ' ') "
    while [[ $used == *" $p "* || $used == *" $((p + 10)) "* ]]; do p=$((p + 1)); done
    echo "$p" ;;
  add)
    need_root "add"
    [[ $# -ge 7 ]] || { echo "usage: instances.sh add NAME KIND INSTANCE CHANNEL RELEASE SITE [PORT]" >&2; exit 2; }
    [[ $2 =~ $NAME_RE && $3 =~ ^(bot|minecraft|stormworks|manager)$ && $4 =~ ^[a-z0-9-]+$ && $5 =~ ^(stable|staging|nightly|rawhide)$ \
      && $6 =~ ^[0-9A-Za-z][0-9A-Za-z._-]*$ && $7 =~ ^https?://[A-Za-z0-9.:-]+$ && ${8:-0} =~ ^[0-9]+$ ]] || { echo "bad arguments" >&2; exit 2; }
    port="${8:-}"
    if [[ -z $port && $3 == minecraft ]]; then # a game's port: the server's own
      port="$(sed -n 's/^server-port=\([0-9]*\)$/\1/p' "/srv/polar-games/$2/server.properties" 2>/dev/null | head -n1 || true)"
    fi
    install -d -m 0755 /var/lib/polarinstall
    touch "$F"
    exec 9>/var/lib/polarinstall/.instances.lock; flock 9
    tmp="$(mktemp /var/lib/polarinstall/.instances.XXXXXX)"
    { grep -v -P "^\Q$2\E\t" "$F" || true; printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$2" "$3" "$4" "$5" "$6" "$7" "${port:--}"; } | sort >"$tmp"
    chmod 0644 "$tmp"; mv -f "$tmp" "$F" ;;
  remove)
    need_root "remove"
    [[ ${2:-} =~ $NAME_RE ]] || { echo "usage: instances.sh remove NAME" >&2; exit 2; }
    [[ -f $F ]] || exit 0
    exec 9>/var/lib/polarinstall/.instances.lock; flock 9
    tmp="$(mktemp /var/lib/polarinstall/.instances.XXXXXX)"
    { grep -v -P "^\Q$2\E\t" "$F" || true; } >"$tmp"
    chmod 0644 "$tmp"; mv -f "$tmp" "$F"; [[ -s $F ]] || rm -f "$F" ;;
  *) echo "usage: polarmanager list | start|stop|restart NAME | update NAME|all" >&2; exit 2 ;;
esac
