#!/usr/bin/env bash
# Builds a release directory: the three jars (polarbot, polarmanager, polarinstall), the deploy tarball, install.sh,
# install.ps1 and SHA256SUMS (seven files), and caches the pinned Temurin JREs of install/jre.txt in
# ~/.cache/polarinstall-build. Used by the release workflow
# and the e2e jobs.
#   install/build-release.sh <tag> <out-dir>
# The tag is v<VERSION> (the VERSION file: x.y.z, x.y.z-rc.N, x.y.z-beta.N or the rawhide date id YYYYMMDD-N). The out-dir must be
# empty or absent. Refuses a tree with uncommitted changes to tracked files (the jars are built from the working
# tree, the tarball from HEAD) unless ALLOW_DIRTY=1.
# SKIP_APPS=1 skips the JRE downloads (they are only needed for publishing); never for a real release.
# The window app (kt/polarinstall-gui) is not built or shipped any more.
set -euo pipefail

die() { echo "build-release.sh: $*" >&2; exit 1; }

[[ $# -eq 2 ]] || die "usage: build-release.sh <tag> <out-dir>"
TAG="$1" OUT="$2"
[[ $TAG =~ ^v([0-9]+\.[0-9]+\.[0-9]+(-(rc|beta)\.[0-9]+)?|[0-9]{8}-[0-9]+)$ ]] || die "bad release tag: $TAG (want vX.Y.Z, vX.Y.Z-rc.N, vX.Y.Z-beta.N or vYYYYMMDD-N)"

HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE/.."
# Every release carries the one version of VERSION (install/stamp-version.sh sets it): the tag is v<VERSION>.
VERSION_FILE="$(tr -d '[:space:]' < VERSION)"
[[ $TAG == "v$VERSION_FILE" ]] || die "tag $TAG does not match VERSION ($VERSION_FILE)"

if [[ -n "$(git status --porcelain --untracked-files=no)" && "${ALLOW_DIRTY:-}" != 1 ]]; then
  die "uncommitted changes to tracked files; commit them (or set ALLOW_DIRTY=1 for a throwaway build)"
fi

# A pre-release tag (anything with a '-') builds the bot on the prerelease channel.
CHANNEL=stable
[[ $TAG == *-* ]] && CHANNEL=prerelease

REV="$(git rev-parse --short HEAD)"
# The commit's date, not today's: building the same commit twice gives the same jars.
BUILD_DATE="$(git show -s --format=%cs HEAD)"

mkdir -p "$OUT"
[[ -z "$(ls -A "$OUT")" ]] || die "$OUT is not empty"
OUT="$(cd "$OUT" && pwd)"

echo "== Building the jars ($TAG, rev $REV, channel $CHANNEL)"
./gradlew --console=plain :polarbot:shadowJar :polarmanager:shadowJar :polarinstall:shadowJar \
  -Ppolarbot.channel="$CHANNEL" -Ppolarbot.gitRev="$REV" -Ppolarbot.buildDate="$BUILD_DATE" \
  -Ppolarmanager.gitRev="$REV" -Ppolarmanager.buildDate="$BUILD_DATE" \
  -Ppolarinstall.release="$TAG"

for jar in polarbot polarmanager polarinstall; do
  src="kt/$jar/build/libs/$jar.jar"
  [[ -f $src ]] || die "$src was not built"
  cp "$src" "$OUT/$jar.jar"
done

echo "== Building PolarBridge (bukkit, velocity; fabric and neoforge are separate Gradle builds; Java 25)"
rm -f polarbridge/*/build/libs/*.jar
(cd polarbridge && ./gradlew --console=plain :bukkit:jar :velocity:jar)
(cd polarbridge/fabric && ./gradlew --console=plain build)
(cd polarbridge/neoforge && ./gradlew --console=plain build)

echo "== Packing deploy/ (committed files of HEAD only) plus polarbridge/PolarBridge-<platform>-<version>.jar (bukkit, velocity, fabric, neoforge) and polarscript/"
PACK="$(mktemp -d)"
trap 'rm -rf "$PACK"' EXIT
export COPYFILE_DISABLE=1
git archive --format=tar HEAD deploy kt/polarmanager/config.example.toml polarscript/script.lua polarscript/playlist.xml | tar -x -C "$PACK"
mkdir "$PACK/polarbridge"
for p in bukkit velocity fabric neoforge; do
  mapfile -t jars < <(compgen -G "polarbridge/$p/build/libs/PolarBridge-$p-*.jar" || true)
  [[ ${#jars[@]} -eq 1 && -f ${jars[0]} ]] || die "expected one PolarBridge-$p jar in polarbridge/$p/build/libs"
  cp "${jars[0]}" "$PACK/polarbridge/"
done
# GNU tar: fixed order, times and owners, so the same commit packs to the same bytes.
TARFLAGS=()
if tar --version 2>/dev/null | grep -q GNU; then
  TARFLAGS=(--sort=name "--mtime=$BUILD_DATE" --owner=0 --group=0 --numeric-owner)
fi
tar -c ${TARFLAGS[@]+"${TARFLAGS[@]}"} -C "$PACK" deploy kt polarscript polarbridge | gzip -n > "$OUT/polarsystems-deploy.tar.gz"
rm -rf "$PACK"

sums() { (cd "$OUT" && sha256sum -- "$@" | LC_ALL=C sort -k2); }

# render.sh reads the hashes of the four assets from SHA256SUMS and bakes them into the scripts.
sums polarbot.jar polarinstall.jar polarmanager.jar polarsystems-deploy.tar.gz > "$OUT/SHA256SUMS"
echo "== Rendering install.sh and install.ps1"
bash install/render.sh "$TAG" "$OUT" "$OUT"
sums install.ps1 install.sh polarbot.jar polarinstall.jar polarmanager.jar polarsystems-deploy.tar.gz > "$OUT/SHA256SUMS.new"
mv "$OUT/SHA256SUMS.new" "$OUT/SHA256SUMS"
(cd "$OUT" && sha256sum -c --strict SHA256SUMS)
bash install/tests/versions-test.sh --tag "$TAG" "$OUT" || die "an artifact reports another version than VERSION"

if [[ "${SKIP_APPS:-}" == 1 ]]; then
  echo "== Release directory ready (SKIP_APPS=1, JREs not fetched): $OUT"
  exit 0
fi

echo "== Fetching the pinned JREs"
JRE_VERSION="$(awk '$1 == "version" { print $2 }' install/jre.txt)"
JRE_ROOT="${JRE_VERSION}-jre"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/polarinstall-build"
mkdir -p "$CACHE"
JRE_URL="https://github.com/adoptium/temurin25-binaries/releases/download/${JRE_VERSION//+/%2B}"
# fetch_jre <platform>: prints the path of the verified archive in the cache.
fetch_jre() {
  local file sha got
  read -r file sha < <(awk -v p="$1" '$1 == p { print $2, $3 }' install/jre.txt)
  [[ -n ${file:-} && -n ${sha:-} ]] || die "no $1 entry in install/jre.txt"
  if [[ -f $CACHE/$file ]]; then
    got="$(sha256sum "$CACHE/$file" | cut -d' ' -f1)"
    [[ $got == "$sha" ]] || { echo "cached $file is corrupt, fetching again" >&2; rm -f "$CACHE/$file"; }
  fi
  if [[ ! -f $CACHE/$file ]]; then
    echo "   downloading $file" >&2
    curl -fsSL -o "$CACHE/$file.part" "$JRE_URL/$file" || { rm -f "$CACHE/$file.part"; die "download of $file failed"; }
    got="$(sha256sum "$CACHE/$file.part" | cut -d' ' -f1)"
    if [[ $got != "$sha" ]]; then
      rm -f "$CACHE/$file.part"
      die "$file does not match the SHA-256 pinned in install/jre.txt (got $got)"
    fi
    mv "$CACHE/$file.part" "$CACHE/$file"
  fi
  echo "$CACHE/$file"
}
JRE_LINUX_X64="$(fetch_jre linux-x64)"
JRE_LINUX_AARCH64="$(fetch_jre linux-aarch64)"
JRE_MAC_X64="$(fetch_jre mac-x64)"
JRE_MAC_AARCH64="$(fetch_jre mac-aarch64)"
JRE_WINDOWS_X64="$(fetch_jre windows-x64)"

echo "== Release directory ready: $OUT"
