#!/usr/bin/env bash
# Upgrade paths on an owner-like server, in a systemd container (rootless podman): state made by OLD versions
# (v0.4.0 bot and manager, real migrations applied, OAuth credentials and a [web] config, clients mc1/stormworks) is upgraded
# to the released v0.7.1 and the staging release candidate, (A) with the deploy scripts as the owner has always run them and
# (B) with the real installer `--adopt` against the real get.polarsystems.net. Everything must start, keep its data,
# keep its config and keep its credentials.
#   bash deploy/tests/e2e-upgrade.sh [A] [B]          (default: both; Debian 13)
#   RC=v0.8.0-rc.1  STABLE=v0.7.1                      the releases to upgrade to (downloaded from get.polarsystems.net)
# Path A also upgrades polarweb from its first release (v0.7.0) to both; its jars are built from the tags once.
# Needs podman, network access and a JDK to build the old jars once (cached in ~/.cache/polarinstall-build/old-v0.4.0).
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE/../.." || exit 1
STABLE="${STABLE:-$(curl -fsS https://get.polarsystems.net/stable/VERSION)}"
RC="${RC:-$(curl -fsS https://get.polarsystems.net/staging/VERSION)}"
MODES=("$@"); [[ ${#MODES[@]} -gt 0 ]] || MODES=(A B)
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/polarinstall-build/old-v0.4.0"
FAILS=0

# --- the stages: old (v0.4.0, built once), and the releases (downloaded, checked against SHA256SUMS)
if [[ ! -f $CACHE/polarbot.jar || ! -f $CACHE/polarmanager.jar ]]; then
  echo "== Building the v0.4.0 jars (once)"
  mkdir -p "$CACHE"; B="$WORK/wt-old"
  git worktree add -f --detach "$B" v0.4.0 >/dev/null 2>&1 || { echo "no tag v0.4.0"; exit 1; }
  (cd "$B" && ./gradlew --console=plain --max-workers=2 -Pkotlin.daemon.jvmargs=-Xmx3g :polarbot:shadowJar :polarmanager:shadowJar -x test >"$WORK/old-build.log" 2>&1) \
    || { tail -20 "$WORK/old-build.log"; echo "building v0.4.0 failed"; exit 1; }
  cp "$B/kt/polarbot/build/libs/polarbot.jar" "$B/kt/polarmanager/build/libs/polarmanager.jar" "$CACHE/"
  git worktree remove --force "$B" >/dev/null 2>&1
fi
mkdir -p "$WORK/stage/old" "$WORK/stage/stable" "$WORK/stage/rc"
git archive v0.4.0 deploy kt/polarmanager/config.example.toml | tar -x -C "$WORK/stage/old"
cp "$CACHE/polarbot.jar" "$CACHE/polarmanager.jar" "$WORK/stage/old/"
fetch_release() { # tag dir
  local tag="$1" dir="$2" f
  for f in SHA256SUMS polarbot.jar polarmanager.jar polarsystems-deploy.tar.gz; do curl -fsSL -o "$dir/$f" "https://get.polarsystems.net/$tag/$f" || { echo "cannot fetch $tag/$f"; exit 1; }; done
  (cd "$dir" && grep -E " (polarbot.jar|polarmanager.jar|polarsystems-deploy.tar.gz)$" SHA256SUMS | sha256sum -c --strict --quiet) || { echo "checksum mismatch in $tag"; exit 1; }
  tar xzf "$dir/polarsystems-deploy.tar.gz" -C "$dir"
}
fetch_release "$STABLE" "$WORK/stage/stable"; fetch_release "$RC" "$WORK/stage/rc"
# polarweb is not in the release files: its jars are built from the tags (once each, cached) and put next to each stage's deploy/.
build_web() { # tag -> cached jar
  local tag="$1" jar="${CACHE%/*}/polarweb-$1.jar" B="$WORK/wt-web-$1"
  if [[ ! -f $jar ]]; then
    echo "== Building polarweb $tag (once)" >&2
    git worktree add -f --detach "$B" "$tag" >/dev/null 2>&1 || { echo "no tag $tag" >&2; exit 1; }
    (cd "$B" && ./gradlew --console=plain --max-workers=2 -Pkotlin.daemon.jvmargs=-Xmx3g :polarweb:shadowJar -x test >"$WORK/web-$tag.log" 2>&1) || { tail -15 "$WORK/web-$tag.log" >&2; exit 1; }
    cp "$B/kt/polarweb/build/libs/polarweb.jar" "$jar"; git worktree remove --force "$B" >/dev/null 2>&1
  fi
  echo "$jar"
}
mkdir -p "$WORK/stage/web070"
git archive v0.7.0 deploy | tar -x -C "$WORK/stage/web070"
cp "$(build_web v0.7.0)" "$WORK/stage/web070/polarweb.jar"
cp "$(build_web "$STABLE")" "$WORK/stage/stable/polarweb.jar"
cp "$(build_web "$RC")" "$WORK/stage/rc/polarweb.jar"
echo "== old v0.4.0, stable $STABLE, staging $RC"

cat >"$WORK/Containerfile" <<'CF'
FROM docker.io/library/debian:trixie
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends systemd systemd-sysv dbus sudo curl ca-certificates python3 procps sqlite3 && rm -rf /var/lib/apt/lists/*
RUN useradd -m tester && echo 'tester ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/tester
CMD ["/sbin/init"]
CF
mkdir "$WORK/ctx"; podman build -q -t polar-e2e-upgrade -f "$WORK/Containerfile" "$WORK/ctx" >/dev/null || { echo "image build failed"; exit 1; }

for mode in "${MODES[@]}"; do
  c="polar-e2e-upgrade-$mode"
  echo "=== path $mode"
  podman rm -f "$c" >/dev/null 2>&1
  podman run -d --name "$c" --systemd=always polar-e2e-upgrade >/dev/null || { echo "FAIL container start"; FAILS=$((FAILS + 1)); continue; }
  for i in $(seq 90); do podman exec "$c" systemctl is-active multi-user.target >/dev/null 2>&1 && break; sleep 1; done
  podman cp "$WORK/stage" "$c:/srv/stage"
  out="$(timeout 2400 podman exec -i -u tester -w /home/tester -e MODE="$mode" -e STABLE="$STABLE" -e RC="$RC" "$c" bash -s <"$HERE/e2e-upgrade-inside.sh" 2>&1)"
  echo "$out" | grep -E '^(ok|FAIL|note)' | sed "s/^/  [$mode] /"
  echo "$out" | grep -qx DONE || { echo "$out" | tail -20; echo "FAIL path $mode did not run to the end"; FAILS=$((FAILS + 1)); }
  FAILS=$((FAILS + $(echo "$out" | grep -c '^FAIL')))
  if echo "$out" | grep -q '^FAIL' && [[ -n ${KEEP:-} ]]; then :; else podman rm -f "$c" >/dev/null; fi
done
echo; [[ $FAILS -eq 0 ]] && echo "upgrade e2e: all green" || echo "upgrade e2e: $FAILS failure(s)"
exit $((FAILS > 0))
