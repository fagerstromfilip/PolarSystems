#!/usr/bin/env bash
# Runs the whole browser suite (Chromium, Firefox, WebKit; a missing engine fails) inside the official Playwright image
# with rootless podman, for hosts whose libraries WebKit cannot use (e.g. Fedora). The image brings the browsers, the system
# libs and a JDK; Gradle's cache lives in the named volume polar-gradle-cache.
#   bash deploy/tests/browsers-container.sh [extra gradle args]
set -euo pipefail
cd "$(dirname "$0")/../.."
VER=$(sed -n 's/^playwright = "\(.*\)"/\1/p' gradle/libs.versions.toml)
# --ipc=host: Chromium/WebKit share memory through /dev/shm; the default 64 MB container /dev/shm crashes them.
exec podman run --rm --ipc=host \
  -v "$PWD":/work:Z -v polar-gradle-cache:/root/.gradle -w /work \
  -e PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
  "mcr.microsoft.com/playwright/java:v$VER-noble" \
  ./gradlew --no-daemon :browser-tests:browserTest -PrequireAll "$@"
