#!/usr/bin/env bash
# Backs up the configuration, credentials, units and data of components that are about to be updated in place
# (/var/backups/polarinstall/<time>.tar.gz, root only). Nothing is changed.
#   sudo ./deploy/linux/backup.sh ID...      (polarbot, polarmanager, minecraft, stormworks)
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
paths=()
for id in "$@"; do
  case "$id" in
    polarbot) paths+=(etc/polarbot etc/systemd/system/polarbot.service opt/polarbot var/lib/polarbot var/lib/private/polarbot) ;;
    polarmanager) paths+=(etc/polarmanager etc/systemd/system/polarmanager.service opt/polarmanager var/lib/polarmanager) ;;
    minecraft | stormworks) paths+=(usr/local/lib/polar-games usr/local/sbin/polar-game-apply usr/local/sbin/polar-game-rcon etc/polar-games "srv/polar-games/$([[ $id == minecraft ]] && echo mc1 || echo stormworks)" etc/systemd/system/polar-game@.service) ;;
    *) echo "unknown component: $id" >&2; exit 1 ;;
  esac
done
existing=()
for p in "${paths[@]}"; do [[ -e /$p ]] && existing+=("$p"); done
[[ ${#existing[@]} -gt 0 ]] || { echo "nothing to back up"; exit 0; }
install -d -m 0700 /var/backups/polarinstall
out="/var/backups/polarinstall/$(date -u +%Y%m%dT%H%M%SZ)-$$.tar.gz"
( umask 077; tar -czf "$out" -C / "${existing[@]}" )
echo "== Backup: $out"
