#!/usr/bin/env bash
# Backups in a real systemd container (rootless podman): installs the helper and its units from this checkout, then backup ->
# change the world -> restore -> the original is back, retention keeps 5, and the privilege boundary holds. No release build or
# network beyond the distro's packages: a fake game unit and a fake `polarmanager` stand in for the real ones (the real CLI is covered
# by the unit tests; the helper's edge cases by deploy/tests/backup-helper.sh).
#   bash deploy/tests/e2e-backup.sh [debian|ubuntu|fedora]      (default: debian)       KEEP=1  leave the container running
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE/../.." || exit 1
d="${1:-debian}"; c="polar-e2e-backup-$d"
declare -A BASE=([debian]=docker.io/library/debian:trixie [ubuntu]=docker.io/library/ubuntu:24.04 [fedora]=docker.io/library/fedora:43)
WORK="$(mktemp -d)"; trap 'rm -rf "${WORK:?}"; [[ -n ${KEEP:-} ]] || podman rm -f "$c" >/dev/null 2>&1' EXIT
if [[ $d == fedora ]]; then PKG='dnf install -y systemd sudo python3 zstd procps-ng && dnf clean all'
else PKG='apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends systemd systemd-sysv dbus sudo python3 zstd procps && rm -rf /var/lib/apt/lists/*'; fi
printf 'FROM %s\nRUN %s\nRUN useradd -m tester && echo "tester ALL=(ALL) NOPASSWD:ALL" > /etc/sudoers.d/tester\nCMD ["/sbin/init"]\n' "${BASE[$d]}" "$PKG" >"$WORK/Containerfile"
podman build -q -t "polar-e2e-backup-$d" -f "$WORK/Containerfile" "$WORK" >/dev/null || { echo "FAIL image build"; exit 1; }
podman rm -f "$c" >/dev/null 2>&1
podman run -d --name "$c" --systemd=always "polar-e2e-backup-$d" >/dev/null || { echo "FAIL container start"; exit 1; }
for i in $(seq 90); do podman exec "$c" systemctl is-active multi-user.target >/dev/null 2>&1 && break; sleep 1; done
podman exec --privileged "$c" sh -c 'mkdir -p /srv/tiny && mount -t tmpfs -o size=64m tmpfs /srv/tiny' || { echo "FAIL tiny filesystem"; exit 1; }   # a full disk for the guard test
podman exec "$c" mkdir -p /srv/checkout && podman cp deploy "$c:/srv/checkout/deploy"
out="$(podman exec -i -u tester -w /home/tester "$c" bash -s <"$HERE/e2e-backup-inside.sh" 2>&1)"
echo "$out" | grep -E '^(ok|FAIL|note)'
echo "$out" | grep -qx 'DONE' || { echo "$out" | tail -20; echo "FAIL the in-container run did not run to the end"; exit 1; }
! echo "$out" | grep -q '^FAIL'
