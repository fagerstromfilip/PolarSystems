#!/usr/bin/env bash
# Released migrations are frozen: the migrator refuses a database whose applied migration changed
# (even a comment). New schema changes go into a new numbered file; add its hash here when released.
set -euo pipefail
cd "$(dirname "$0")/../.."
sha256sum --quiet -c deploy/tests/migrations.sha256 && echo "migrations: all released files unchanged"
