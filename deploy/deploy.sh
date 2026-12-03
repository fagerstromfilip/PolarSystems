#!/usr/bin/env bash
# Build PolarBot locally and stage it for install on the server. Run locally:
#   deploy/deploy.sh [ssh-host] [channel] [git-ref]
#   stable  -> PolarBot (unit polarbot): the newest release tag (v*), unless git-ref is given
#   other   -> another instance (unit polarbot-<channel>): HEAD
# The jars are Kotlin jars (Java 21 bytecode, run on the server's newer Java). The jars are built
# locally from the working tree, which must therefore be the tree at that ref with no
# uncommitted changes. The tree at the ref is shipped with `git archive` to
# ~/deploy/<instance>/src on the host (replaced each time) and the jars are copied next to it
# as src/polarbot.jar and src/polarmanager.jar. Nothing is compiled on the server.
# Channel polarweb ships polarweb.jar (accounts, dashboard, docs search) instead, to
# ~/deploy/polarweb/src: the newest v* tag unless git-ref is given.
# Same checks as the bot (clean tree, the tree being shipped is the ref). Afterwards on the server:
#   cd ~/deploy/polarweb/src && sudo ./deploy/polarweb/install.sh
# For the bot:
#   stable:  cd ~/deploy/polarbot/src && sudo ./deploy/install.sh
#   other:   cd ~/deploy/polarbot-<channel>/src && sudo ./deploy/install.sh --instance <channel>
#            (and sudo ./deploy/polarmanager/install.sh for PolarManager, from its jar)
set -euo pipefail
HOST="${1:-server}"
CHANNEL="${2:-stable}"
cd "$(git rev-parse --show-toplevel)"
if [[ "$CHANNEL" == stable ]]; then
  INSTANCE=polarbot
  REF="${3:-$(git describe --tags --abbrev=0 --match 'v[0-9]*' HEAD)}"
elif [[ "$CHANNEL" == polarweb ]]; then
  INSTANCE=polarweb
  REF="${3:-$(git describe --tags --abbrev=0 --match 'v[0-9]*' HEAD)}"
else
  INSTANCE="polarbot-$CHANNEL"
  REF="${3:-HEAD}"
fi
[[ "$CHANNEL" =~ ^[a-z0-9-]+$ ]] || { echo "bad channel: $CHANNEL" >&2; exit 1; }
REV="$(git rev-parse --short "$REF^{commit}")"
# Baked into the jar (/about, startup log); the jar build has no .git.
BUILD_DATE="$(date -u +%Y-%m-%d)"
# The jars come from the working tree, so it must be the tree being shipped (checked before shipping).
[[ "$(git rev-parse HEAD)" == "$(git rev-parse "$REF^{commit}")" && -z "$(git status --porcelain --untracked-files=no)" ]] \
  || { echo "$CHANNEL channel: the jars are built from the working tree; check out $REF with no uncommitted changes" >&2; exit 1; }
echo "== Shipping $REF ($REV) to $HOST:~/deploy/$INSTANCE/src"
# Remote commands run under bash explicitly (the login shell may be fish).
git archive --format=tar --prefix=src/ "$REF" | ssh "$HOST" bash -c \
  "'set -e; mkdir -p ~/deploy/$INSTANCE; cd ~/deploy/$INSTANCE; rm -rf src.old; if [ -d src ]; then mv src src.old; fi; tar -xf -; rm -rf src.old'"
if [[ "$INSTANCE" == polarweb* ]]; then
  echo "== Building polarweb.jar locally"
  ./gradlew --console=plain :polarweb:shadowJar -Ppolarweb.gitRev="$REV" -Ppolarweb.buildDate="$BUILD_DATE"
  WJAR=kt/polarweb/build/libs/polarweb.jar
  [[ -f "$WJAR" ]] || { echo "$WJAR was not built" >&2; exit 1; }
  ssh "$HOST" bash -c "'cat > ~/deploy/$INSTANCE/src/polarweb.jar.part && mv ~/deploy/$INSTANCE/src/polarweb.jar.part ~/deploy/$INSTANCE/src/polarweb.jar'" < "$WJAR"
  echo "== Done. On $HOST run: cd ~/deploy/$INSTANCE/src && sudo ./deploy/polarweb/install.sh"
  exit 0
fi
echo "== Building polarbot.jar locally (channel $CHANNEL)"
./gradlew --console=plain :polarbot:shadowJar -Ppolarbot.channel="$CHANNEL" -Ppolarbot.gitRev="$REV" -Ppolarbot.buildDate="$BUILD_DATE"
JAR=kt/polarbot/build/libs/polarbot.jar
[[ -f "$JAR" ]] || { echo "$JAR was not built" >&2; exit 1; }
ssh "$HOST" bash -c "'cat > ~/deploy/$INSTANCE/src/polarbot.jar.part && mv ~/deploy/$INSTANCE/src/polarbot.jar.part ~/deploy/$INSTANCE/src/polarbot.jar'" < "$JAR"
echo "== Building polarmanager.jar locally"
./gradlew --console=plain :polarmanager:shadowJar -Ppolarmanager.gitRev="$REV" -Ppolarmanager.buildDate="$BUILD_DATE"
MJAR=kt/polarmanager/build/libs/polarmanager.jar
[[ -f "$MJAR" ]] || { echo "$MJAR was not built" >&2; exit 1; }
ssh "$HOST" bash -c "'cat > ~/deploy/$INSTANCE/src/polarmanager.jar.part && mv ~/deploy/$INSTANCE/src/polarmanager.jar.part ~/deploy/$INSTANCE/src/polarmanager.jar'" < "$MJAR"
if [[ "$INSTANCE" == polarbot ]]; then
  echo "== Done. On $HOST run: cd ~/deploy/polarbot/src && sudo ./deploy/install.sh"
else
  echo "== Done. On $HOST run: cd ~/deploy/$INSTANCE/src && sudo ./deploy/install.sh --instance $CHANNEL"
fi
