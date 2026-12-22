#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# === CAU HINH KET NOI VE HUB ===
HUB_URL="${QLTK_HUB_URL:-wss://qltk.yourdomain.com/ws/agent}"
AGENT_KEY="${QLTK_AGENT_KEY:-qltk_secret_key_2026}"
NODE_ID="${QLTK_NODE_ID:-cong-ty}"
NODE_LABEL="${QLTK_NODE_LABEL:-Máy Công Ty (Ubuntu)}"
DATA_DIR="${QLTK_DIR:-$SCRIPT_DIR}"

find_java() {
    if [ -n "${QLTK_JAVA:-}" ] && [ -x "$QLTK_JAVA" ]; then echo "$QLTK_JAVA"; return 0; fi
    for p in \
        /usr/lib/jvm/java-8-openjdk-amd64/jre/bin/java \
        /usr/lib/jvm/java-8-openjdk-amd64/bin/java \
        /usr/lib/jvm/java-8-openjdk-arm64/jre/bin/java \
        /usr/lib/jvm/java-8-openjdk-arm64/bin/java; do
        if [ -x "$p" ]; then echo "$p"; return 0; fi
    done
    command -v java
}

JAVA_BIN="$(find_java)"

# Tu dong boc xvfb-run de MicroEmulator Swing render canvas du khong co man hinh / da khoa man hinh
if [ -z "${DISPLAY:-}" ] && command -v xvfb-run >/dev/null 2>&1; then
    exec xvfb-run -a -s "-screen 0 1280x1024x24" \
        "$JAVA_BIN" -Dfile.encoding=UTF-8 -jar "$SCRIPT_DIR/qltk-agent.jar" \
        --hub "$HUB_URL" --key "$AGENT_KEY" --node "$NODE_ID" --label "$NODE_LABEL" --dir "$DATA_DIR" "$@"
else
    exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -jar "$SCRIPT_DIR/qltk-agent.jar" \
        --hub "$HUB_URL" --key "$AGENT_KEY" --node "$NODE_ID" --label "$NODE_LABEL" --dir "$DATA_DIR" "$@"
fi
