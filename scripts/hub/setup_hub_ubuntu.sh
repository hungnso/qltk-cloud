#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

echo "=== CAI DAT QLTK CLOUD HUB (UBUNTU) ==="
if command -v apt-get >/dev/null 2>&1; then
    if [ "$(id -u)" -eq 0 ]; then
        apt-get update && apt-get install -y openjdk-8-jre-headless
    else
        sudo apt-get update && sudo apt-get install -y openjdk-8-jre-headless
    fi
fi

chmod +x "$SCRIPT_DIR/run_hub.sh" "$SCRIPT_DIR/setup_hub_ubuntu.sh" 2>/dev/null || true
echo "[OK] Cai dat Hub xong! Chay: QLTK_HUB_PASS=matkhau_web QLTK_AGENT_KEY=khoa_agent ./run_hub.sh"
