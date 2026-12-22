#!/usr/bin/env bash
set -e
export PATH="/opt/homebrew/bin:/usr/local/bin:$HOME/.nvm/versions/node/$(ls -1 "$HOME/.nvm/versions/node" 2>/dev/null | tail -n 1)/bin:$PATH"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.."

export MOBILE_SKIP_AUTH_PROMPT=1

echo ""
echo "  正在启动 Antigravity Mobile 桥接服务 (http://0.0.0.0:5000)"
echo "  手机端可通过 Tailscale IP 或局域网 IP 的 5000 端口连接"
echo ""

exec node src/http-server.mjs
