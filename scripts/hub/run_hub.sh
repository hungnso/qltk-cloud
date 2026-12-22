#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

PORT="${QLTK_HUB_PORT:-8080}"
HOST="${QLTK_HUB_HOST:-0.0.0.0}"

exec java -Xmx96m -Dfile.encoding=UTF-8 -jar "$SCRIPT_DIR/qltk-hub.jar" --host "$HOST" --port "$PORT" "$@"
