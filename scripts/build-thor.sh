#!/usr/bin/env bash
set -euo pipefail

APP_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
export NOUT_BUILD_DIR="${NOUT_BUILD_DIR:-$APP_DIR/build}"
exec "$APP_DIR/corpus/scripts/build.sh" "$@"
