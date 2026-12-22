#!/usr/bin/env node
/**
 * Antigravity Mobile Launcher
 * 
 * One-click script that:
 * 1. Starts the HTTP telemetry server
 * 2. Finds Antigravity installation (Windows/Mac/Linux)
 * 3. Launches Antigravity with CDP enabled (--remote-debugging-port=9222)
 * 
 * Usage: node launcher.mjs
 */

import { spawn, exec, fork } from 'child_process';
import { existsSync } from 'fs';
import { platform, homedir, networkInterfaces } from 'os';
import { join, dirname } from 'path';
import { fileURLToPath } from 'url';

import * as Config from './config.mjs';

const __dirname = dirname(fileURLToPath(import.meta.url));
const CDP_PORT = Config.getConfig('devices')?.find(d => d.active)?.cdpPort || 9333; // Edge 常用 9222，默认使用 9333
const HTTP_PORT = Config.getConfig('server.port') || 5000;

// ============================================================================
// Antigravity Installation Paths by Platform
// ============================================================================
const ANTIGRAVITY_PATHS = {
    win32: [
        join(process.env.LOCALAPPDATA || '', 'Programs', 'Antigravity', 'Antigravity.exe'),
        join(process.env.LOCALAPPDATA || '', 'Antigravity', 'Antigravity.exe'),
        join(process.env.PROGRAMFILES || '', 'Antigravity', 'Antigravity.exe'),
        join(process.env['PROGRAMFILES(X86)'] || '', 'Antigravity', 'Antigravity.exe'),
        join(homedir(), 'AppData', 'Local', 'Programs', 'Antigravity', 'Antigravity.exe'),
        join(homedir(), 'AppData', 'Local', 'Antigravity', 'Antigravity.exe'),
    ],
    darwin: [
        '/Applications/Antigravity.app/Contents/MacOS/Antigravity',
        join(homedir(), 'Applications', 'Antigravity.app', 'Contents', 'MacOS', 'Antigravity'),
    ],
    linux: [
        '/usr/bin/antigravity',
        '/usr/local/bin/antigravity',
        '/opt/Antigravity/antigravity',
        join(homedir(), '.local', 'bin', 'antigravity'),
    ]
};

// ============================================================================
// Helper Functions
// ============================================================================
function log(emoji, message) {
    console.log(`${emoji}  ${message}`);
}

function logSection(title) {
    console.log(`\n${'─'.repeat(50)}`);
    console.log(`  ${title}`);
    console.log(`${'─'.repeat(50)}`);
}

async function findAntigravityPath() {
    const os = platform();
    const paths = ANTIGRAVITY_PATHS[os] || [];

    for (const p of paths) {
        if (p && existsSync(p)) return p;
    }

    // Try system commands
    if (os === 'win32') {
        return await findViaCommand(`where Antigravity.exe`);
    } else {
        return await findViaCommand(`which antigravity`);
    }
}

async function findViaCommand(cmd) {
    return new Promise((resolve) => {
        exec(cmd, (err, stdout) => {
            const path = stdout?.split('\n')[0]?.trim();
            resolve(path && existsSync(path) ? path : null);
        });
    });
}

async function isPortInUse(port) {
    return new Promise((resolve) => {
        const cmd = platform() === 'win32'
            ? `netstat -ano | findstr :${port} | findstr LISTENING`
            : `lsof -i :${port}`;

        exec(cmd, (err, stdout) => {
            resolve(stdout && stdout.trim().length > 0);
        });
    });
}

function getLocalIPs() {
    const ips = [];
    const nets = networkInterfaces();
    for (const name of Object.keys(nets)) {
        for (const net of nets[name]) {
            if (net.family === 'IPv4' && !net.internal) {
                ips.push({ address: net.address, name: name.toLowerCase() });
            }
        }
    }
    return ips;
}

