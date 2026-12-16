#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
if [[ $# -gt 1 || ( $# -eq 1 && "$1" != thor ) ]]; then
    printf 'Usage: %s [thor]  (builds SLAB Corpus)\n' "$0" >&2
    exit 2
fi
export NOUT_BUILD_DIR="${NOUT_BUILD_DIR:-$APP_DIR/build}"
exec "$APP_DIR/corpus/scripts/build.sh"
