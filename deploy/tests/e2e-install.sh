#!/usr/bin/env bash
# Whole-suite install test in systemd containers (rootless podman): builds a release (or takes REL=DIR),
# serves it inside the container, runs the real `curl .../install.sh | sh` as a normal user with sudo and
# checks that the services run and are wired together, then uninstall and --purge.
#   bash deploy/tests/e2e-install.sh [debian] [ubuntu] [fedora]      (default: all three)
#   REL=/path/to/release-dir   skip the build (a directory made by install/build-release.sh)
#   KEEP=1                     leave the containers running after a failure
#   SCRIPTS="e2e-install-inside.sh"   run only one case
# Needs podman and network access (the Temurin runtime, Paper and Wine-free parts are downloaded).
# Not covered (needs the real thing): Discord, Stormworks, a Minecraft client.
set -uo pipefail
[[ -z "${REL:-}" ]] || REL="$(realpath "$REL")"
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE/../.." || exit 1

declare -A BASE=([debian]=docker.io/library/debian:trixie [ubuntu]=docker.io/library/ubuntu:24.04 [fedora]=docker.io/library/fedora:43)
DISTROS=("$@")
[[ ${#DISTROS[@]} -gt 0 ]] || DISTROS=(debian ubuntu fedora)
WORK="$(mktemp -d)"
mkdir "$WORK/ctx"
trap 'rm -rf "$WORK"' EXIT

if [[ -z "${REL:-}" ]]; then
  REL="$WORK/rel"
  SKIP_APPS=1 ALLOW_DIRTY=1 bash install/build-release.sh "v$(cat VERSION)" "$REL" >"$WORK/build.log" 2>&1 \
    || { tail -30 "$WORK/build.log"; echo "release build failed"; exit 1; }
fi
[[ -f $REL/install.sh ]] || { echo "$REL has no install.sh"; exit 1; }

FAILS=0
ok() { echo "ok   $1"; }
fail() { echo "FAIL $1"; FAILS=$((FAILS + 1)); }

image() { # distro -> image tag with systemd, sudo, curl and a user "tester" with passwordless sudo
  local d="$1" tag="polar-e2e-$1" cf="$WORK/Containerfile.$1"
  if [[ $d == fedora ]]; then
    cat >"$cf" <<EOF
FROM ${BASE[$d]}
RUN dnf install -y systemd sudo curl-minimal python3 procps-ng && dnf clean all
RUN useradd -m tester && echo 'tester ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/tester
CMD ["/sbin/init"]
EOF
  else
    cat >"$cf" <<EOF
FROM ${BASE[$d]}
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends systemd systemd-sysv dbus sudo curl ca-certificates python3 procps && rm -rf /var/lib/apt/lists/*
RUN useradd -m tester && echo 'tester ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/tester
CMD ["/sbin/init"]
EOF
  fi
  podman build -q -t "$tag" -f "$cf" "$WORK/ctx" >/dev/null
}

run_distro() {
  local d="$1" script
  for script in ${SCRIPTS:-e2e-install-inside.sh e2e-install-existing.sh e2e-install-instances.sh e2e-create-server.sh}; do run_case "$d" "$script"; done
}

run_case() {
  local d="$1" script="$2" c="polar-e2e-$1"
  echo "=== $d ($script)"
  image "$d" || { fail "$d: image build"; return; }
  podman rm -f "$c" >/dev/null 2>&1
  podman run -d --name "$c" --systemd=always "polar-e2e-$d" >/dev/null || { fail "$d: container start"; return; }
  ex() { podman exec -u tester -w /home/tester -e POLARINSTALL_BASE_URL=http://127.0.0.1:8765 "$c" "$@"; }
  local i
  for i in $(seq 90); do podman exec "$c" systemctl is-active multi-user.target >/dev/null 2>&1 && break; sleep 1; done
  [[ $i -lt 90 ]] || { fail "$d: systemd did not come up"; return; }
  # The Java runtime comes from the site too (never from GitHub): serve the pinned one from the build cache.
  local jre
  jre="$(awk -v p="linux-$(uname -m | sed 's/x86_64/x64/;s/arm64/aarch64/')" '$1 == p { print $2 }' install/jre.txt)"
  [[ -f ${XDG_CACHE_HOME:-$HOME/.cache}/polarinstall-build/$jre ]] || { fail "$d: $jre is not in the build cache (run install/build-release.sh once)"; return; }
  podman cp "$REL" "$c:/srv/rel" && podman exec "$c" mkdir -p /srv/rel/jre && podman cp "${XDG_CACHE_HOME:-$HOME/.cache}/polarinstall-build/$jre" "$c:/srv/rel/jre/$jre" && podman exec "$c" bash -c 'cd /srv/rel && nohup python3 -m http.server 8765 --bind 127.0.0.1 >/tmp/http.log 2>&1 &'
  for i in $(seq 20); do podman exec "$c" curl -fs http://127.0.0.1:8765/install.sh >/dev/null 2>&1 && break; sleep 1; done
  printf 'MTIzNDU2Nzg5MDEyMzQ1Njc4.GfakeX.fakefakefakefakefakefakefakefakefakefake\n' | podman exec -i -u tester "$c" bash -c 'umask 077; cat > ~/token'
  local out
  out="$(timeout 2400 podman exec -i -u tester -w /home/tester -e POLARINSTALL_BASE_URL=http://127.0.0.1:8765 -e POLARINSTALL_SITE=http://127.0.0.1:8765 "$c" bash -s <"$HERE/$script" 2>&1)"
  echo "$out" | grep -E '^(ok|FAIL|note)' | sed "s/^/  [$d] /"
  FAILS=$((FAILS + $(echo "$out" | grep -c '^FAIL')))
  echo "$out" | grep -qx 'DONE' || { echo "$out" | tail -20; FAILS=$((FAILS + 1)); echo "FAIL $d: the in-container run did not run to the end"; }
  if echo "$out" | grep -q '^FAIL'; then echo "$out" | grep -vE '^(ok|FAIL)' | tail -40; [[ -n "${KEEP:-}" ]] || podman rm -f "$c" >/dev/null; else podman rm -f "$c" >/dev/null; fi
}

for d in "${DISTROS[@]}"; do [[ -n ${BASE[$d]:-} ]] || { echo "unknown distro $d"; exit 2; }; run_distro "$d"; done
echo; [[ $FAILS -eq 0 ]] && echo "e2e: all green" || echo "e2e: $FAILS failure(s)"
exit $((FAILS > 0))