function getBestIP(ipEntries) {
    // Prefer real network interfaces (Wi-Fi, Ethernet) over virtual adapters
    const realPatterns = ['wi-fi', 'wifi', 'wlan', 'ethernet', 'eth', 'en0', 'en1'];
    const virtualPatterns = ['vmware', 'virtualbox', 'vbox', 'hyper-v', 'vethernet', 'docker', 'wsl', 'loopback'];

    // Filter to 192.168.x.x IPs that aren't .1 (gateway/host addresses)
    const candidates = ipEntries.filter(e =>
        e.address.startsWith('192.168.') && !e.address.endsWith('.1')
    );

    // Try real interface names first
    for (const pattern of realPatterns) {
        const match = candidates.find(e => e.name.includes(pattern));
        if (match) return match.address;
    }

    // Try any non-virtual candidate
    const nonVirtual = candidates.find(e =>
        !virtualPatterns.some(v => e.name.includes(v))
    );
    if (nonVirtual) return nonVirtual.address;

    // Fall back to any 192.168.x.x
    const any192 = ipEntries.find(e => e.address.startsWith('192.168.'));
    if (any192) return any192.address;

    return ipEntries[0]?.address || 'YOUR_IP';
}

async function waitForServer(port, timeout = 10000) {
    const start = Date.now();
    while (Date.now() - start < timeout) {
        try {
            const res = await fetch(`http://localhost:${port}/api/status`);
            if (res.ok) return true;
        } catch { }
        await new Promise(r => setTimeout(r, 500));
    }
    return false;
}

async function waitForCDP(port, timeout = 10000) {
    const start = Date.now();
    while (Date.now() - start < timeout) {
        try {
            const res = await fetch(`http://localhost:${port}/json/version`);
            if (res.ok) return true;
        } catch { }
        await new Promise(r => setTimeout(r, 500));
    }
    return false;
}

