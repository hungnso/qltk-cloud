#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

echo "=== CAI DAT QLTK CLOUD AGENT (UBUNTU — MAY CONG TY) ==="
if command -v apt-get >/dev/null 2>&1; then
    if [ "$(id -u)" -eq 0 ]; then
        apt-get update && apt-get install -y openjdk-8-jre xvfb fonts-dejavu-core
    else
        sudo apt-get update && sudo apt-get install -y openjdk-8-jre xvfb fonts-dejavu-core
    fi
fi

chmod +x "$SCRIPT_DIR/run_agent_ubuntu.sh" "$SCRIPT_DIR/setup_agent_ubuntu.sh" 2>/dev/null || true
echo "[OK] Cai dat Agent xong!"
echo "     Sua file run_agent_ubuntu.sh (dien domain Hub + AGENT_KEY) roi chay: ./run_agent_ubuntu.sh"
