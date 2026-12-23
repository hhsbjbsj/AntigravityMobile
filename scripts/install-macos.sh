#!/usr/bin/env bash
# Antigravity Mobile — One-Line macOS Installer
# Usage:
#   curl -fsSL https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install-macos.sh | bash
set -e

REPO="hhsbjbsj/AntigravityMobile"
INSTALL_DIR="$HOME/Applications/AntigravityMobile"
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

echo ""
echo "======================================================"
echo "  Antigravity 手机伴侣 — macOS 一键安装脚本"
echo "======================================================"
echo ""

# 1. Check Node.js
if ! command -v node >/dev/null 2>&1; then
  echo "[错误] 未检测到 Node.js 18+，请先安装：brew install node 或 https://nodejs.org/"
  exit 1
fi
echo "[1/4] Node.js 已就绪: $(node -v)"

# 2. Fetch latest Release tag
echo "[2/4] 正在获取 GitHub 最新版本..."
TAG=$(curl -fsSL "https://api.github.com/repos/$REPO/releases/latest" 2>/dev/null | grep -oE '"tag_name"\s*:\s*"[^"]+"' | head -n 1 | cut -d'"' -f4 || true)
if [ -z "$TAG" ]; then
  TAG=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest" | sed 's#.*/tag/##')
fi
if [ -z "$TAG" ]; then
  echo "[错误] 无法获取最新版版本号，请手动访问：https://github.com/$REPO/releases/latest"
  exit 1
fi
echo "      最新版本: $TAG"

# 3. Download macOS bundle (with China mirror fallback)
ZIP_URL="https://github.com/$REPO/releases/download/$TAG/AntigravityMobile-$TAG-macOS.zip"
TMP_ZIP="/tmp/AntigravityMobile-$TAG-macOS.zip"
echo "[3/4] 正在下载 $TAG macOS 便携包..."
if ! curl -fL --connect-timeout 15 "$ZIP_URL" -o "$TMP_ZIP" 2>/dev/null; then
  echo "      切换国内加速镜像重试..."
  curl -fL "https://ghfast.top/$ZIP_URL" -o "$TMP_ZIP"
fi

# 4. Extract, un-quarantine, install Node deps, link Desktop shortcut
echo "[4/4] 正在安装到 $INSTALL_DIR ..."
pkill -f "rust-helper/target/release/desktop-helper" 2>/dev/null || true
OLD_PIDS=$(lsof -tiTCP:5000 -sTCP:LISTEN 2>/dev/null || true)
if [ -n "$OLD_PIDS" ]; then
  kill -9 $OLD_PIDS 2>/dev/null || true
fi

mkdir -p "$INSTALL_DIR"
unzip -o -q "$TMP_ZIP" -d "$INSTALL_DIR"
rm -f "$TMP_ZIP"
xattr -dr com.apple.quarantine "$INSTALL_DIR" 2>/dev/null || true
chmod +x "$INSTALL_DIR/点我一键启动-macOS.command" "$INSTALL_DIR/scripts/start-bridge.sh" "$INSTALL_DIR/rust-helper/target/release/desktop-helper" 2>/dev/null || true

(cd "$INSTALL_DIR" && npm install --omit=dev --no-audit --no-fund)

ln -sf "$INSTALL_DIR/点我一键启动-macOS.command" "$HOME/Desktop/启动Antigravity手机伴侣.command" 2>/dev/null || true

echo ""
echo "✅ macOS 安装完成！"
echo "🖥️  已在桌面创建快捷启动图标：「启动Antigravity手机伴侣.command」"
echo "⚠️  首次远程控屏请在「系统设置 → 隐私与安全性」中开启「屏幕录制」与「辅助功能」权限。"
echo "🚀 正在启动服务..."
open "$INSTALL_DIR/点我一键启动-macOS.command"