// ============================================================================
// Main Launch Sequence
// ============================================================================
async function main() {
    console.log(`
╔════════════════════════════════════════════════════════╗
║          ⚡ Antigravity Mobile 启动器                  ║
╠════════════════════════════════════════════════════════╣
║  一键启动移动端桥接服务 + 开启 Antigravity CDP 调试    ║
╚════════════════════════════════════════════════════════╝
    `);

    const os = platform();
    log('💻', `当前系统: ${os}`);

    // ========================================================================
    // Step 1: Start HTTP Server
    // ========================================================================
    logSection('🌐 启动 HTTP 桥接服务');

    const httpServerPath = join(__dirname, 'http-server.mjs');

    if (!existsSync(httpServerPath)) {
        log('❌', `未找到 HTTP 服务文件: ${httpServerPath}`);
        process.exit(1);
    }

    if (await isPortInUse(HTTP_PORT)) {
        log('✅', `HTTP 服务已在端口 ${HTTP_PORT} 运行`);
    } else {
        log('🚀', '正在启动 HTTP 服务...');

        // Use fork for better subprocess handling
        const httpServer = spawn('node', [httpServerPath], {
            cwd: join(__dirname, '..'),
            stdio: 'ignore',
            detached: true,
            windowsHide: true,
            env: { ...process.env } // Pass all environment variables including MOBILE_PIN
        });
        httpServer.unref();

        // Wait for server to be ready
        const serverReady = await waitForServer(HTTP_PORT, 8000);
        if (serverReady) {
            log('✅', `HTTP 服务已启动，端口 ${HTTP_PORT}`);
        } else {
            log('⚠️', 'HTTP 服务可能仍在启动中...');
        }
    }

    // ========================================================================
    // Step 2: Find Antigravity
    // ========================================================================
    logSection('🔍 查找 Antigravity 安装路径');

    const antigravityPath = await findAntigravityPath();

    if (!antigravityPath) {
        log('❌', '未能自动找到 Antigravity 安装路径！');
        console.log('\n请先安装 Antigravity 或手动指定路径:');
        console.log('  ANTIGRAVITY_PATH=/path/to/antigravity node src/launcher.mjs\n');
        process.exit(1);
    }

    log('✅', `已找到: ${antigravityPath}`);

    // ========================================================================
    // Step 3: Check if Antigravity already running with CDP
    // ========================================================================
    logSection('🔌 检查 CDP 远程调试');

    const cdpAlreadyRunning = await waitForCDP(CDP_PORT, 2000);

    if (cdpAlreadyRunning) {
        log('✅', `CDP 调试已在端口 ${CDP_PORT} 激活`);
    } else {
        // Check if Antigravity is already running (without CDP)
        const antigravityRunning = await new Promise((resolve) => {
            const cmd = platform() === 'win32'
                ? 'tasklist /FI "IMAGENAME eq Antigravity.exe" /NH'
                : 'pgrep -f Antigravity';
            exec(cmd, (err, stdout) => {
                resolve(stdout && stdout.toLowerCase().includes('antigravity'));
            });
        });

        if (antigravityRunning) {
            log('⚠️', `检测到 Antigravity 已运行，但端口 ${CDP_PORT} 未启用 CDP`);
            log('📝', '正在重启 Antigravity 以启用 CDP 调试模式...');

            // Kill existing Antigravity to relaunch with CDP flag
            await new Promise((resolve) => {
                const cmd = platform() === 'win32'
                    ? 'taskkill /IM Antigravity.exe /F'
                    : 'pkill -f Antigravity';
                exec(cmd, () => {
                    setTimeout(resolve, 1500); // Wait for process to fully exit
                });
            });
        }

        // ========================================================================
        // Step 4: Launch Antigravity with CDP
        // ========================================================================
        logSection('🚀 启动 Antigravity');

        log('📝', `启动参数: --remote-debugging-port=${CDP_PORT}`);

        const antigravity = spawn(antigravityPath, [`--remote-debugging-port=${CDP_PORT}`], {
            detached: true,
            stdio: 'ignore',
            windowsHide: false
        });
        antigravity.unref();

        // Wait for CDP to be ready
        log('⏳', '等待 Antigravity 启动...');
        const cdpReady = await waitForCDP(CDP_PORT, 15000);

        if (cdpReady) {
            log('✅', 'CDP 远程调试已就绪！');
        } else {
            log('⚠️', 'CDP 暂未响应，Antigravity 可能还需要几秒加载');
        }
    }

    // ========================================================================
    // Step 5: Final Status
    // ========================================================================
    logSection('✨ 状态检查');

    // Check CDP
    try {
        const res = await fetch(`http://localhost:${CDP_PORT}/json/version`);
        const data = await res.json();
        log('✅', `CDP: ${data.Browser || '已连接'}`);
    } catch {
        log('❌', 'CDP: 无响应');
    }

    // Check HTTP
    try {
        const res = await fetch(`http://localhost:${HTTP_PORT}/api/status`);
        if (res.ok) log('✅', `HTTP 服务: 运行中`);
        else throw new Error();
    } catch {
        log('❌', 'HTTP 服务: 无响应');
    }

    // ========================================================================
    // Done!
    // ========================================================================
    const ips = getLocalIPs();
    const mainIP = getBestIP(ips);

    console.log(`
╔════════════════════════════════════════════════════════╗
║                   🎉 启动完成！                        ║
╠════════════════════════════════════════════════════════╣
║                                                        ║
║  📱 移动端面板:                                        ║
║     http://${mainIP}:${HTTP_PORT}
║                                                        ║
║  🖥️  本机访问:                                         ║
║     http://localhost:${HTTP_PORT}
║                                                        ║
║  ⚙️  管理后台:                                         ║
║     http://localhost:${HTTP_PORT}/admin
║                                                        ║
║  🧙 配置向导:                                         ║
║     http://localhost:${HTTP_PORT}/setup
║                                                        ║
╚════════════════════════════════════════════════════════╝
    `);

    if (ips.length > 1) {
        log('🌐', '所有可用局域网地址:');
        ips.forEach(e => console.log(`     http://${e.address}:${HTTP_PORT}`));
    }

    console.log('\n✅ 可以关闭此窗口，服务将在后台持续运行。\n');

    // Auto-open admin panel in default browser
    const adminUrl = `http://localhost:${HTTP_PORT}/admin`;
    try {
        const openCmd = os === 'win32' ? `start "" "${adminUrl}"`
            : os === 'darwin' ? `open "${adminUrl}"`
                : `xdg-open "${adminUrl}"`;
        exec(openCmd);
        log('🌐', `已在浏览器中打开管理后台`);
    } catch (e) {
        log('📝', `请手动打开管理后台: ${adminUrl}`);
    }
}

// ============================================================================
// CLI
// ============================================================================
const args = process.argv.slice(2);

if (args.includes('--help') || args.includes('-h')) {
    console.log(`
Antigravity Mobile Launcher

Usage: node launcher.mjs [options]

Options:
  --help, -h    Show this help

Environment Variables:
  ANTIGRAVITY_PATH   Custom path to Antigravity executable
    `);
    process.exit(0);
}

// Custom path from env
if (process.env.ANTIGRAVITY_PATH) {
    const customPath = process.env.ANTIGRAVITY_PATH;
    if (existsSync(customPath)) {
        ANTIGRAVITY_PATHS[platform()] = [customPath];
    }
}

// Run!
main().catch(err => {
    console.error('\n❌ Error:', err.message);
    process.exit(1);
});
