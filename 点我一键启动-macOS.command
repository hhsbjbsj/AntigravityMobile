#!/usr/bin/env bash
# Antigravity 手机伴侣 — macOS 傻瓜式双击一键启动
set -e
export PATH="/opt/homebrew/bin:/usr/local/bin:$HOME/.nvm/versions/node/$(ls -1 "$HOME/.nvm/versions/node" 2>/dev/null | tail -n 1)/bin:$PATH"

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$DIR"

# 解除 macOS 从浏览器下载后的隔离属性，防止系统拦截 desktop-helper
xattr -dr com.apple.quarantine "$DIR" 2>/dev/null || true

echo "======================================================="
echo "  Antigravity 手机伴侣 — macOS 一键启动整套服务"
echo "======================================================="
echo ""

# 1. 检查 Node.js
if ! command -v node >/dev/null 2>&1; then
  echo "[错误] 未检测到 Node.js 18+！"
  echo "请前往 https://nodejs.org/ 下载安装，或在终端执行：brew install node"
  read -r -p "按回车键退出..."
  exit 1
fi

# 2. 首次运行自动安装依赖
if [ ! -d "$DIR/node_modules" ]; then
  echo "[首次运行] 正在自动安装 Node 依赖 (npm install --omit=dev)..."
  npm install --omit=dev --no-audit --no-fund
fi

# 3. 如果 Antigravity 未运行，自动以 CDP 调试端口拉起（绝不强杀正在运行的窗口）
if ! pgrep -if "Antigravity" >/dev/null 2>&1; then
  if [ -d "/Applications/Antigravity.app" ]; then
    echo "[1/3] 正在以远程调试模式（端口 9333）启动 Antigravity..."
    open -a "/Applications/Antigravity.app" --args --remote-debugging-port=9333
    sleep 2
  elif [ -d "$HOME/Applications/Antigravity.app" ]; then
    echo "[1/3] 正在以远程调试模式（端口 9333）启动 Antigravity..."
    open -a "$HOME/Applications/Antigravity.app" --args --remote-debugging-port=9333
    sleep 2
  fi
else
  echo "[1/3] 检测到 Antigravity 已在运行。"
fi

# 4. 清理旧的端口 5000 / desktop-helper 进程（兼容 macOS BSD xargs）
echo "[2/3] 正在清理旧的服务进程..."
pkill -f "rust-helper/target/release/desktop-helper" 2>/dev/null || true
OLD_PIDS=$(lsof -tiTCP:5000 -sTCP:LISTEN 2>/dev/null || true)
if [ -n "$OLD_PIDS" ]; then
  kill -9 $OLD_PIDS 2>/dev/null || true
fi

export MOBILE_SKIP_AUTH_PROMPT=1

echo "[3/3] 正在启动 macOS 原生多屏控制引擎 + 桥接服务..."
echo ""
echo "💡 首次在 macOS 远程控屏重要提示："
echo "   如果手机能看到画面但鼠标点不动，请打开："
echo "   「系统设置 → 隐私与安全性 → 屏幕录制」与「辅助功能」"
echo "   勾选「终端 (Terminal)」和「desktop-helper」，然后重新双击本脚本即可！"
echo "======================================================="
echo ""

# 3 秒后自动弹出高清扫码连接页
(sleep 3 && open "http://localhost:5000/connect" 2>/dev/null || true) &

HELPER="$DIR/rust-helper/target/release/desktop-helper"
chmod +x "$DIR/scripts/start-bridge.sh" 2>/dev/null || true
if [ -f "$HELPER" ]; then
  chmod +x "$HELPER" 2>/dev/null || true
  exec "$HELPER"
else
  echo "⚠️  未找到 macOS 预编译 desktop-helper，将仅启动桥接服务。"
  exec node "$DIR/src/http-server.mjs"
fi
