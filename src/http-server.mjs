#!/usr/bin/env node
/**
 * Antigravity Mobile Bridge - HTTP Server
 * 
 * Features:
 * - CDP screenshot streaming (zero-token capture)
 * - CDP command injection (control agent from mobile)
 * - WebSocket real-time updates
 * - Live chat view replication
 * 
 * Usage: node http-server.mjs
 */

import express from 'express';
import { networkInterfaces, tmpdir, hostname } from 'os';
import { createServer } from 'http';
import dgram from 'dgram';
import { spawn, execFile } from 'child_process';
import { WebSocketServer, WebSocket } from 'ws';
import { join, dirname, extname, basename, resolve } from 'path';
import { fileURLToPath } from 'url';
import { writeFileSync, readFileSync, existsSync, mkdirSync, readdirSync, statSync, unlinkSync, watch } from 'fs';
import { createInterface } from 'readline';
import { createHash, randomBytes } from 'crypto';
import multer from 'multer';
import QRCode from 'qrcode';
import * as CDP from './cdp-client.mjs';
import * as ChatStream from './chat-stream.mjs';
import * as TranscriptReader from './transcript-reader.mjs';
import * as QuotaService from './quota-service.mjs';
import * as DashboardAnalytics from './dashboard-analytics.mjs';
import * as Config from './config.mjs';
import * as TelegramBot from './telegram-bot.mjs';
import * as Tunnel from './tunnel.mjs';
import * as Supervisor from './supervisor-service.mjs';
import * as OllamaClient from './ollama-client.mjs';
import * as Git from './git-service.mjs';
import * as HelperBridge from './helper-bridge.mjs';
import * as Pairing from './pairing-service.mjs';

const __dirname = dirname(fileURLToPath(import.meta.url));
const PROJECT_ROOT = join(__dirname, '..');

// ============================================================================
// Long-Running Stability Guards — never let transient CDP/WS/network errors kill Node overnight!
// ============================================================================
process.on('uncaughtException', (err) => {
    const msg = err?.stack || err?.message || String(err);
    console.error(`[${new Date().toISOString()}] ⚠️ uncaughtException (caught, server staying alive):`, msg);
    if (err?.code === 'EADDRINUSE') {
        console.error('❌ 端口 5000 被占用，退出以便守护进程清理后重启。');
        process.exit(1);
    }
});

process.on('unhandledRejection', (reason) => {
    const msg = reason?.stack || reason?.message || String(reason);
    console.error(`[${new Date().toISOString()}] ⚠️ unhandledRejection (caught, server staying alive):`, msg);
});

// ============================================================================
// Live Activity Feed — In-memory event ring buffer + disk session logs
// ============================================================================
const MAX_EVENTS = 100;
const activityEvents = [];
const LOGS_DIR = join(PROJECT_ROOT, 'data', 'logs');
if (!existsSync(LOGS_DIR)) mkdirSync(LOGS_DIR, { recursive: true });
let loggingPaused = false;

function getLogFile() {
    const date = new Date().toISOString().slice(0, 10);
    return join(LOGS_DIR, `session-${date}.jsonl`);
}

function emitEvent(type, message) {
    if (loggingPaused) return;
    const icons = {
        info: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="12" y1="16" x2="12" y2="12"/><line x1="12" y1="8" x2="12.01" y2="8"/></svg>',
        success: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#22c55e" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>',
        error: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#ef4444" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="15" y1="9" x2="9" y2="15"/><line x1="9" y1="9" x2="15" y2="15"/></svg>',
        warning: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#f59e0b" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"/><line x1="12" y1="9" x2="12" y2="13"/><line x1="12" y1="17" x2="12.01" y2="17"/></svg>',
        cdp: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22v-5"/><path d="M9 8V2"/><path d="M15 8V2"/><path d="M18 8v5a6 6 0 0 1-12 0V8z"/></svg>',
        config: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09a1.65 1.65 0 0 0-1.08-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83-2.83l.06-.06A1.65 1.65 0 0 0 4.68 15a1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09a1.65 1.65 0 0 0 1.51-1.08 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 2.83-2.83l.06.06A1.65 1.65 0 0 0 9 4.68a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 2.83l-.06.06A1.65 1.65 0 0 0 19.4 9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>',
        telegram: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="11" width="18" height="10" rx="2"/><circle cx="12" cy="5" r="2"/><path d="M12 7v4"/></svg>',
        screenshot: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z"/><circle cx="12" cy="13" r="4"/></svg>',
        command: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"/></svg>',
        device: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="3" width="20" height="14" rx="2" ry="2"/><line x1="8" y1="21" x2="16" y2="21"/><line x1="12" y1="17" x2="12" y2="21"/></svg>'
    };
    const event = { time: new Date().toISOString(), type, icon: icons[type] || icons.info, message };
    activityEvents.push(event);
    if (activityEvents.length > MAX_EVENTS) activityEvents.shift();
    // Persist to disk
    try { writeFileSync(getLogFile(), JSON.stringify(event) + '\n', { flag: 'a' }); } catch (e) { }
}
emitEvent('info', '服务正在启动...');

// ============================================================================
// Usage Analytics
// ============================================================================
const ANALYTICS_FILE = join(PROJECT_ROOT, 'data', 'analytics.json');
let analytics = { screenshots: 0, errors: 0, commands: 0, uptimeStart: Date.now(), dailyStats: {} };
try {
    if (existsSync(ANALYTICS_FILE)) analytics = JSON.parse(readFileSync(ANALYTICS_FILE, 'utf-8'));
    // Only set uptimeStart on very first launch — never overwrite
    if (!analytics.uptimeStart) {
        analytics.uptimeStart = Date.now();
        try { writeFileSync(ANALYTICS_FILE, JSON.stringify(analytics, null, 2), 'utf-8'); } catch (e) { }
    }
} catch (e) { }

function trackMetric(type) {
    analytics[type] = (analytics[type] || 0) + 1;
    const today = new Date().toISOString().slice(0, 10);
    if (!analytics.dailyStats) analytics.dailyStats = {};
    if (!analytics.dailyStats[today]) analytics.dailyStats[today] = { screenshots: 0, errors: 0, commands: 0 };
    analytics.dailyStats[today][type] = (analytics.dailyStats[today][type] || 0) + 1;
    try { writeFileSync(ANALYTICS_FILE, JSON.stringify(analytics, null, 2), 'utf-8'); } catch (e) { }
}

// ============================================================================
// Configuration
// ============================================================================
// HTTP + WebSocket share this single port. Default 5000; override via data/config.json -> server.port.
const HTTP_PORT = Config.getConfig('server.port') || 5000;
const DATA_DIR = join(PROJECT_ROOT, 'data');
const UPLOADS_DIR = join(PROJECT_ROOT, 'uploads');
const MESSAGES_FILE = join(DATA_DIR, 'messages.json');

// ============================================================================
// Authentication (Optional)
// ============================================================================
let authEnabled = false;
let authPinHash = null;
let validSessions = new Set();

function hashPin(pin) {
    return createHash('sha256').update(pin).digest('hex');
}

function generateSessionToken() {
    return randomBytes(32).toString('hex');
}

function validateSession(token) {
    if (!authEnabled) return true;
    return validSessions.has(token);
}

async function promptForAuth() {
    // Check for PIN from environment variable (non-interactive mode)
    if (process.env.MOBILE_PIN) {
        const pin = process.env.MOBILE_PIN;
        if (pin.length >= 4 && pin.length <= 6 && /^\d+$/.test(pin)) {
            authEnabled = true;
            authPinHash = hashPin(pin);
            console.log('🔐 已通过环境变量 MOBILE_PIN 启用 PIN 认证');
            return;
        } else {
            console.log('⚠️ MOBILE_PIN 格式无效（须为 4-6 位数字），将以无认证模式继续启动。');
            return;
        }
    }

    // Skip prompt if not running in an interactive terminal
    if (!process.stdin.isTTY) {
        console.log('ℹ️ 非交互模式 — 已关闭 PIN 认证（可设置 MOBILE_PIN 环境变量启用）');
        return;
    }

    // Explicitly skip the interactive prompt (used by the IDE auto-start task, whose
    // pseudo-terminal can report isTTY=true and would otherwise hang on input).
    if (process.env.MOBILE_SKIP_AUTH_PROMPT === '1') {
        console.log('ℹ️ 自动启动模式 — 跳过 PIN 交互提示（可设置 MOBILE_PIN 环境变量启用）');
        return;
    }

    const rl = createInterface({
        input: process.stdin,
        output: process.stdout
    });

    const question = (q) => new Promise(resolve => rl.question(q, resolve));

    console.log('\n' + '═'.repeat(50));
    console.log('🔐 安全认证配置');
    console.log('═'.repeat(50));

    const enableAuth = await question('是否启用 PIN 码登录认证？(y/N): ');

    if (enableAuth.toLowerCase() === 'y') {
        const pin = await question('请输入 4-6 位数字 PIN 码: ');

        if (pin.length >= 4 && pin.length <= 6 && /^\d+$/.test(pin)) {
            authEnabled = true;
            authPinHash = hashPin(pin);
            console.log('✅ PIN 认证已启用！');
        } else {
            console.log('⚠️ PIN 码无效（须为 4-6 位数字），将以无认证模式继续启动。');
        }
    } else {
        console.log('ℹ️ 已跳过认证，直接启动服务。');
    }

    console.log('═'.repeat(50) + '\n');
    rl.close();
}

// Ensure directories exist
if (!existsSync(DATA_DIR)) {
    mkdirSync(DATA_DIR, { recursive: true });
}
if (!existsSync(UPLOADS_DIR)) {
    mkdirSync(UPLOADS_DIR, { recursive: true });
}

// Multer configuration for image uploads
const storage = multer.diskStorage({
    destination: (req, file, cb) => cb(null, UPLOADS_DIR),
    filename: (req, file, cb) => {
        const uniqueName = `${Date.now()}-${Math.round(Math.random() * 1E9)}${extname(file.originalname)}`;
        cb(null, uniqueName);
    }
});
const upload = multer({
    storage,
    limits: { fileSize: 10 * 1024 * 1024 }, // 10MB limit
    fileFilter: (req, file, cb) => {
        const allowed = /jpeg|jpg|png|gif|webp|bmp/;
        const ext = allowed.test(extname(file.originalname).toLowerCase());
        const mime = allowed.test(file.mimetype);
        cb(null, ext && mime);
    }
});

// Generic uploads (phone → PC): any file type, kept in memory then written into
// the workspace by the /api/files/upload handler.
const uploadAny = multer({
    storage: multer.memoryStorage(),
    limits: { fileSize: 500 * 1024 * 1024 }, // 500MB
});

// Workspace path (will be set dynamically via IDE detection or default to repo root)
let workspacePath = resolve(PROJECT_ROOT);
let manualWorkspacePath = null; // Set when user explicitly selects a repo in the app
Supervisor.setProjectRoot(workspacePath);
let lastValidWorkspacePath = null;  // Track the last successfully detected path
let workspacePollingActive = false;
let workspacePollingInterval = null;
let consecutiveFailures = 0;  // Track consecutive CDP failures

// Start workspace polling to detect IDE's active folder
async function startWorkspacePolling() {
    if (workspacePollingActive) return;
    workspacePollingActive = true;

    const poll = async () => {
        try {
            // The live screencast holds the 2.0 app's single CDP slot — skip while active.
            if (CDP.isLiveActive()) return;
            // If the user explicitly picked a repo in the app, don't overwrite it via CDP polling.
            if (manualWorkspacePath && existsSync(manualWorkspacePath)) return;

            let detectedPath = await CDP.getWorkspacePath();

            if (!detectedPath) {
                consecutiveFailures++;
                // Don't log every failure, only occasional ones
                if (consecutiveFailures <= 3 || consecutiveFailures % 10 === 0) {
                    console.log(`[Workspace Poll] No path detected (${consecutiveFailures} consecutive failures)`);
                }
                // IMPORTANT: Don't revert to default - keep last valid path
                return;
            }

            // Reset failure counter on success
            consecutiveFailures = 0;

            // Normalize path: replace double backslashes with single & resolve
            detectedPath = resolve(detectedPath.replace(/\\\\/g, '\\'));
            if (!existsSync(detectedPath)) return;

            // Update last valid path
            lastValidWorkspacePath = detectedPath;

            if (!pathEquals(detectedPath, workspacePath)) {
                const oldPath = workspacePath;
                workspacePath = detectedPath;
                Supervisor.setProjectRoot(workspacePath);
                console.log(`📂 工作区已切换: ${oldPath} → ${workspacePath}`);

                // Broadcast to all connected clients
                broadcast('workspace_changed', {
                    path: workspacePath,
                    projectName: basename(workspacePath)
                });
            }
        } catch (e) {
            consecutiveFailures++;
            if (consecutiveFailures <= 3 || consecutiveFailures % 10 === 0) {
                console.log(`[Workspace Poll] Error (${consecutiveFailures}):`, e.message);
            }
            // IMPORTANT: Don't revert to default on error - keep current path
        }
    };

    // Initial check
    await poll();

    // Poll every 20 seconds (kept low-frequency so it doesn't contend with the
    // live-screen capture/input CDP connections).
    workspacePollingInterval = setInterval(poll, 20000);
}

function stopWorkspacePolling() {
    if (workspacePollingInterval) {
        clearInterval(workspacePollingInterval);
        workspacePollingInterval = null;
    }
    workspacePollingActive = false;
}

// ============================================================================


// ============================================================================
// Scheduled Screenshots — auto-capture gallery
// ============================================================================
const SCREENSHOTS_DIR = join(PROJECT_ROOT, 'data', 'screenshots');
if (!existsSync(SCREENSHOTS_DIR)) mkdirSync(SCREENSHOTS_DIR, { recursive: true });
let screenshotInterval = null;

function startScreenshotScheduler() {
    // Disabled: the mobile app now uses the live screencast view instead of a saved
    // screenshot timeline. Auto-capture via Page.captureScreenshot also hangs on an
    // idle window and competes with the screencast, so it stays off.
    return;
    if (screenshotInterval) return;
    if (!Config.getConfig('scheduledScreenshots.enabled')) return;
    screenshotInterval = setInterval(async () => {
        try {
            if (!Config.getConfig('scheduledScreenshots.enabled')) { stopScreenshotScheduler(); return; }
            const available = await CDP.isAvailable();
            if (!available?.available) return;
            const base64 = await CDP.captureScreenshot({ format: 'jpeg', quality: 60 });
            if (!base64) return;
            const ts = new Date().toISOString().replace(/[:.]/g, '-');
            const file = join(SCREENSHOTS_DIR, `screenshot-${ts}.jpg`);
            writeFileSync(file, Buffer.from(base64, 'base64'));
            trackMetric('screenshots');
        } catch (e) { }
    }, 30000);
}

function stopScreenshotScheduler() {
    if (screenshotInterval) { clearInterval(screenshotInterval); screenshotInterval = null; }
}

// Cross-platform path comparison (case-insensitive on Windows, case-sensitive on Mac/Linux)
const isWindows = process.platform === 'win32';
function pathStartsWith(path, prefix) {
    const p = resolve(path).replace(/[\\/]+$/, '');
    const pre = resolve(prefix).replace(/[\\/]+$/, '');
    const sep = isWindows ? '\\' : '/';
    if (isWindows) {
        const pl = p.toLowerCase();
        const prel = pre.toLowerCase();
        return pl === prel || pl.startsWith(prel + sep);
    }
    return p === pre || p.startsWith(pre + sep);
}
function pathEquals(path1, path2) {
    if (isWindows) {
        return path1.toLowerCase() === path2.toLowerCase();
    }
    return path1 === path2;
}

// ============================================================================
// File Watcher (for auto-refresh)
// ============================================================================
let activeWatcher = null;
let watchedPath = null;
let watchDebounceTimer = null;

function startWatching(folderPath) {
    // Stop existing watcher
    stopWatching();

    if (!existsSync(folderPath)) return;

    watchedPath = folderPath;

    try {
        activeWatcher = watch(folderPath, { persistent: false }, (eventType, filename) => {
            // Debounce: wait 300ms after last change before broadcasting
            if (watchDebounceTimer) clearTimeout(watchDebounceTimer);

            watchDebounceTimer = setTimeout(() => {
                broadcast('file_changed', {
                    type: eventType,
                    filename: filename,
                    folder: folderPath,
                    timestamp: new Date().toISOString()
                });
            }, 300);
        });
    } catch (e) {
        console.log(`⚠️ Watch error: ${e.message}`);
    }
}

function stopWatching() {
    if (activeWatcher) {
        activeWatcher.close();
        activeWatcher = null;
        watchedPath = null;
    }
    if (watchDebounceTimer) {
        clearTimeout(watchDebounceTimer);
        watchDebounceTimer = null;
    }
}

// ============================================================================
// Storage
// ============================================================================
let messages = [];
let inbox = [];

function loadMessages() {
    try {
        if (existsSync(MESSAGES_FILE)) {
            messages = JSON.parse(readFileSync(MESSAGES_FILE, 'utf-8'));
        }
    } catch (e) {
        messages = [];
    }
}

function saveMessages() {
    try {
        if (messages.length > 500) messages = messages.slice(-500);
        writeFileSync(MESSAGES_FILE, JSON.stringify(messages, null, 2));
    } catch (e) { }
}

loadMessages();

// Load persistent config
Config.loadConfig();
const serverStartTime = Date.now();

// Set workspace targeting from config
const targetWorkspace = Config.getConfig('server.targetWorkspace');
if (targetWorkspace) {
    CDP.setPreferredWorkspace(targetWorkspace);
}

// ============================================================================
// WebSocket Clients
// ============================================================================
const clients = new Set();

function broadcast(event, data) {
    const message = JSON.stringify({ event, data, ts: new Date().toISOString() });
    clients.forEach(client => {
        if (client.readyState === WebSocket.OPEN) {
            client.send(message);
        }
    });
}

// Push agent-status transitions (input needed / completed / error) to mobile
// clients so the app can raise a local notification, even when backgrounded.
ChatStream.setNotifyCallback((evt) => broadcast('agent_event', evt));

// ============================================================================
// HTTP Server
// ============================================================================
const app = express();
const httpServer = createServer(app);
const wss = new WebSocketServer({ server: httpServer, perMessageDeflate: false });

app.use(express.json({ limit: '50mb' }));

// ============================================================================
// Frontend Concatenation — Split source files → single HTML response
// ============================================================================
const CSS_ORDER = [
    'variables.css', 'themes.css', 'layout.css', 'components.css',
    'chat.css', 'files.css', 'settings.css', 'assist.css'
];
const JS_ORDER = [
    'api.js', 'websocket.js', 'navigation.js', 'chat.js',
    'settings.js', 'theme.js', 'chat-live.js', 'files.js',
    'icons.js', 'assist.js', 'task-queue.js', 'app.js'
];

let cachedInlinedHtml = null;

function buildInlinedHtml() {
    const publicDir = join(PROJECT_ROOT, 'public');
    const skeleton = readFileSync(join(publicDir, 'index.html'), 'utf-8');

    // Concatenate CSS
    let css = '';
    for (const file of CSS_ORDER) {
        const path = join(publicDir, 'css', file);
        if (existsSync(path)) {
            css += `/* === ${file} === */\n` + readFileSync(path, 'utf-8') + '\n\n';
        } else {
            console.warn(`⚠️ CSS file not found: css/${file}`);
        }
    }

    // Concatenate JS
    let js = '';
    for (const file of JS_ORDER) {
        const path = join(publicDir, 'js', file);
        if (existsSync(path)) {
            js += `// === ${file} ===\n` + readFileSync(path, 'utf-8') + '\n\n';
        } else {
            console.warn(`⚠️ JS file not found: js/${file}`);
        }
    }

    // Replace placeholders
    let html = skeleton
        .replace(/^\s*<!-- CSS -->\s*$/m, `    <style>\n${css}    </style>`)
        .replace(/^\s*<!-- JS -->\s*$/m, `    <script>\n${js}    </script>`);

    cachedInlinedHtml = html;
    console.log(`📄 Built inlined HTML: ${CSS_ORDER.length} CSS + ${JS_ORDER.length} JS files → ${Math.round(html.length / 1024)}KB`);
    return html;
}

// Build on startup
buildInlinedHtml();

// Serve the inlined HTML for the root page
app.get('/', (req, res) => {
    if (!cachedInlinedHtml) buildInlinedHtml();
    res.type('html').send(cachedInlinedHtml);
});

// Dev endpoint: rebuild cached HTML (useful after editing CSS/JS files)
app.post('/api/admin/rebuild-html', localhostOnly, (req, res) => {
    buildInlinedHtml();
    res.json({ success: true, size: cachedInlinedHtml.length });
});

// Static files (CSS/JS source files, images, manifest, etc.)
// Disable caching for HTML/CSS/JS so the mobile WebView always loads the latest
// UI (WebViews cache aggressively — stale chat.css/minimal.html caused "not
// updating" symptoms). Other assets keep default caching.
app.use(express.static(join(PROJECT_ROOT, 'public'), {
    setHeaders: (res, path) => {
        if (/\.(html|css|js)$/i.test(path)) {
            res.set('Cache-Control', 'no-cache, no-store, must-revalidate');
        }
    },
}));

// CORS
app.use((req, res, next) => {
    res.header('Access-Control-Allow-Origin', '*');
    res.header('Access-Control-Allow-Headers', 'Content-Type, Authorization');
    res.header('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    if (req.method === 'OPTIONS') return res.sendStatus(204);
    next();
});

// ============================================================================
// Login Rate Limiting — per-IP cooldown
// ============================================================================
const LOGIN_MAX_ATTEMPTS = 5;
const LOGIN_LOCKOUT_MS = 15 * 60 * 1000; // 15 minutes
const loginAttempts = new Map();

function checkLoginRateLimit(ip) {
    const entry = loginAttempts.get(ip);
    if (!entry) return { allowed: true };
    if (Date.now() - entry.firstAttempt > LOGIN_LOCKOUT_MS) {
        loginAttempts.delete(ip);
        return { allowed: true };
    }
    if (entry.count >= LOGIN_MAX_ATTEMPTS) {
        const remainingSec = Math.ceil((LOGIN_LOCKOUT_MS - (Date.now() - entry.firstAttempt)) / 1000);
        return { allowed: false, remainingSec };
    }
    return { allowed: true };
}

function recordFailedLogin(ip) {
    const entry = loginAttempts.get(ip);
    if (!entry || Date.now() - entry.firstAttempt > LOGIN_LOCKOUT_MS) {
        loginAttempts.set(ip, { count: 1, firstAttempt: Date.now() });
    } else {
        entry.count++;
    }
}

function clearLoginAttempts(ip) {
    loginAttempts.delete(ip);
}

// Clean up stale rate-limit entries every 5 minutes
setInterval(() => {
    const now = Date.now();
    for (const [ip, entry] of loginAttempts) {
        if (now - entry.firstAttempt > LOGIN_LOCKOUT_MS * 2) {
            loginAttempts.delete(ip);
        }
    }
}, 300000);

// ============================================================================
// Auth Endpoints (before auth middleware)
// ============================================================================

// Check if auth is enabled
app.get('/api/auth/status', (req, res) => {
    res.json({ authEnabled });
});

// Login with PIN
app.post('/api/auth/login', (req, res) => {
    if (!authEnabled) {
        return res.json({ success: true, token: 'no-auth-required' });
    }

    const ip = req.ip || req.connection?.remoteAddress || 'unknown';
    const rateCheck = checkLoginRateLimit(ip);
    if (!rateCheck.allowed) {
        emitEvent('warning', `Login rate limited: ${ip}`);
        return res.status(429).json({
            error: `Too many failed attempts. Try again in ${Math.ceil(rateCheck.remainingSec / 60)} minute(s).`,
            retryAfter: rateCheck.remainingSec
        });
    }

    const { pin } = req.body;
    if (!pin) {
        return res.status(400).json({ error: 'PIN required' });
    }

    if (hashPin(pin) === authPinHash) {
        clearLoginAttempts(ip);
        const token = generateSessionToken();
        validSessions.add(token);
        console.log('🔓 New session authenticated');
        res.json({ success: true, token });
    } else {
        recordFailedLogin(ip);
        const entry = loginAttempts.get(ip);
        const remaining = LOGIN_MAX_ATTEMPTS - (entry?.count || 0);
        emitEvent('warning', `Failed login attempt from ${ip} (${remaining} attempts left)`);
        res.status(401).json({ error: 'Invalid PIN', attemptsRemaining: remaining });
    }
});

// Logout
app.post('/api/auth/logout', (req, res) => {
    const token = req.headers.authorization?.replace('Bearer ', '');
    if (token) {
        validSessions.delete(token);
    }
    res.json({ success: true });
});

// ============================================================================
// Admin Panel (localhost-only)
// ============================================================================
function localhostOnly(req, res, next) {
    const ip = req.ip || req.connection?.remoteAddress || '';
    const isLocal = ip === '127.0.0.1' || ip === '::1' || ip === '::ffff:127.0.0.1';
    if (isLocal) return next();
    res.status(403).json({ error: 'Admin access is localhost only' });
}

// Serve admin page
app.get('/admin', localhostOnly, (req, res) => {
    res.sendFile(join(PROJECT_ROOT, 'public', 'admin.html'));
});

// ============================================================================
// Setup wizard & Quick QR Connect page (localhost only)
// ============================================================================
function detectNetworkAddresses() {
    const nets = networkInterfaces();
    let tailscaleIP = null;
    const lanCandidates = [];
    const skipAdapterRe = /(vethernet|wsl|docker|hyper-v|vmware|virtualbox|loopback|tailscale|clash|mihomo|sing-box|ziyoumao|tun|tap|utun|wg)/i;
    const preferAdapterRe = /(wi-fi|wifi|wlan|以太网|ethernet|eth\d|en\d)/i;

    for (const [name, entries] of Object.entries(nets)) {
        for (const net of entries || []) {
            if (net.family !== 'IPv4' || net.internal) continue;
            const ip = net.address;
            const isTs = name.toLowerCase().includes('tailscale') || /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(ip);
            if (isTs) {
                if (!tailscaleIP) tailscaleIP = ip;
                continue;
            }
            // Skip fake-ip / benchmark / link-local ranges (e.g. 198.18.x.x proxy TUN)
            if (ip.startsWith('198.18.') || ip.startsWith('169.254.')) continue;
            const isPrivate = ip.startsWith('192.168.') || ip.startsWith('10.') || /^172\.(1[6-9]|2\d|3[01])\./.test(ip);
            if (!isPrivate) continue;
            if (skipAdapterRe.test(name)) continue;

            let score = 0;
            if (preferAdapterRe.test(name)) score += 100;
            if (ip.startsWith('192.168.')) score += 40;
            else if (ip.startsWith('10.')) score += 20;
            else score += 10;
            if (!ip.endsWith('.1')) score += 15;
            const mac = (net.mac && net.mac !== '00:00:00:00:00:00') ? net.mac.toUpperCase() : null;
            lanCandidates.push({ ip, name, score, mac });
        }
    }
    lanCandidates.sort((a, b) => b.score - a.score);
    const lanIP = lanCandidates[0]?.ip || null;
    const mac = lanCandidates.find(c => c.mac)?.mac || null;
    const allLanIPs = [...new Set(lanCandidates.map(c => c.ip))];
    return { lanIP, tailscaleIP, allLanIPs, mac };
}

function buildConnectPayload(mode = 'auto') {
    const { lanIP, tailscaleIP, allLanIPs } = detectNetworkAddresses();
    const code = Pairing.getCode() || '';
    const primaryHost = mode === 'lan'
        ? (lanIP || tailscaleIP || '')
        : mode === 'tailscale'
            ? (tailscaleIP || lanIP || '')
            : (tailscaleIP || lanIP || '');
    // Compact URI (~55-65 chars -> QR Version 3 29x29 modules = chunky & instant scan!)
    const params = new URLSearchParams();
    if (mode !== 'lan' && tailscaleIP) params.set('t', tailscaleIP);
    if (mode !== 'tailscale' && lanIP) params.set('l', lanIP);
    if (!params.has('t') && !params.has('l') && primaryHost) params.set('h', primaryHost);
    if (HTTP_PORT !== 5000) params.set('p', String(HTTP_PORT));
    if (code) params.set('k', code);
    return {
        uri: `antigravity://c?${params.toString()}`,
        host: primaryHost,
        lanIP,
        tailscaleIP,
        allLanIPs,
        port: HTTP_PORT,
        code,
    };
}

/**
 * Render a 100% geometrically square BLACK-ON-BRIGHT-WHITE QR code for terminals.
 *
 * Why pure ASCII double-spaces ("  ") instead of Unicode half-blocks (`█▀▄`)?
 * On Chinese Windows CMD (zh-CN / NSimSun), `█`/`▀`/`▄` have Ambiguous East Asian
 * Width = 2 columns while ASCII space `' '` = 1 column, completely scrambling every
 * row of a half-block QR so no camera can scan it. Using ONLY `"  "` with ANSI
 * background colors (\x1b[40m black / \x1b[107m bright white) guarantees exact
 * square modules on every terminal and font.
 */
function renderTerminalQr(text) {
    const qr = QRCode.create(text, { errorCorrectionLevel: 'L' });
    const size = qr.modules.size;
    const data = qr.modules.data;
    const border = 2;
    const total = size + border * 2;
    const isDark = (x, y) => {
        const mx = x - border;
        const my = y - border;
        if (mx < 0 || my < 0 || mx >= size || my >= size) return false;
        return Boolean(data[my * size + mx]);
    };

    const BLACK = '\x1b[40m  ';
    const WHITE = '\x1b[107m  ';
    const RESET = '\x1b[0m';
    const lines = [];
    for (let y = 0; y < total; y++) {
        let row = '  ';
        for (let x = 0; x < total; x++) {
            row += isDark(x, y) ? BLACK : WHITE;
        }
        row += RESET;
        lines.push(row);
    }
    return lines.join('\n');
}

// UDP LAN Auto-Discovery Responder (port 5001): lets phones find this PC on Wi-Fi in <100ms
let discoverySocket = null;
function startLanDiscoveryResponder() {
    if (discoverySocket) return;
    try {
        const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
        sock.on('error', (err) => {
            console.log(`[LAN Discovery] UDP 5001 unavailable: ${err.message}`);
            try { sock.close(); } catch { }
            discoverySocket = null;
        });
        sock.on('message', (msg, rinfo) => {
            if (!msg.toString('utf8').startsWith('ANTIGRAVITY_DISCOVER')) return;
            const info = buildConnectPayload('auto');
            const reply = Buffer.from(JSON.stringify({
                type: 'ANTIGRAVITY_HOST',
                hostname: hostname(),
                lanIP: info.lanIP,
                tailscaleIP: info.tailscaleIP,
                port: info.port,
                code: info.code,
                uri: info.uri,
            }));
            sock.send(reply, 0, reply.length, rinfo.port, rinfo.address);
        });
        sock.bind(5001, '0.0.0.0', () => {
            try { sock.setBroadcast(true); } catch { }
        });
        discoverySocket = sock;
    } catch { /* non-fatal */ }
}

app.get('/api/connect-info', localhostOnly, async (req, res) => {
    try {
        const mode = ['auto', 'tailscale', 'lan'].includes(req.query.mode) ? req.query.mode : 'auto';
        const info = buildConnectPayload(mode);
        const qrDataUrl = await QRCode.toDataURL(info.uri, {
            width: 320,
            margin: 2,
            color: { dark: '#111827', light: '#ffffff' }
        });
        res.json({ ...info, mode, qrDataUrl });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

app.get('/connect', localhostOnly, async (req, res) => {
    try {
        const info = buildConnectPayload('auto');
        const qrDataUrl = await QRCode.toDataURL(info.uri, {
            width: 320,
            margin: 2,
            color: { dark: '#111827', light: '#ffffff' }
        });
        res.setHeader('Content-Type', 'text/html; charset=utf-8');
        res.send(`<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>Antigravity Mobile 扫码连接</title>
<style>
  body { margin: 0; font-family: system-ui, -apple-system, "Segoe UI", sans-serif; background: #0f172a; color: #f8fafc; display: flex; min-height: 100vh; align-items: center; justify-content: center; padding: 24px; box-sizing: border-box; }
  .card { background: #1e293b; border: 1px solid #334155; border-radius: 20px; padding: 28px 32px; max-width: 440px; width: 100%; box-shadow: 0 20px 50px rgba(0,0,0,.45); text-align: center; }
  h1 { margin: 0 0 8px; font-size: 22px; }
  .sub { color: #94a3b8; font-size: 14px; margin: 0 0 18px; }
  .tabs { display: flex; gap: 6px; justify-content: center; margin-bottom: 16px; }
  .tab { border: 1px solid #475569; background: #0f172a; color: #cbd5e1; border-radius: 999px; padding: 6px 14px; font-size: 13px; cursor: pointer; }
  .tab.active { background: #3b82f6; border-color: #3b82f6; color: #fff; font-weight: 600; }
  .qr-box { background: #fff; border-radius: 16px; padding: 14px; display: inline-block; margin-bottom: 18px; }
  .qr-box img { display: block; width: 260px; height: 260px; }
  .rows { text-align: left; background: #0f172a; border-radius: 12px; padding: 12px 16px; font-size: 14px; }
  .row { display: flex; justify-content: space-between; align-items: center; padding: 6px 0; border-bottom: 1px solid #1e293b; }
  .row:last-child { border-bottom: none; }
  .k { color: #94a3b8; }
  .v { font-family: ui-monospace, Consolas, monospace; font-weight: 600; color: #38bdf8; }
  .code { color: #4ade80; font-size: 16px; letter-spacing: 2px; }
</style>
</head>
<body>
  <div class="card">
    <h1>📱 扫码一键连接手机端</h1>
    <p class="sub">打开手机端「Antigravity Mobile」→ 点击「扫码连接」直接扫描</p>
    <div class="tabs">
      <button class="tab active" onclick="setMode('auto', this)">双通道自动（推荐）</button>
      <button class="tab" onclick="setMode('tailscale', this)">仅 Tailscale</button>
      <button class="tab" onclick="setMode('lan', this)">仅局域网</button>
    </div>
    <div class="qr-box"><img id="qr" src="${qrDataUrl}" alt="连接二维码" /></div>
    <div class="rows">
      <div class="row"><span class="k">🌐 Tailscale IP</span><span class="v" id="ts">${info.tailscaleIP || '未检测到'}</span></div>
      <div class="row"><span class="k">🏠 本地局域网 IP</span><span class="v" id="lan">${info.lanIP || '未检测到'}</span></div>
      <div class="row"><span class="k">🔌 端口</span><span class="v">${info.port}</span></div>
      <div class="row"><span class="k">🔑 6 位配对码</span><span class="v code">${info.code || '免配对'}</span></div>
    </div>
    <button id="copyBtn" class="tab active" style="margin-top:16px;width:100%;padding:10px;" onclick="copyUri()">📋 复制配对链接（发到手机直接粘贴连接）</button>
  </div>
  <script>
    let currentUri = ${JSON.stringify(info.uri)};
    async function setMode(mode, btn) {
      document.querySelectorAll('.tabs .tab').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      const r = await fetch('/api/connect-info?mode=' + mode);
      const d = await r.json();
      if (d.qrDataUrl) document.getElementById('qr').src = d.qrDataUrl;
      if (d.uri) currentUri = d.uri;
    }
    async function copyUri() {
      try {
        await navigator.clipboard.writeText(currentUri);
        const btn = document.getElementById('copyBtn');
        btn.textContent = '✅ 已复制！到手机端点「粘贴配对链接」即可连接';
        setTimeout(() => { btn.textContent = '📋 复制配对链接（发到手机直接粘贴连接）'; }, 2500);
      } catch { prompt('请复制此配对链接：', currentUri); }
    }
  </script>
</body>
</html>`);
    } catch (e) {
        res.status(500).send(e.message);
    }
});

app.get('/setup', localhostOnly, (req, res) => {
    res.sendFile(join(PROJECT_ROOT, 'public', 'setup.html'));
});

// Everything the wizard needs to show live progress in one call.
app.get('/api/setup/status', localhostOnly, async (req, res) => {
    // CDP reachable? (Antigravity running with --remote-debugging-port)
    const cdpPort = Config.getConfig('devices')?.find(d => d.active)?.cdpPort || 9333;
    let cdpActive = false;
    try {
        const ctrl = new AbortController();
        const t = setTimeout(() => ctrl.abort(), 1500);
        const r = await fetch(`http://127.0.0.1:${cdpPort}/json/version`, { signal: ctrl.signal });
        clearTimeout(t);
        cdpActive = r.ok;
    } catch (e) { }

    // Network: LAN + Tailscale (100.64.0.0/10 CGNAT range or adapter name)
    let lanIP = null, tailscaleIP = null;
    const nets = networkInterfaces();
    for (const [name, entries] of Object.entries(nets)) {
        for (const net of entries || []) {
            if (net.family !== 'IPv4' || net.internal) continue;
            const isTs = name.toLowerCase().includes('tailscale') || /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(net.address);
            if (isTs && !tailscaleIP) tailscaleIP = net.address;
            else if (net.address.startsWith('192.168.') && !net.address.endsWith('.1') && !lanIP) lanIP = net.address;
        }
    }

    const helperExe = findHelperExe();

    res.json({
        platform: process.platform,
        port: Config.getConfig('server.port') || 5000,
        antigravity: { app: findAntigravityExe('app'), ide: findAntigravityExe('ide') },
        cdp: { port: cdpPort, active: cdpActive },
        helper: {
            exeExists: !!helperExe, exePath: helperExe,
            connected: HelperBridge.isConnected(), elevated: HelperBridge.isElevated(), geometry: HelperBridge.getGeometry(),
            cargoAvailable: await hasCargo(),
            build: helperBuild,
        },
        network: { lanIP, tailscaleIP },
        pairingCode: Pairing.getCode(),
        pairedDevices: Pairing.listDevices().length,
    });
});

// The helper exe, wherever a build left it (new name preferred, legacy accepted).
function findHelperExe() {
    const dir = join(PROJECT_ROOT, 'rust-helper', 'target', 'release');
    const names = process.platform === 'win32'
        ? ['desktop-helper.exe', 'rustdesk-helper.exe']
        : ['desktop-helper', 'rustdesk-helper'];
    for (const n of names) {
        const p = join(dir, n);
        if (existsSync(p)) return p;
    }
    return null;
}

let cargoChecked = null;
async function hasCargo() {
    if (cargoChecked !== null) return cargoChecked;
    cargoChecked = await new Promise(r => {
        const c = spawn(process.platform === 'win32' ? 'cargo.exe' : 'cargo', ['--version'], { shell: true, stdio: 'ignore' });
        c.on('error', () => r(false));
        c.on('exit', code => r(code === 0));
    });
    return cargoChecked;
}

// Set the Antigravity executable path by hand when auto-detection fails.
// Persisted in config; findAntigravityExe honours it before the defaults.
app.post('/api/setup/antigravity-path', localhostOnly, (req, res) => {
    const p = String(req.body?.path || '').trim().replace(/^"|"$/g, '');
    if (!p || !existsSync(p) || !statSync(p).isFile()) {
        return res.status(400).json({ success: false, error: 'No file at that path. Paste the full path to Antigravity.exe.' });
    }
    Config.updateConfig('antigravityPath', p);
    res.json({ success: true, path: p });
});

// Launch Antigravity with the CDP flag (no folder — restores last session).
app.post('/api/setup/launch-antigravity', localhostOnly, (req, res) => {
    const exe = findAntigravityExe('app') || findAntigravityExe('ide');
    if (!exe) return res.status(404).json({ success: false, error: 'Antigravity not found — set the path above first.' });
    const cdpPort = Config.getConfig('devices')?.find(d => d.active)?.cdpPort || 9333;
    try {
        spawn(exe, [`--remote-debugging-port=${cdpPort}`], { detached: true, stdio: 'ignore' }).unref();
        res.json({ success: true, port: cdpPort });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// Build the desktop helper (cargo build --release), streaming progress into
// an in-memory log the wizard polls via /api/setup/status.
let helperBuild = { running: false, ok: null, log: [] };
app.post('/api/setup/helper/build', localhostOnly, async (req, res) => {
    if (helperBuild.running) return res.json({ success: true, alreadyRunning: true });
    if (!(await hasCargo())) {
        return res.status(400).json({ success: false, error: 'cargo_missing' });
    }
    helperBuild = { running: true, ok: null, log: ['$ cargo build --release'] };
    const child = spawn('cargo', ['build', '--release'], {
        cwd: join(PROJECT_ROOT, 'rust-helper'), shell: true,
    });
    const push = (chunk) => {
        for (const line of chunk.toString().split(/\r?\n/)) {
            if (!line.trim()) continue;
            helperBuild.log.push(line);
            if (helperBuild.log.length > 40) helperBuild.log.shift();
        }
    };
    child.stdout.on('data', push);
    child.stderr.on('data', push);
    child.on('exit', code => {
        helperBuild.running = false;
        helperBuild.ok = code === 0;
        helperBuild.log.push(code === 0 ? '✓ build finished' : `✗ build failed (exit ${code})`);
        emitEvent(code === 0 ? 'success' : 'error', `Helper build ${code === 0 ? 'succeeded' : 'failed'}`);
    });
    child.on('error', e => {
        helperBuild.running = false;
        helperBuild.ok = false;
        helperBuild.log.push(`✗ ${e.message}`);
    });
    res.json({ success: true });
});

// Start the built helper. It supervises the bridge, so it becomes the
// top-level process; the bridge just waits for its WebSocket to appear.
app.post('/api/setup/helper/start', localhostOnly, (req, res) => {
    const exe = findHelperExe();
    if (!exe) return res.status(404).json({ success: false, error: 'Helper not built yet.' });
    if (HelperBridge.isConnected()) return res.json({ success: true, alreadyConnected: true });
    try {
        spawn(exe, [], { detached: true, stdio: 'ignore', cwd: PROJECT_ROOT }).unref();
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// Get config
app.get('/api/admin/config', localhostOnly, (req, res) => {
    const cfg = Config.getConfig();
    const masked = JSON.parse(JSON.stringify(cfg));
    if (masked.telegram?.botToken && masked.telegram.botToken.length > 6) {
        masked.telegram.botToken = '***' + masked.telegram.botToken.slice(-6);
    }
    res.json({ config: masked });
});

// Save config
app.post('/api/admin/config', localhostOnly, async (req, res) => {
    try {
        const updates = req.body;
        if (updates.server && 'pin' in updates.server) {
            const pin = updates.server.pin;
            if (pin && pin.length >= 4 && pin.length <= 6 && /^\d+$/.test(pin)) {
                authEnabled = true;
                authPinHash = hashPin(pin);
                updates.server.pin = hashPin(pin);
            } else if (!pin || pin.trim() === '') {
                // Empty PIN = disable auth
                authEnabled = false;
                authPinHash = null;
                delete updates.server.pin;
                console.log('🔓 PIN authentication disabled');
            } else {
                delete updates.server.pin;
            }
        }
        if (updates.telegram?.botToken?.startsWith('***')) {
            updates.telegram.botToken = Config.getConfig('telegram.botToken');
        }
        Config.mergeConfig(updates);
        emitEvent('config', 'Settings saved');
        const tgConfig = Config.getConfig('telegram');
        if (tgConfig.enabled && tgConfig.botToken) {
            await TelegramBot.initBot(tgConfig);
        } else {
            await TelegramBot.stopBot();
        }
        res.json({ success: true });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Test telegram
app.post('/api/admin/telegram/test', localhostOnly, async (req, res) => {
    try {
        const { chatId } = req.body;
        if (!TelegramBot.isRunning()) {
            const tgConfig = Config.getConfig('telegram');
            if (tgConfig.botToken) await TelegramBot.initBot(tgConfig);
            if (!TelegramBot.isRunning()) {
                return res.json({ success: false, error: 'Bot not running. Save a valid token first.' });
            }
        }
        const result = await TelegramBot.sendTestMessage(chatId);
        res.json(result);
    } catch (e) {
        res.json({ success: false, error: e.message });
    }
});

// Server status
app.get('/api/admin/status', localhostOnly, async (req, res) => {
    let cdpConnected = false;
    try { cdpConnected = (await CDP.isAvailable()).available; } catch (e) { }
    const uptimeMs = Date.now() - serverStartTime;
    const hours = Math.floor(uptimeMs / 3600000);
    const mins = Math.floor((uptimeMs % 3600000) / 60000);
    const tunnelStatus = Tunnel.getTunnelStatus();

    // Find best LAN IP for mobile access
    const nets = networkInterfaces();
    const ipEntries = [];
    for (const name of Object.keys(nets)) {
        for (const net of nets[name]) {
            if (net.family === 'IPv4' && !net.internal) {
                ipEntries.push({ address: net.address, name: name.toLowerCase() });
            }
        }
    }
    const realPatterns = ['wi-fi', 'wifi', 'wlan', 'ethernet', 'eth', 'en0', 'en1'];
    const candidates = ipEntries.filter(e => e.address.startsWith('192.168.') && !e.address.endsWith('.1'));
    let lanIP = null;
    for (const p of realPatterns) {
        const m = candidates.find(e => e.name.includes(p));
        if (m) { lanIP = m.address; break; }
    }
    if (!lanIP) lanIP = candidates[0]?.address || ipEntries.find(e => e.address.startsWith('192.168.'))?.address || ipEntries[0]?.address;

    res.json({
        cdpConnected,
        telegramActive: TelegramBot.isRunning(),
        tunnelActive: tunnelStatus.running,
        tunnelUrl: tunnelStatus.url,
        uptime: `${hours}h ${mins}m`,
        port: Config.getConfig('server.port') || HTTP_PORT,
        activeClients: clients.size,
        authEnabled,
        activeDevice: CDP.getActiveDevice(),
        lanIP
    });
});

// ============================================================================
// Device Management Endpoints
// ============================================================================

// List devices
app.get('/api/admin/devices', localhostOnly, (req, res) => {
    res.json({ devices: Config.getConfig('devices') || [] });
});

// Add/update device
app.post('/api/admin/devices', localhostOnly, (req, res) => {
    const { name, cdpPort, active } = req.body;
    if (!name || !cdpPort) return res.status(400).json({ error: 'name and cdpPort required' });

    const devices = Config.getConfig('devices') || [];
    const existing = devices.find(d => d.cdpPort === parseInt(cdpPort));

    if (existing) {
        existing.name = name;
        if (active) {
            devices.forEach(d => d.active = false);
            existing.active = true;
            CDP.setActiveDevice(existing.cdpPort);
        }
    } else {
        if (active) devices.forEach(d => d.active = false);
        devices.push({ name, cdpPort: parseInt(cdpPort), active: !!active });
        if (active) CDP.setActiveDevice(parseInt(cdpPort));
    }

    Config.updateConfig('devices', devices);
    res.json({ success: true, devices });
});

// Switch active device
app.post('/api/admin/devices/switch', localhostOnly, (req, res) => {
    const { cdpPort } = req.body;
    const devices = Config.getConfig('devices') || [];
    const target = devices.find(d => d.cdpPort === parseInt(cdpPort));
    if (!target) return res.status(404).json({ error: 'Device not found' });

    devices.forEach(d => d.active = false);
    target.active = true;
    CDP.setActiveDevice(target.cdpPort);
    Config.updateConfig('devices', devices);
    emitEvent('device', `Switched to ${target.name} (port ${target.cdpPort})`);
    res.json({ success: true, active: target });
});

// Delete device
app.delete('/api/admin/devices/:port', localhostOnly, (req, res) => {
    const port = parseInt(req.params.port);
    let devices = Config.getConfig('devices') || [];
    const wasActive = devices.find(d => d.cdpPort === port)?.active;
    devices = devices.filter(d => d.cdpPort !== port);

    if (devices.length === 0) {
        devices = [{ name: 'Default', cdpPort: 9333, active: true }];
        CDP.setActiveDevice(9333);
    } else if (wasActive) {
        devices[0].active = true;
        CDP.setActiveDevice(devices[0].cdpPort);
    }

    Config.updateConfig('devices', devices);
    res.json({ success: true, devices });
});

// ============================================================================
// Quick Commands Endpoints
// ============================================================================

// List commands
app.get('/api/admin/commands', (req, res) => {
    res.json({ commands: Config.getConfig('quickCommands') || [] });
});

// Save commands (replace all)
app.post('/api/admin/commands', localhostOnly, (req, res) => {
    const { commands } = req.body;
    if (!Array.isArray(commands)) return res.status(400).json({ error: 'commands array required' });
    Config.updateConfig('quickCommands', commands);
    res.json({ success: true, commands });
});

// Execute a quick command (inject prompt into agent via CDP)
app.post('/api/commands/execute', async (req, res) => {
    const { prompt } = req.body;
    if (!prompt) return res.status(400).json({ error: 'prompt required' });
    try {
        const result = await CDP.injectAndSubmit(prompt);
        emitEvent('command', `Executed: ${prompt.slice(0, 50)}`);
        trackMetric('commands');
        res.json({ success: true, ...result });
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Activity feed events
app.get('/api/admin/events', localhostOnly, (req, res) => {
    res.json({ events: activityEvents.slice().reverse() });
});

// Session logs - list
app.get('/api/admin/logs', localhostOnly, (req, res) => {
    try {
        const files = readdirSync(LOGS_DIR).filter(f => f.endsWith('.jsonl')).sort().reverse();
        const sessions = files.map(f => {
            const stats = statSync(join(LOGS_DIR, f));
            const content = readFileSync(join(LOGS_DIR, f), 'utf-8').trim();
            const lines = content ? content.split('\n').length : 0;
            return { filename: f, size: stats.size, events: lines, date: f.replace('session-', '').replace('.jsonl', '') };
        });
        res.json({ sessions });
    } catch (e) { res.json({ sessions: [] }); }
});

// Session logs - view
app.get('/api/admin/logs/:filename', localhostOnly, (req, res) => {
    const file = join(LOGS_DIR, req.params.filename);
    if (!existsSync(file)) return res.status(404).json({ error: 'Not found' });
    try {
        const content = readFileSync(file, 'utf-8').trim();
        const events = content ? content.split('\n').map(line => JSON.parse(line)) : [];
        res.json({ events: events.reverse() });
    } catch (e) { res.status(500).json({ error: e.message }); }
});

// Session logs - download
app.get('/api/admin/logs/:filename/download', localhostOnly, (req, res) => {
    const file = join(LOGS_DIR, req.params.filename);
    if (!existsSync(file)) return res.status(404).json({ error: 'Not found' });
    res.download(file);
});

// Session logs - clear all
app.delete('/api/admin/logs', localhostOnly, (req, res) => {
    try {
        const files = readdirSync(LOGS_DIR).filter(f => f.endsWith('.jsonl'));
        files.forEach(f => unlinkSync(join(LOGS_DIR, f)));
        activityEvents.length = 0;
        emitEvent('info', 'Session logs cleared');
        res.json({ success: true, deleted: files.length });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Session logs - pause/resume
app.get('/api/admin/logs/pause', localhostOnly, (req, res) => {
    res.json({ paused: loggingPaused });
});

app.post('/api/admin/logs/pause', localhostOnly, (req, res) => {
    loggingPaused = !loggingPaused;
    res.json({ paused: loggingPaused });
});

// Usage analytics
app.get('/api/admin/analytics', localhostOnly, (req, res) => {
    const uptimeMs = Date.now() - (analytics.uptimeStart || Date.now());
    const days = Math.floor(uptimeMs / 86400000);
    const hours = Math.floor((uptimeMs % 86400000) / 3600000);
    const mins = Math.floor((uptimeMs % 3600000) / 60000);
    let totalUptime = '';
    if (days > 0) totalUptime = `${days}d ${hours}h`;
    else if (hours > 0) totalUptime = `${hours}h ${mins}m`;
    else totalUptime = `${mins}m`;
    res.json({
        totals: { screenshots: analytics.screenshots || 0, errors: analytics.errors || 0, commands: analytics.commands || 0 },
        totalUptime,
        firstStarted: new Date(analytics.uptimeStart).toISOString(),
        dailyStats: analytics.dailyStats || {}
    });
});

// ============================================================================


// ============================================================================
// Screenshot Gallery Endpoints
// ============================================================================

// List screenshots
app.get('/api/admin/screenshots', localhostOnly, (req, res) => {
    try {
        const files = readdirSync(SCREENSHOTS_DIR).filter(f => f.endsWith('.jpg')).sort().reverse();
        const screenshots = files.slice(0, 100).map(f => {
            const stats = statSync(join(SCREENSHOTS_DIR, f));
            const ts = f.replace('screenshot-', '').replace('.jpg', '').replace(/-/g, (m, i) => i < 10 ? '-' : i === 10 ? 'T' : ':').slice(0, 19);
            return { filename: f, size: stats.size, timestamp: ts };
        });
        res.json({ screenshots });
    } catch (e) { res.json({ screenshots: [] }); }
});

// Serve a screenshot image
app.get('/api/admin/screenshots/:filename', localhostOnly, (req, res) => {
    const file = join(SCREENSHOTS_DIR, req.params.filename);
    if (!existsSync(file)) return res.status(404).json({ error: 'Not found' });
    res.set('Content-Type', 'image/jpeg');
    res.send(readFileSync(file));
});

// ----------------------------------------------------------------------------
// Mobile screenshot timeline (Tailscale-reachable, NOT localhost-only)
// Mirrors the admin routes above so the Android companion can show the saved
// scheduled-screenshot timeline. Security is provided by the Tailscale network.
// ----------------------------------------------------------------------------
app.get('/api/screenshots', (req, res) => {
    try {
        if (!existsSync(SCREENSHOTS_DIR)) return res.json({ screenshots: [] });
        const files = readdirSync(SCREENSHOTS_DIR).filter(f => f.endsWith('.jpg')).sort().reverse();
        const screenshots = files.slice(0, 100).map(f => {
            const stats = statSync(join(SCREENSHOTS_DIR, f));
            // Filename format: screenshot-YYYY-MM-DD-HH-MM-SS.jpg -> ISO-ish timestamp
            const ts = f.replace('screenshot-', '').replace('.jpg', '')
                .replace(/-/g, (m, i) => i < 10 ? '-' : i === 10 ? 'T' : ':').slice(0, 19);
            return { filename: f, size: stats.size, timestamp: ts, url: `/api/screenshots/${f}` };
        });
        res.json({ screenshots });
    } catch (e) { res.json({ screenshots: [], error: e.message }); }
});

// Serve a saved screenshot image to mobile (Tailscale-reachable)
app.get('/api/screenshots/:filename', (req, res) => {
    // Prevent path traversal: only allow the expected filename shape
    const name = req.params.filename;
    if (!/^screenshot-[\w-]+\.jpg$/.test(name)) {
        return res.status(400).json({ error: 'Invalid filename' });
    }
    const file = join(SCREENSHOTS_DIR, name);
    if (!existsSync(file)) return res.status(404).json({ error: 'Not found' });
    res.set('Content-Type', 'image/jpeg');
    res.set('Cache-Control', 'public, max-age=31536000, immutable');
    res.send(readFileSync(file));
});

// Toggle auto-accept commands
app.post('/api/admin/auto-accept/toggle', localhostOnly, (req, res) => {
    const current = Config.getConfig('autoAcceptCommands');
    Config.updateConfig('autoAcceptCommands', !current);
    emitEvent('config', `自动同意命令已${!current ? '开启' : '关闭'}`);
    res.json({ enabled: !current });
});

// Save mobile UI customization
app.post('/api/admin/mobile-ui', localhostOnly, (req, res) => {
    const { showQuickActions, navigationMode, refreshInterval, theme, showAssistTab } = req.body;
    const settings = { showQuickActions, navigationMode, refreshInterval, theme };
    if (showAssistTab !== undefined) settings.showAssistTab = showAssistTab;
    Config.updateConfig('mobileUI', settings);
    // Keep supervisor.showAssistTab in sync
    if (showAssistTab !== undefined) Config.updateConfig('supervisor.showAssistTab', showAssistTab);
    // Keep dashboard.theme in sync so both config paths agree
    if (theme) Config.updateConfig('dashboard.theme', theme);
    emitEvent('config', '移动端界面设置已保存');
    res.json({ success: true });
});

// Get mobile UI settings (accessible from mobile dashboard)
app.get('/api/admin/mobile-ui', (req, res) => {
    const mobileUI = Config.getConfig('mobileUI') || {};
    // Fallback: if mobileUI.theme is missing, use dashboard.theme
    if (!mobileUI.theme) {
        mobileUI.theme = Config.getConfig('dashboard.theme') || 'dark';
    }
    // Include supervisor assist tab state
    mobileUI.showAssistTab = Config.getConfig('supervisor.showAssistTab') || false;
    res.json(mobileUI);
});

// ============================================================================
// Supervisor API Endpoints
// ============================================================================

// Get supervisor status
app.get('/api/admin/supervisor', localhostOnly, async (req, res) => {
    const status = Supervisor.getStatus();
    const ollamaStatus = await OllamaClient.isAvailable();
    const config = Config.getConfig('supervisor') || {};
    res.json({ ...status, ollamaAvailable: ollamaStatus.available, ollamaModels: ollamaStatus.models || [], config });
});

// Save supervisor config
app.post('/api/admin/supervisor', localhostOnly, (req, res) => {
    const { endpoint, model, maxActionsPerMinute, projectContext, disableInjects, contextWindow } = req.body;
    const updates = {};
    if (endpoint !== undefined) updates.endpoint = endpoint;
    if (model !== undefined) updates.model = model;
    if (maxActionsPerMinute !== undefined) updates.maxActionsPerMinute = parseInt(maxActionsPerMinute) || 10;
    if (projectContext !== undefined) updates.projectContext = projectContext;
    if (disableInjects !== undefined) updates.disableInjects = !!disableInjects;
    if (contextWindow !== undefined) updates.contextWindow = parseInt(contextWindow) || 8192;
    const current = Config.getConfig('supervisor') || {};
    Config.updateConfig('supervisor', { ...current, ...updates });
    emitEvent('config', 'AI 监督者配置已保存');
    res.json({ success: true });
});

// Toggle supervisor on/off
app.post('/api/admin/supervisor/toggle', localhostOnly, async (req, res) => {
    const current = Config.getConfig('supervisor.enabled');
    Config.updateConfig('supervisor.enabled', !current);
    if (!current) {
        Supervisor.start();
    } else {
        Supervisor.stop();
    }
    emitEvent('config', `AI 监督者已${!current ? '开启' : '关闭'}`);
    res.json({ enabled: !current });
});

// Save project context
app.post('/api/admin/supervisor/context', localhostOnly, (req, res) => {
    const { context } = req.body;
    Config.updateConfig('supervisor.projectContext', context || '');
    emitEvent('config', '监督者项目背景已更新');
    res.json({ success: true });
});

// Get supervisor action log
app.get('/api/admin/supervisor/logs', localhostOnly, (req, res) => {
    const limit = parseInt(req.query.limit) || 50;
    res.json({ actions: Supervisor.getActionLog(limit) });
});

// Test Ollama connection
app.post('/api/admin/supervisor/test', localhostOnly, async (req, res) => {
    const { endpoint: testEndpoint } = req.body;
    if (testEndpoint) OllamaClient.setEndpoint(testEndpoint);
    const result = await OllamaClient.isAvailable();
    // Reset to configured endpoint
    const configEndpoint = Config.getConfig('supervisor.endpoint') || 'http://localhost:11434';
    OllamaClient.setEndpoint(configEndpoint);
    res.json(result);
});

// Clear supervisor history
app.post('/api/admin/supervisor/clear', localhostOnly, (req, res) => {
    Supervisor.clearHistory();
    res.json({ success: true });
});

// Supervisor chat — user talks to supervisor conversationally (Assist tab)
app.post('/api/supervisor/chat', async (req, res) => {
    const { message } = req.body || {};
    if (!message || !message.trim()) return res.json({ success: false, error: 'Empty message' });
    const result = await Supervisor.chatWithUser(message.trim());
    res.json(result);
});

// Get supervisor chat history for Assist tab
app.get('/api/supervisor/chat/history', (req, res) => {
    res.json({ messages: Supervisor.getUserChatHistory() });
});

// Streaming supervisor chat via Server-Sent Events
app.post('/api/supervisor/chat/stream', async (req, res) => {
    const { message } = req.body || {};
    if (!message || !message.trim()) {
        return res.json({ success: false, error: 'Empty message' });
    }

    // Set SSE headers
    res.writeHead(200, {
        'Content-Type': 'text/event-stream',
        'Cache-Control': 'no-cache',
        'Connection': 'keep-alive',
        'X-Accel-Buffering': 'no'
    });

    try {
        const result = await Supervisor.chatWithUserStream(message.trim(), (token) => {
            res.write(`data: ${JSON.stringify({ token })}\n\n`);
        });

        if (result.success) {
            // Process [READ:path] and [LIST:path] tags in the final response
            const processed = await Supervisor.processFileReads(result.response);
            const hasFileContent = processed !== result.response;

            res.write(`data: ${JSON.stringify({ done: true, response: result.response })}\n\n`);

            // If file content was resolved, send a follow-up with the processed text
            if (hasFileContent) {
                res.write(`data: ${JSON.stringify({ file_content: processed })}\n\n`);
            }
        } else {
            res.write(`data: ${JSON.stringify({ error: result.error })}\n\n`);
        }
    } catch (e) {
        res.write(`data: ${JSON.stringify({ error: e.message })}\n\n`);
    }
    res.end();
});

// ============================================================================
// Task Queue API (Feature 3)
// ============================================================================

app.get('/api/supervisor/queue', (req, res) => {
    res.json({ queue: Supervisor.getTaskQueue() });
});

app.post('/api/supervisor/queue', (req, res) => {
    const { instruction } = req.body || {};
    if (!instruction) return res.json({ success: false, error: 'Missing instruction' });
    res.json(Supervisor.addTask(instruction));
});

app.delete('/api/supervisor/queue/:index', (req, res) => {
    res.json(Supervisor.removeTask(parseInt(req.params.index)));
});

app.delete('/api/supervisor/queue', (req, res) => {
    res.json(Supervisor.clearTaskQueue());
});

// ============================================================================
// Supervisor Suggest Mode API (Feature 6)
// ============================================================================

// Get pending suggestions
app.get('/api/supervisor/suggestions', (req, res) => {
    res.json({ suggestions: Supervisor.getPendingSuggestions() });
});

// Approve a suggestion
app.post('/api/supervisor/suggestions/:id/approve', async (req, res) => {
    const id = parseInt(req.params.id);
    const result = await Supervisor.approveSuggestion(id);
    res.json(result);
});

// Dismiss a suggestion
app.post('/api/supervisor/suggestions/:id/dismiss', (req, res) => {
    const id = parseInt(req.params.id);
    const result = Supervisor.dismissSuggestion(id);
    res.json(result);
});

// ============================================================================
// File Awareness API (Feature 4)
// ============================================================================

app.post('/api/supervisor/file/read', (req, res) => {
    const { path } = req.body || {};
    if (!path) return res.json({ success: false, error: 'Missing path' });
    res.json(Supervisor.readProjectFile(path));
});

app.post('/api/supervisor/file/list', (req, res) => {
    const { path } = req.body || {};
    res.json(Supervisor.listProjectDir(path || ''));
});

// ============================================================================
// Session Intelligence API (Feature 5)
// ============================================================================

app.get('/api/supervisor/sessions', (req, res) => {
    res.json(Supervisor.getSessionStats());
});

app.post('/api/supervisor/sessions/save', localhostOnly, (req, res) => {
    res.json({ success: true, digest: Supervisor.saveSessionDigest() });
});

// ============================================================================
// Tunnel API Endpoints
// ============================================================================

// Get tunnel status
app.get('/api/admin/tunnel', localhostOnly, (req, res) => {
    const status = Tunnel.getTunnelStatus();
    const config = Config.getConfig('tunnel') || {};
    res.json({ ...status, autoStart: config.autoStart || false });
});

// Start tunnel
app.post('/api/admin/tunnel/start', localhostOnly, async (req, res) => {
    if (!authEnabled) {
        return res.status(400).json({ success: false, error: '启动远程公网隧道前必须先启用 PIN 认证。请先在“服务”页面设置 PIN 码以保障安全。' });
    }
    const result = await Tunnel.startTunnel(HTTP_PORT);
    if (result.success) {
        process.env.MOBILE_TUNNEL_ACTIVE = '1';
        emitEvent('success', `远程隧道已启动：${result.url}`);
    } else {
        emitEvent('error', `远程隧道启动失败：${result.error}`);
    }
    res.json(result);
});

// Stop tunnel
app.post('/api/admin/tunnel/stop', localhostOnly, (req, res) => {
    const result = Tunnel.stopTunnel();
    process.env.MOBILE_TUNNEL_ACTIVE = '0';
    emitEvent('info', '远程隧道已停止');
    res.json(result);
});

// Toggle tunnel auto-start
app.post('/api/admin/tunnel/auto-start', localhostOnly, (req, res) => {
    const current = Config.getConfig('tunnel.autoStart') || false;
    Config.updateConfig('tunnel.autoStart', !current);
    res.json({ autoStart: !current });
});

// Toggle scheduled screenshots
app.post('/api/admin/screenshots/toggle', localhostOnly, (req, res) => {
    const current = Config.getConfig('scheduledScreenshots.enabled');
    Config.updateConfig('scheduledScreenshots', { ...Config.getConfig('scheduledScreenshots'), enabled: !current });
    if (!current) { startScreenshotScheduler(); emitEvent('screenshot', 'Scheduled screenshots enabled'); }
    else { stopScreenshotScheduler(); emitEvent('screenshot', 'Scheduled screenshots disabled'); }
    res.json({ enabled: !current });
});

// Delete all screenshots
app.delete('/api/admin/screenshots', localhostOnly, (req, res) => {
    try {
        const files = readdirSync(SCREENSHOTS_DIR).filter(f => f.endsWith('.jpg'));
        files.forEach(f => unlinkSync(join(SCREENSHOTS_DIR, f)));
        emitEvent('screenshot', `Deleted ${files.length} screenshots`);
        res.json({ success: true, deleted: files.length });
    } catch (e) { res.status(500).json({ error: e.message }); }
});

// Health check endpoint (before auth middleware - allows launcher to verify server is running)
app.get('/api/status', (req, res) => {
    res.json({
        status: 'ok',
        authEnabled,
        uptime: process.uptime()
    });
});

// Auth middleware - protect all other API routes
app.use('/api', (req, res, next) => {
    // Skip auth check for auth and admin endpoints
    if (req.path.startsWith('/auth/') || req.path.startsWith('/admin/')) {
        return next();
    }

    if (!authEnabled) {
        return next();
    }

    const token = req.headers.authorization?.replace('Bearer ', '');
    if (validateSession(token)) {
        next();
    } else {
        res.status(401).json({ error: 'Unauthorized', needsAuth: true });
    }
});

// ============================================================================
// CDP Endpoints - Screenshot & Command Injection
// ============================================================================

// Check CDP status
app.get('/api/cdp/status', async (req, res) => {
    try {
        const status = await CDP.isAvailable();
        res.json(status);
    } catch (e) {
        res.json({ available: false, error: e.message });
    }
});

// Get available CDP targets
app.get('/api/cdp/targets', async (req, res) => {
    try {
        const targets = await CDP.getTargets();
        res.json({ targets });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Click element by xpath (forwarded from mobile dashboard)
app.post('/api/cdp/click', async (req, res) => {
    try {
        const { xpath, text } = req.body;
        if (!xpath) return res.status(400).json({ success: false, error: '缺少 xpath 参数' });
        const result = await CDP.clickElementByXPath(xpath);
        emitEvent('success', `移动端点击: "${text || '按钮'}"`);
        res.json(result);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Capture screenshot
app.get('/api/cdp/screenshot', async (req, res) => {
    try {
        const format = req.query.format || 'png';
        const quality = parseInt(req.query.quality) || 80;

        const base64 = await CDP.captureScreenshot({ format, quality });
        trackMetric('screenshots');

        // Return as image
        if (req.query.raw === 'true') {
            const buffer = Buffer.from(base64, 'base64');
            res.set('Content-Type', `image/${format}`);
            res.set('Cache-Control', 'no-cache');
            res.send(buffer);
        } else {
            res.json({
                success: true,
                format,
                data: base64,
                dataUrl: `data:image/${format};base64,${base64}`
            });
        }
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Screenshot as raw image (for <img> src)
app.get('/api/cdp/screen.png', async (req, res) => {
    try {
        const base64 = await CDP.captureScreenshot({ format: 'png', quality: 90 });
        const buffer = Buffer.from(base64, 'base64');
        res.set('Content-Type', 'image/png');
        res.set('Cache-Control', 'no-cache, no-store, must-revalidate');
        res.send(buffer);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Inject command (type text)
app.post('/api/cdp/inject', async (req, res) => {
    try {
        const { text, submit } = req.body;
        if (!text) return res.status(400).json({ error: 'Text required' });

        let result;
        if (submit) {
            result = await CDP.injectAndSubmit(text);
        } else {
            result = await CDP.injectCommand(text);
        }

        // Log to messages
        messages.push({
            type: 'mobile_command',
            content: text,
            timestamp: new Date().toISOString()
        });
        saveMessages();
        broadcast('mobile_command', { text, submitted: !!submit });

        res.json(result);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Send one or more images (+ optional caption text) directly into Antigravity's chat composer
app.post('/api/chat/send-images', uploadAny.array('images', 8), async (req, res) => {
    try {
        const files = req.files || [];
        const text = String(req.body?.text || '');
        if (files.length === 0) {
            return res.status(400).json({ success: false, error: '请选择至少一张图片' });
        }

        const saved = [];
        for (const f of files) {
            const rawExt = extname(f.originalname || '').toLowerCase();
            const safeExt = /^\.(png|jpe?g|webp|gif|bmp)$/.test(rawExt) ? rawExt : '.jpg';
            const filename = `chat-${Date.now()}-${Math.round(Math.random() * 1e6)}${safeExt}`;
            const filePath = join(UPLOADS_DIR, filename);
            writeFileSync(filePath, f.buffer);
            saved.push({
                filename,
                filePath,
                mime: f.mimetype || (safeExt === '.png' ? 'image/png' : 'image/jpeg'),
                base64: f.buffer.toString('base64'),
            });
        }

        const result = await CDP.injectImagesAndSubmit(saved, text);

        messages.push({
            type: 'mobile_command',
            content: text ? `[图片×${saved.length}] ${text}` : `[图片×${saved.length}]`,
            timestamp: new Date().toISOString(),
        });
        saveMessages();
        broadcast('mobile_command', { text, images: saved.length, submitted: true });

        res.json(result);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Focus input area
app.post('/api/cdp/focus', async (req, res) => {
    try {
        const result = await CDP.focusInput();
        res.json(result);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});


// Get live chat messages from IDE
app.get('/api/cdp/chat', async (req, res) => {
    try {
        const result = await CDP.getChatMessages();
        res.json(result);
    } catch (e) {
        res.status(500).json({ error: e.message, messages: [] });
    }
});

// Get agent panel content
app.get('/api/cdp/panel', async (req, res) => {
    try {
        const result = await CDP.getAgentPanelContent();
        res.json(result);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Get conversation text from the IDE panel
app.get('/api/cdp/conversation', async (req, res) => {
    try {
        const result = await CDP.getConversationText();
        res.json(result);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// ============================================================================
// Live Chat Stream (captures #cascade element from webview)
// ============================================================================

// Get live chat snapshot
app.get('/api/chat/snapshot', async (req, res) => {
    try {
        const snapshot = await ChatStream.getChatSnapshot();
        if (snapshot) {
            res.json(snapshot);
        } else {
            res.status(503).json({ error: 'No chat found', messages: [] });
        }
    } catch (e) {
        res.status(500).json({ error: e.message, messages: [] });
    }
});

// Structured chat snapshot (clean JSON model, rendered by mobile with our own CSS)
// Pass ?full=1 to sweep virtualized scroll container and hydrate full history
app.get('/api/chat/structured', async (req, res) => {
    try {
        const full = req.query.full === '1' || req.query.full === 'true';
        const model = await ChatStream.getStructuredSnapshot({ full });
        if (model) {
            res.json(model);
        } else {
            res.status(503).json({ found: false, error: '未检测到对话窗口', messages: [] });
        }
    } catch (e) {
        res.status(500).json({ found: false, error: e.message, messages: [] });
    }
});

// Explicitly hydrate the complete virtualized chat history for the active conversation
app.post('/api/chat/load-history', async (req, res) => {
    try {
        const model = await ChatStream.loadFullConversationHistory();
        if (model && model.found) {
            res.json(model);
        } else {
            res.status(503).json({ found: false, error: '未检测到对话窗口', messages: [] });
        }
    } catch (e) {
        res.status(500).json({ found: false, error: e.message, messages: [] });
    }
});

// List conversations (chat history) for the picker
app.get('/api/chat/conversations', async (req, res) => {
    try {
        const conv = await ChatStream.getConversations();
        if (conv) res.json(conv);
        else res.status(503).json({ found: false, conversations: [] });
    } catch (e) {
        res.status(500).json({ found: false, error: e.message, conversations: [] });
    }
});

// Switch to a conversation by id
app.post('/api/chat/conversations/switch', async (req, res) => {
    try {
        const { id } = req.body || {};
        if (!id) return res.status(400).json({ success: false, error: 'id required' });
        const ok = await ChatStream.switchToConversation(id);
        res.json({ success: ok, error: ok ? undefined : 'Conversation not found' });
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Start a new conversation
app.post('/api/chat/conversations/new', async (req, res) => {
    try {
        const ok = await ChatStream.startNewConversation();
        res.json({ success: ok, error: ok ? undefined : 'New Conversation button not found' });
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Answer a pending multiple-choice prompt from mobile.
// body: { kind: 'option'|'other'|'skip', optionXpath?, text?, otherXpath?, submitXpath?, skipXpath? }
app.post('/api/chat/answer', async (req, res) => {
    try {
        const { kind, optionXpath, text, otherXpath, submitXpath, skipXpath } = req.body || {};

        if (kind === 'skip') {
            if (!skipXpath) return res.status(400).json({ success: false, error: 'skipXpath required' });
            const r = await CDP.clickElementByXPath(skipXpath);
            return res.json(r);
        }

        if (kind === 'other') {
            if (!otherXpath || !text) return res.status(400).json({ success: false, error: 'otherXpath and text required' });
            const r = await CDP.fillAndSubmitByXPath(otherXpath, text, submitXpath || null);
            return res.json(r);
        }

        // default: select a radio option, then submit
        if (!optionXpath) return res.status(400).json({ success: false, error: 'optionXpath required' });
        const sel = await CDP.clickElementByXPath(optionXpath);
        if (!sel.success) return res.json(sel);
        if (submitXpath) {
            await new Promise(r => setTimeout(r, 200));
            const sub = await CDP.clickElementByXPath(submitXpath);
            return res.json(sub);
        }
        res.json(sel);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Start chat stream
app.post('/api/chat/start', async (req, res) => {
    try {
        const result = await ChatStream.startChatStream((chat) => {
            // Broadcast lightweight chat_update trigger to WebSocket clients
            broadcast('chat_update', {
                conversationId: chat.conversationId,
                messageCount: chat.messageCount,
                timestamp: new Date().toISOString()
            });
        }, 2000);
        res.json(result);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Stop chat stream
app.post('/api/chat/stop', (req, res) => {
    ChatStream.stopChatStream();
    res.json({ success: true });
});

// Check stream status
app.get('/api/chat/status', (req, res) => {
    res.json({ streaming: ChatStream.isStreaming() });
});

// ============================================================================
// Quota Endpoints - Model quota data from Antigravity
// ============================================================================

// Get model quota data (pass ?force=1 to bypass cache; ?background=1 skips active CDP UI peek)
app.get('/api/quota', async (req, res) => {
    try {
        const force = req.query.force === '1' || req.query.force === 'true';
        const background = req.query.background === '1' || req.query.background === 'true';
        const quota = await QuotaService.getQuota({ force, background });
        res.json(quota);
    } catch (e) {
        res.status(500).json({ available: false, error: e.message, models: [] });
    }
});

// Check quota service availability
app.get('/api/quota/status', async (req, res) => {
    try {
        const status = await QuotaService.isAvailable();
        res.json(status);
    } catch (e) {
        res.json({ available: false, error: e.message });
    }
});

// Raw GetUserStatus payload (localhost only) — for discovering richer
// weekly-usage fields beyond the per-model quotaInfo we currently parse.
app.get('/api/quota/raw', localhostOnly, async (req, res) => {
    try {
        await QuotaService.getQuota({ force: true });
        res.json(QuotaService.getRawUserStatus() || { error: 'No data yet', diag: QuotaService.getDiagnostics() });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Quota discovery diagnostics (localhost only)
app.get('/api/quota/diag', localhostOnly, (req, res) => {
    res.json(QuotaService.getDiagnostics());
});

// Antigrative-Dashboard style complete analytics (active conversation TPS/cache/context +
// account-wide 84-day heatmap, 14-day iceberg, 24h punch card, unified model cost table, quota pace)
app.get('/api/dashboard', async (req, res) => {
    try {
        const conversationId = typeof req.query.conversationId === 'string' && req.query.conversationId.trim()
            ? req.query.conversationId.trim()
            : null;
        const forceQuota = req.query.force === '1' || req.query.force === 'true' || req.query.refresh === '1';
        const data = await DashboardAnalytics.getDashboardData({ conversationId, forceQuota });
        res.json(data);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// ============================================================================
// Model & Mode Control Endpoints
// ============================================================================

// Get current model, reasoning effort, and structured catalog
app.get('/api/models', async (req, res) => {
    try {
        const quota = await QuotaService.getQuota({ background: true }).catch(() => null);
        const liveNames = (quota?.available && Array.isArray(quota.models)) ? quota.models.map(m => m.name) : [];
        const result = await CDP.getAvailableModels(liveNames);
        res.json({
            models: result.models || CDP.KNOWN_MODELS,
            catalog: result.catalog || CDP.MODEL_CATALOG,
            currentModel: result.current || 'Unknown',
            currentBaseModel: result.currentBaseModel || null,
            currentEffort: result.currentEffort || null,
            currentMode: result.currentMode || 'Unknown',
        });
    } catch (e) {
        // Return latest known defaults on error
        res.json({
            models: CDP.KNOWN_MODELS,
            catalog: CDP.MODEL_CATALOG,
            currentModel: 'Unknown',
            currentBaseModel: null,
            currentEffort: null,
            currentMode: 'Unknown',
            error: e.message,
        });
    }
});

// Set model and optional reasoning effort ({ model: "Gemini Neon", effort: "High" })
app.post('/api/models/set', async (req, res) => {
    try {
        const { model, effort } = req.body || {};
        console.log('[SetModel] Request received:', model, 'effort:', effort || '(default)');
        if (!model) {
            return res.status(400).json({ error: 'Model name required' });
        }
        const result = await CDP.setModel(model, effort || null);
        console.log('[SetModel] CDP result:', JSON.stringify(result));
        if (result.success) {
            broadcast('model_changed', {
                model: result.selected,
                baseModel: result.baseModel || null,
                effort: result.effort || null,
            });
        }
        res.json(result);
    } catch (e) {
        console.log('[SetModel] Error:', e.message);
        res.status(500).json({ success: false, error: e.message });
    }
});

// Get available modes
app.get('/api/modes', async (req, res) => {
    try {
        const result = await CDP.getAvailableModes();
        res.json(result);
    } catch (e) {
        res.json({
            modes: [
                { name: 'Planning', description: 'Agent can plan before executing. Use for complex tasks.' },
                { name: 'Fast', description: 'Agent executes tasks directly. Use for simple tasks.' }
            ],
            current: 'Planning',
            error: e.message
        });
    }
});

// Set mode
app.post('/api/modes/set', async (req, res) => {
    try {
        const { mode } = req.body;
        if (!mode) {
            return res.status(400).json({ error: 'Mode name required' });
        }
        const result = await CDP.setMode(mode);
        if (result.success) {
            broadcast('mode_changed', { mode: result.selected });
        }
        res.json(result);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// ============================================================================
// Command Approval Endpoints
// ============================================================================

// Get pending approvals
app.get('/api/approvals', async (req, res) => {
    try {
        // Don't open a competing CDP connection while the live screencast is active.
        if (CDP.isLiveActive()) return res.json({ pending: false, count: 0, live: true });
        const result = await CDP.getPendingApprovals();
        res.json(result);
    } catch (e) {
        res.json({ pending: false, count: 0, error: e.message });
    }
});

// Respond to approval (approve or reject)
app.post('/api/approvals/respond', async (req, res) => {
    try {
        const { action } = req.body;
        if (!action || !['approve', 'reject'].includes(action)) {
            return res.status(400).json({ error: 'Action must be "approve" or "reject"' });
        }
        console.log('[Approvals] Responding with:', action);
        const result = await CDP.respondToApproval(action);
        console.log('[Approvals] Result:', JSON.stringify(result));
        if (result.success) {
            broadcast('approval_responded', { action: result.action });
        }
        res.json(result);
    } catch (e) {
        console.log('[Approvals] Error:', e.message);
        res.status(500).json({ success: false, error: e.message });
    }
});

// ============================================================================
// File Upload & File Browser Endpoints
// ============================================================================

// Upload image from mobile
app.post('/api/upload', upload.single('image'), async (req, res) => {
    try {
        if (!req.file) {
            return res.status(400).json({ error: 'No image uploaded' });
        }

        const filePath = join(UPLOADS_DIR, req.file.filename);
        const fileUrl = `/uploads/${req.file.filename}`;

        res.json({
            success: true,
            filename: req.file.filename,
            originalName: req.file.originalname,
            path: filePath,
            url: fileUrl,
            size: req.file.size
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Serve uploaded files
app.use('/uploads', express.static(UPLOADS_DIR));

// Serve user-uploaded chat images stored in Antigravity's brain/<convId>/.user_uploaded/
app.get('/api/chat/media/:convId/:filename', (req, res) => {
    try {
        const convId = String(req.params.convId || '');
        const filename = String(req.params.filename || '');
        if (!convId || !filename || convId.includes('..') || convId.includes('/') || convId.includes('\\')) {
            return res.status(400).end();
        }
        if (basename(filename) !== filename || !/\.(png|jpe?g|webp|gif|bmp)$/i.test(filename)) {
            return res.status(400).end();
        }
        for (const brainDir of TranscriptReader.getBrainDirs()) {
            const p1 = join(brainDir, convId, '.user_uploaded', filename);
            if (existsSync(p1)) {
                res.set('Cache-Control', 'public, max-age=86400');
                return res.sendFile(resolve(p1));
            }
            const p2 = join(brainDir, convId, filename);
            if (existsSync(p2)) {
                res.set('Cache-Control', 'public, max-age=86400');
                return res.sendFile(resolve(p2));
            }
        }
        const fallback = join(UPLOADS_DIR, filename);
        if (existsSync(fallback)) {
            res.set('Cache-Control', 'public, max-age=86400');
            return res.sendFile(resolve(fallback));
        }
        return res.status(404).end();
    } catch {
        return res.status(500).end();
    }
});

// Serve Antigravity resources (for icons in chat)
if (existsSync('/usr/share/antigravity')) {
    app.use('/usr/share/antigravity', express.static('/usr/share/antigravity'));
}

// Set workspace path
app.post('/api/workspace', (req, res) => {
    const { path } = req.body;
    if (path && existsSync(path)) {
        workspacePath = path;
        Supervisor.setProjectRoot(workspacePath);
        broadcast('workspace_changed', {
            path: workspacePath,
            projectName: basename(workspacePath)
        });
        res.json({ success: true, workspace: workspacePath });
    } else {
        res.status(400).json({ error: 'Invalid path' });
    }
});

// Get current workspace
app.get('/api/workspace', (req, res) => {
    const targetWorkspace = Config.getConfig('server.targetWorkspace');
    res.json({
        workspace: workspacePath,
        targetWorkspace: targetWorkspace || null,
        projectName: basename(workspacePath)
    });
});

// Reset file browser to workspace root (e.g., after getting stuck in a subfolder)
app.post('/api/workspace/reset', async (req, res) => {
    try {
        const detectedPath = await CDP.getWorkspacePath();
        if (detectedPath) {
            workspacePath = detectedPath;
            Supervisor.setProjectRoot(workspacePath);
            broadcast('workspace_changed', {
                path: workspacePath,
                projectName: basename(workspacePath)
            });
        }
        res.json({ success: true, workspace: workspacePath });
    } catch (e) {
        res.json({ success: false, workspace: workspacePath, error: e.message });
    }
});

// ============================================================================
// Source toggle (Antigravity 2.0 app vs IDE) + live-screen tap-to-control
// ============================================================================
app.get('/api/cdp/sources', async (req, res) => {
    try {
        res.json(await CDP.getSources());
    } catch (e) {
        res.json({ sources: [], preference: 'auto', error: e.message });
    }
});

app.post('/api/cdp/target', async (req, res) => {
    try {
        const { target } = req.body || {};
        CDP.setCdpPreference(target);           // 'auto' | 'app' | 'ide' (forces rediscovery)
        ChatStream.stopChatStream();            // drop old connection; re-binds to new source
        broadcast('source_changed', { target: CDP.getCdpPreference() });
        res.json(await CDP.getSources());
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Live screen as a lightweight JPEG — desktop-helper frame preferred, CDP screencast fallback.
app.get('/api/screen/live.jpg', async (req, res) => {
    try {
        let frame = HelperBridge.getLatestFrame();
        if (!frame) {
            const b64 = await CDP.getLiveFrame(3000).catch(() => null);
            if (b64) frame = Buffer.from(b64, 'base64');
        }
        if (!frame) return res.status(503).json({ error: '暂无画面帧（请确认 Antigravity 窗口未最小化，或启动 desktop-helper.exe）' });
        res.set('Content-Type', 'image/jpeg');
        res.set('Cache-Control', 'no-store');
        res.send(frame);
    } catch (e) {
        res.status(503).json({ error: e.message });
    }
});

// ============================================================================
// Project pickers — browse the filesystem for a directory, then open it in the
// Antigravity 2.0 app (new conversation in that project) or the IDE, each in a
// new window with CDP so the Chat tab / source toggle can attach.
// ============================================================================

// Antigravity install discovery (mirrors the Rust helper).
function findAntigravityExe(kind) {
    const envOverride = kind === 'ide' ? process.env.ANTIGRAVITY_IDE_PATH : process.env.ANTIGRAVITY_PATH;
    const configOverride = kind === 'ide' ? null : Config.getConfig('antigravityPath');
    if (process.platform === 'darwin') {
        const appName = kind === 'ide' ? 'Antigravity IDE.app' : 'Antigravity.app';
        const candidates = [
            configOverride,
            envOverride,
            join('/Applications', appName),
            join(homedir(), 'Applications', appName),
        ].filter(Boolean);
        return candidates.find(p => existsSync(p)) || null;
    }
    const local = process.env.LOCALAPPDATA || '';
    const pf = process.env.PROGRAMFILES || '';
    const sub = kind === 'ide' ? 'Antigravity IDE' : 'Antigravity';
    const exe = kind === 'ide' ? 'Antigravity IDE.exe' : 'Antigravity.exe';
    const candidates = [
        configOverride,
        envOverride,
        join(local, 'Programs', sub, exe),
        join(local, sub, exe),
        join(pf, sub, exe),
    ].filter(Boolean);
    return candidates.find(p => existsSync(p)) || null;
}

// Windows drive roots (C:\, D:\, …) for the top of the directory picker.
function listDrives() {
    const drives = [];
    for (let c = 67; c <= 90; c++) {
        const root = `${String.fromCharCode(c)}:\\`;
        if (existsSync(root)) drives.push({ name: root, path: root });
    }
    return drives;
}

// Browse directories anywhere on the machine (dirs only). No path => drive roots.
app.get('/api/dirs', Pairing.requirePaired, (req, res) => {
    try {
        const p = req.query.path;
        if (!p) return res.json({ path: null, parent: null, dirs: listDrives() });

        const full = resolve(p);
        if (!existsSync(full) || !statSync(full).isDirectory()) {
            return res.status(404).json({ error: 'Not a directory' });
        }
        const dirs = readdirSync(full, { withFileTypes: true })
            .filter(e => { try { return e.isDirectory(); } catch (x) { return false; } })
            .filter(e => e.name !== 'node_modules' && e.name !== '$RECYCLE.BIN')
            .map(e => ({ name: e.name, path: join(full, e.name) }))
            .sort((a, b) => a.name.localeCompare(b.name));
        const up = dirname(full);
        const parent = up !== full ? up : null; // null at a drive root
        res.json({ path: full, parent, dirs });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Launch a folder in the 2.0 app (new conversation) or the IDE, new window + CDP.
function launchAntigravity(kind, dir, res) {
    if (!dir || !existsSync(dir)) return res.status(400).json({ error: 'Folder does not exist' });
    const exe = findAntigravityExe(kind);
    if (!exe) return res.status(404).json({ error: `${kind === 'ide' ? 'Antigravity IDE' : 'Antigravity 2.0'} not found` });
    const port = kind === 'ide' ? 9334 : 9333;
    try {
        spawn(exe, ['-n', dir, `--remote-debugging-port=${port}`], { detached: true, stdio: 'ignore' }).unref();
        res.json({ success: true, opened: dir, port });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
}

app.post('/api/launch/ide', Pairing.requirePaired, (req, res) =>
    launchAntigravity('ide', req.body?.path, res));

app.post('/api/launch/conversation', Pairing.requirePaired, (req, res) =>
    launchAntigravity('app', req.body?.path, res));

// Switch Antigravity Account/Profile remotely from mobile
app.post('/api/account/switch', async (req, res) => {
    try {
        const profile = req.body?.profile || req.query?.profile || 'default';
        const exe = findAntigravityExe('app');
        if (!exe) return res.status(404).json({ success: false, error: '未找到 Antigravity.exe，请在配置向导中设置路径' });

        // Terminate existing Antigravity processes
        spawn('taskkill', ['/F', '/IM', 'Antigravity.exe'], { windowsHide: true });

        await new Promise(r => setTimeout(r, 2000));

        const cdpPort = Config.getConfig('devices')?.find(d => d.active)?.cdpPort || 9333;
        const args = [`--remote-debugging-port=${cdpPort}`];
        if (profile === '2' || profile === 'account2') {
            const dataDir = join(process.env.APPDATA, 'Antigravity_Account2');
            args.push(`--user-data-dir=${dataDir}`);
        }

        spawn(exe, args, { detached: true, stdio: 'ignore' }).unref();

        // Reset cached CDP port, chat stream, and quota connection so bridge re-attaches cleanly
        ChatStream.stopChatStream();
        CDP.resetPort();
        QuotaService.clearCache();
        emitEvent('device', `已远程切换 Antigravity 账号配置：${profile === 'default' ? '默认主账号' : '备用账号 2'}（CDP 端口 ${cdpPort}）`);

        res.json({ success: true, activeProfile: profile, cdpPort });
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Mobile-friendly account switch web page
app.get('/switch', (req, res) => {
    res.send(`<!DOCTYPE html>
<html>
<head>
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>切换 Antigravity 账号</title>
    <style>
        body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0f172a; color: #f8fafc; padding: 24px; text-align: center; }
        .card { max-width: 400px; margin: 40px auto; background: #1e293b; border-radius: 16px; padding: 24px; box-shadow: 0 10px 25px rgba(0,0,0,0.5); }
        h2 { margin-top: 0; font-size: 20px; color: #38bdf8; }
        p { color: #94a3b8; font-size: 14px; line-height: 1.5; }
        .btn { display: block; width: 100%; padding: 14px; margin: 12px 0; border: none; border-radius: 10px; font-size: 16px; font-weight: 600; cursor: pointer; transition: 0.2s; }
        .btn-primary { background: #2563eb; color: #fff; }
        .btn-primary:active { background: #1d4ed8; }
        .btn-secondary { background: #059669; color: #fff; }
        .btn-secondary:active { background: #047857; }
        #status { margin-top: 16px; font-size: 14px; color: #fbbf24; }
    </style>
</head>
<body>
    <div class="card">
        <h2>📱 远程账号切换</h2>
        <p>在手机上轻按即可远程命令电脑切换 Antigravity 运行账号：</p>
        <button class="btn btn-primary" onclick="switchAcc('default')">👤 切换到：默认主账号</button>
        <button class="btn btn-secondary" onclick="switchAcc('account2')">👥 切换到：备用账号 2</button>
        <div id="status"></div>
    </div>
    <script>
        async function switchAcc(p) {
            const st = document.getElementById('status');
            st.innerText = '正在远程切换电脑上的 Antigravity 进程...';
            try {
                const r = await fetch('/api/account/switch?profile=' + p, { method: 'POST' });
                const d = await r.json();
                if (d.success) {
                    st.innerText = '✅ 切换成功！正在启动新实例，请等待 3 秒后返回 App 刷新。';
                } else {
                    st.innerText = '❌ 切换失败: ' + (d.error || '未知错误');
                }
            } catch(e) {
                st.innerText = '❌ 连接失败: ' + e.message;
            }
        }
    </script>
</body>
</html>`);
});

// --- One-time device pairing (K2) ---
// Phone submits the code shown on the PC once; gets a token it stores and sends
// as `x-device-token` on every input request.
app.post('/api/pair', (req, res) => {
    const { code, name } = req.body || {};
    const token = Pairing.pair(String(code ?? ''), name || 'phone');
    if (!token) return res.status(401).json({ error: 'invalid_code' });
    res.json({ success: true, token });
});

// Whether the presented token is paired (phone shows paired/unpaired state).
app.get('/api/pair/status', (req, res) => {
    res.json({ paired: Pairing.isPaired(req.get('x-device-token')) });
});

// Tap-to-control. Uses desktop-helper.exe for whole-desktop native control when
// connected, and gracefully falls back to CDP window input when running without Rust helper.
app.post('/api/screen/click', Pairing.requirePaired, async (req, res) => {
    try {
        const x = Number(req.body?.x), y = Number(req.body?.y);
        const count = Number(req.body?.clickCount) || 1;
        if (HelperBridge.isConnected()) {
            for (let i = 0; i < count; i++) {
                HelperBridge.sendInput({ type: 'button', x, y, button: 'left', down: true });
                HelperBridge.sendInput({ type: 'button', x, y, button: 'left', down: false });
            }
        } else {
            await CDP.clickAt(x, y, count);
        }
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// Latest live phone-side streaming telemetry (codec name, UDP/TCP, rxFps, decFps, fecHealed, drops)
let latestClientStreamStats = null;

// List available desktop monitors and the currently captured monitor index.
app.get('/api/screen/monitors', (req, res) => {
    const geom = HelperBridge.getGeometry();
    const list = HelperBridge.getMonitors();
    res.json({
        connected: HelperBridge.isConnected(),
        elevated: HelperBridge.isElevated(),
        keepAwake: HelperBridge.isKeepAwake(),
        cursorFree: HelperBridge.isCursorFree(),
        detectedGame: HelperBridge.getDetectedGame(),
        helperVersion: HelperBridge.getHelperVersion(),
        encoder: HelperBridge.getEncoderName(),
        clientStats: latestClientStreamStats,
        authorized: Pairing.isAuthorized(req.get('x-device-token')),
        platform: process.platform,
        activeMonitor: geom?.monitor ?? 0,
        monitors: list.length > 0
            ? list
            : (geom?.width > 0 ? [{ index: geom.monitor ?? 0, name: '主屏幕', width: geom.width, height: geom.height, x: 0, y: 0, primary: true }] : []),
    });
});

// Switch active desktop monitor: { index: number }
app.post('/api/screen/monitor', (req, res) => {
    try {
        const index = Number(req.body?.index);
        if (!Number.isInteger(index) || index < 0) {
            return res.status(400).json({ success: false, error: '无效的显示器索引' });
        }
        const ok = HelperBridge.selectMonitor(index);
        if (!ok) return res.status(503).json({ success: false, error: '桌面助手未连接' });
        const list = HelperBridge.getMonitors();
        res.json({ success: true, elevated: HelperBridge.isElevated(), activeMonitor: index, monitors: list });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// Toggle host anti-sleep / keep-awake (Caffeine) mode: { enabled: boolean }
app.post('/api/screen/keep-awake', (req, res) => {
    try {
        const enabled = Boolean(req.body?.enabled);
        const ok = HelperBridge.setKeepAwake(enabled);
        if (!ok) return res.status(503).json({ success: false, error: '桌面助手未连接' });
        res.json({ success: true, keepAwake: enabled });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// ============================================================================
// Remote PC Power Control (Lock / Sleep / Shutdown / Scheduled Shutdown / Reboot)
// + Automatic Primary Ethernet MAC Address Reporting for Mobile Wake-on-LAN (WoL)
// ============================================================================
let scheduledShutdownAt = null;

function queryWindowsAutoStart() {
    return new Promise((resolveDone) => {
        if (process.platform !== 'win32') return resolveDone(false);
        execFile('schtasks.exe', ['/Query', '/TN', 'AntigravityMobileLogon'], { windowsHide: true, timeout: 5000 }, (err) => {
            resolveDone(!err);
        });
    });
}

function setWindowsAutoStart(enabled) {
    return new Promise((resolveDone) => {
        if (process.platform !== 'win32') {
            return resolveDone({ success: false, autoStart: false, error: '当前仅支持 Windows 开机自启配置' });
        }
        const ps = enabled
            ? [
                "$id = [Security.Principal.WindowsIdentity]::GetCurrent();",
                "$p = New-Object Security.Principal.WindowsPrincipal($id);",
                "if (-not $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { Write-Error 'NEED_ADMIN'; exit 2 }",
                "$root = $env:AGM_ROOT.TrimEnd('\\');",
                "$bootBat = Join-Path $root 'scripts\\boot-power-bridge.bat';",
                "$startBat = Join-Path $root 'start.bat';",
                "$user = $id.Name;",
                "$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable;",
                "Unregister-ScheduledTask -TaskName 'AntigravityMobileBoot' -Confirm:$false -ErrorAction SilentlyContinue;",
                "Unregister-ScheduledTask -TaskName 'AntigravityMobileLogon' -Confirm:$false -ErrorAction SilentlyContinue;",
                "$bootAction = New-ScheduledTaskAction -Execute 'cmd.exe' -Argument ('/c \"' + $bootBat + '\"') -WorkingDirectory $root;",
                "$bootTrigger = New-ScheduledTaskTrigger -AtStartup;",
                "$bootPrincipal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest;",
                "Register-ScheduledTask -TaskName 'AntigravityMobileBoot' -Action $bootAction -Trigger $bootTrigger -Principal $bootPrincipal -Settings $settings -Force | Out-Null;",
                "$logonAction = New-ScheduledTaskAction -Execute 'cmd.exe' -Argument ('/c \"' + $startBat + '\"') -WorkingDirectory $root;",
                "$logonTrigger = New-ScheduledTaskTrigger -AtLogOn -User $user;",
                "$logonPrincipal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Highest;",
                "Register-ScheduledTask -TaskName 'AntigravityMobileLogon' -Action $logonAction -Trigger $logonTrigger -Principal $logonPrincipal -Settings $settings -Force | Out-Null;",
            ].join(' ')
            : [
                "$id = [Security.Principal.WindowsIdentity]::GetCurrent();",
                "$p = New-Object Security.Principal.WindowsPrincipal($id);",
                "if (-not $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { Write-Error 'NEED_ADMIN'; exit 2 }",
                "Stop-ScheduledTask -TaskName 'AntigravityMobileBoot' -ErrorAction SilentlyContinue;",
                "Unregister-ScheduledTask -TaskName 'AntigravityMobileBoot' -Confirm:$false -ErrorAction SilentlyContinue;",
                "Unregister-ScheduledTask -TaskName 'AntigravityMobileLogon' -Confirm:$false -ErrorAction SilentlyContinue;",
            ].join(' ');

        execFile(
            'powershell.exe',
            ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-Command', ps],
            { env: { ...process.env, AGM_ROOT: PROJECT_ROOT }, windowsHide: true, timeout: 15000 },
            (err, _stdout, stderr) => {
                if (err) {
                    const needAdmin = String(stderr || '').includes('NEED_ADMIN') || err.code === 2;
                    return resolveDone({
                        success: false,
                        autoStart: !enabled,
                        error: needAdmin
                            ? '需要电脑端以管理员身份运行启动脚本才能修改开机自启'
                            : (String(stderr || err.message || '配置失败').trim().slice(0, 140)),
                    });
                }
                resolveDone({
                    success: true,
                    autoStart: enabled,
                    message: enabled
                        ? '已开启电脑开机自启：远程开机后会自动启动服务，随时可再次关机/控屏'
                        : '已关闭电脑开机自启',
                });
            }
        );
    });
}

app.get('/api/power/status', async (req, res) => {
    try {
        const net = detectNetworkAddresses();
        const activeSchedule = (scheduledShutdownAt && scheduledShutdownAt > Date.now())
            ? scheduledShutdownAt
            : null;
        if (!activeSchedule) scheduledShutdownAt = null;
        const autoStart = await queryWindowsAutoStart();
        res.json({
            mac: net.mac,
            platform: process.platform,
            scheduledShutdownAt: activeSchedule,
            autoStart,
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

app.post('/api/power/autostart', Pairing.requirePaired, async (req, res) => {
    try {
        const enabled = Boolean(req.body?.enabled);
        const result = await setWindowsAutoStart(enabled);
        if (result.success) {
            emitEvent('info', enabled ? '📱 手机端已开启电脑开机自启' : '📱 手机端已关闭电脑开机自启');
        }
        res.json(result);
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

app.post('/api/power/action', Pairing.requirePaired, (req, res) => {
    try {
        const action = String(req.body?.action || '').trim().toLowerCase();
        const delaySec = Math.max(5, Math.min(86400, Math.round(Number(req.body?.delaySec) || 5)));

        const runDetached = (cmd, args) => {
            const child = spawn(cmd, args, {
                detached: true,
                stdio: 'ignore',
                windowsHide: true,
            });
            child.unref();
        };

        if (process.platform !== 'win32') {
            return res.status(400).json({ success: false, error: '当前仅支持 Windows 远程电源控制' });
        }

        switch (action) {
            case 'lock':
                runDetached('rundll32.exe', ['user32.dll,LockWorkStation']);
                emitEvent('info', '📱 手机端已触发电脑锁屏');
                return res.json({ success: true, message: '电脑已锁屏', scheduledShutdownAt });

            case 'sleep':
                setTimeout(() => {
                    try {
                        runDetached('powershell.exe', [
                            '-NoProfile', '-WindowStyle', 'Hidden', '-Command',
                            "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.Application]::SetSuspendState('Suspend', $false, $false)",
                        ]);
                    } catch { /* ignore */ }
                }, 400);
                emitEvent('info', '📱 手机端已触发电脑进入睡眠');
                return res.json({ success: true, message: '电脑正在进入睡眠状态…', scheduledShutdownAt });

            case 'shutdown': {
                try { runDetached('shutdown.exe', ['/a']); } catch { /* ignore */ }
                setTimeout(() => {
                    try {
                        runDetached('shutdown.exe', ['/s', '/t', String(delaySec), '/c', 'Antigravity Mobile 远程关机']);
                    } catch { /* ignore */ }
                }, 250);
                scheduledShutdownAt = Date.now() + delaySec * 1000;
                const mins = Math.round(delaySec / 60);
                const msg = delaySec <= 10
                    ? `电脑将在 ${delaySec} 秒后关机`
                    : `已设置定时关机：将在 ${mins} 分钟后关机（可随时取消）`;
                emitEvent('info', `📱 ${msg}`);
                return res.json({ success: true, message: msg, scheduledShutdownAt });
            }

            case 'reboot':
                try { runDetached('shutdown.exe', ['/a']); } catch { /* ignore */ }
                setTimeout(() => {
                    try {
                        runDetached('shutdown.exe', ['/r', '/t', '5', '/c', 'Antigravity Mobile 远程重启']);
                    } catch { /* ignore */ }
                }, 250);
                scheduledShutdownAt = null;
                emitEvent('info', '📱 手机端已触发电脑重启（5 秒后）');
                return res.json({ success: true, message: '电脑将在 5 秒后重启', scheduledShutdownAt: null });

            case 'cancel_shutdown':
                runDetached('shutdown.exe', ['/a']);
                scheduledShutdownAt = null;
                emitEvent('info', '📱 手机端已取消定时关机');
                return res.json({ success: true, message: '已取消定时关机计划', scheduledShutdownAt: null });

            default:
                return res.status(400).json({ success: false, error: `未知电源指令: ${action}` });
        }
    } catch (e) {
        res.status(500).json({ success: false, error: e.message });
    }
});

// Switch the screen video codec & stream tuning: { codec: "h264" | "jpeg", fps?, bitrateKbps?, maxW? }.
app.post('/api/screen/codec', Pairing.requirePaired, (req, res) => {
    try {
        const codec = req.body?.codec === 'h264' ? 'h264' : 'jpeg';
        const ok = HelperBridge.setVideoConfig({
            codec,
            fps: req.body?.fps,
            bitrateKbps: req.body?.bitrateKbps ?? req.body?.bitrate_kbps,
            maxW: req.body?.maxW ?? req.body?.max_w,
        });
        if (!ok) return res.status(503).json({ success: false, error: 'helper not connected' });
        res.json({ success: true, codec });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/screen/type', Pairing.requirePaired, async (req, res) => {
    try {
        const text = String(req.body?.text ?? '');
        if (HelperBridge.isConnected()) {
            const ok = HelperBridge.sendInput({ type: 'text', text });
            if (!ok) return res.status(503).json({ success: false, error: 'helper not connected' });
        } else {
            await CDP.typeText(text);
        }
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/screen/key', Pairing.requirePaired, async (req, res) => {
    try {
        const { key, ctrl, alt, shift, meta } = req.body || {};
        if (HelperBridge.isConnected()) {
            const ok = HelperBridge.sendKeyPress(String(key ?? ''), { ctrl, alt, shift, meta });
            if (!ok) return res.status(503).json({ success: false, error: 'helper not connected' });
        } else {
            await CDP.pressKey(String(key ?? ''));
        }
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/screen/scroll', Pairing.requirePaired, async (req, res) => {
    try {
        const { x, y, deltaY } = req.body || {};
        const nx = x !== undefined ? Number(x) : 0.5;
        const ny = y !== undefined ? Number(y) : 0.5;
        const dy = Number(deltaY) || 0;
        if (HelperBridge.isConnected()) {
            HelperBridge.sendInput({ type: 'scroll', x: nx, y: ny, dx: 0, dy });
        } else {
            await CDP.scrollAt(nx, ny, dy);
        }
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/screen/mouse', Pairing.requirePaired, async (req, res) => {
    try {
        const { type, x, y, dx, dy, button } = req.body || {};
        const nx = Number(x), ny = Number(y);
        if (HelperBridge.isConnected()) {
            if (type === 'mouseMoved') {
                HelperBridge.sendInput({ type: 'move', x: nx, y: ny });
            } else if (type === 'mousePressed') {
                HelperBridge.sendInput({ type: 'button', x: nx, y: ny, button: button || 'left', down: true });
            } else if (type === 'mouseReleased') {
                HelperBridge.sendInput({ type: 'button', x: nx, y: ny, button: button || 'left', down: false });
            }
        } else {
            await CDP.dispatchMouse(type, nx, ny, button || 'none');
        }
        res.json({ success: true });
    } catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// ============================================================================
// Repository selection — saved list of repo roots; selecting one sets workspace
// ============================================================================
function setWorkspace(path, manual = false) {
    workspacePath = resolve(path);
    if (manual) manualWorkspacePath = workspacePath;
    Supervisor.setProjectRoot(workspacePath);
    broadcast('workspace_changed', { path: workspacePath, projectName: basename(workspacePath) });
}

app.get('/api/repos', async (req, res) => {
    const repos = Config.getConfig('repos') || [];
    const withMeta = [];
    for (const p of repos) {
        withMeta.push({ path: p, name: basename(p), exists: existsSync(p), isRepo: existsSync(p) ? await Git.isRepo(p) : false });
    }
    res.json({ repos: withMeta, current: workspacePath, currentName: basename(workspacePath) });
});

app.post('/api/repos', (req, res) => {
    const { path } = req.body || {};
    if (!path || !existsSync(path)) return res.status(400).json({ error: 'Path does not exist' });
    const repos = Config.getConfig('repos') || [];
    if (!repos.includes(path)) repos.push(path);
    Config.updateConfig('repos', repos);
    res.json({ success: true, repos });
});

app.delete('/api/repos', (req, res) => {
    const { path } = req.body || {};
    const repos = (Config.getConfig('repos') || []).filter(p => p !== path);
    Config.updateConfig('repos', repos);
    res.json({ success: true, repos });
});

app.post('/api/repos/select', (req, res) => {
    const { path } = req.body || {};
    if (!path || !existsSync(path)) return res.status(400).json({ error: 'Path does not exist' });
    // Remember it too, so selecting a fresh path also adds it to the list.
    const repos = Config.getConfig('repos') || [];
    if (!repos.includes(path)) { repos.push(path); Config.updateConfig('repos', repos); }
    setWorkspace(path, true);
    res.json({ success: true, workspace: workspacePath });
});

// ============================================================================
// Git endpoints (operate on ?path= or the current workspace). No push.
// ============================================================================
function gitDir(req) {
    return (req.query?.path || req.body?.path || workspacePath);
}

app.get('/api/git/status', async (req, res) => {
    try {
        res.json(await Git.status(gitDir(req)));
    } catch (e) {
        res.status(500).json({ isRepo: false, error: e.message, files: [] });
    }
});

app.get('/api/git/diff', async (req, res) => {
    try {
        const file = req.query.file;
        if (!file) return res.status(400).json({ error: 'file required' });
        res.json(await Git.diff(gitDir(req), file, req.query.staged === '1' || req.query.staged === 'true'));
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

app.get('/api/git/branches', async (req, res) => {
    try {
        res.json(await Git.branches(gitDir(req)));
    } catch (e) {
        res.status(500).json({ current: null, branches: [], error: e.message });
    }
});

app.get('/api/git/log', async (req, res) => {
    try {
        res.json(await Git.recentCommits(gitDir(req), req.query.limit || 12));
    } catch (e) {
        res.status(500).json({ commits: [], error: e.message });
    }
});

app.get('/api/git/commit-diff', async (req, res) => {
    try {
        const hash = req.query.hash;
        if (!hash) return res.status(400).json({ error: 'hash required' });
        res.json(await Git.commitDiff(gitDir(req), hash));
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

app.post('/api/git/stage', async (req, res) => {
    try { res.json(await Git.stage(gitDir(req), req.body.file)); }
    catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/git/unstage', async (req, res) => {
    try { res.json(await Git.unstage(gitDir(req), req.body.file)); }
    catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/git/discard', async (req, res) => {
    try { res.json(await Git.discard(gitDir(req), req.body.file, !!req.body.untracked)); }
    catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/git/commit', async (req, res) => {
    try { res.json(await Git.commit(gitDir(req), req.body.message)); }
    catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

app.post('/api/git/checkout', async (req, res) => {
    try { res.json(await Git.checkout(gitDir(req), req.body.branch, !!req.body.create)); }
    catch (e) { res.status(500).json({ success: false, error: e.message }); }
});

// List files in directory
app.get('/api/files', (req, res) => {
    try {
        const requestedPath = req.query.path || workspacePath;

        // Resolve to absolute path
        const fullPath = resolve(requestedPath);

        if (!existsSync(fullPath)) {
            return res.status(404).json({ error: 'Path not found' });
        }

        // Security: Prevent listing directories outside workspace
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(fullPath, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }

        const stats = statSync(fullPath);
        if (!stats.isDirectory()) {
            return res.status(400).json({ error: 'Not a directory' });
        }

        const items = readdirSync(fullPath).map(name => {
            const itemPath = join(fullPath, name);
            try {
                const itemStats = statSync(itemPath);
                return {
                    name,
                    path: itemPath,
                    isDirectory: itemStats.isDirectory(),
                    size: itemStats.size,
                    modified: itemStats.mtime,
                    extension: itemStats.isDirectory() ? null : extname(name).toLowerCase()
                };
            } catch (e) {
                return { name, error: 'Access denied' };
            }
        }).filter(item => !item.name.startsWith('.') && item.name !== 'node_modules');

        // Sort: directories first, then files alphabetically
        items.sort((a, b) => {
            if (a.isDirectory && !b.isDirectory) return -1;
            if (!a.isDirectory && b.isDirectory) return 1;
            return a.name.localeCompare(b.name);
        });

        // Get parent directory - restrict to workspace root
        const parent = dirname(fullPath);
        // workspaceRoot already declared above for security check

        // Check if we're at the workspace root (don't allow navigating outside project folder)
        // Only block if we're exactly at the workspace root, not if path detection is still pending
        const isAtWorkspaceRoot = pathEquals(fullPath, workspaceRoot);
        // Check if we're at a filesystem root (e.g., C:\ or /)
        const isAtFilesystemRoot = parent === fullPath || (isWindows && fullPath.match(/^[A-Z]:\\?$/i));
        const isAtRoot = isAtWorkspaceRoot || isAtFilesystemRoot;

        // Auto-start watching this folder for changes
        startWatching(fullPath);

        res.json({
            path: fullPath,
            parent: isAtRoot ? null : parent,
            items,
            isRoot: isAtRoot,
            workspaceRoot: workspaceRoot  // Include for debugging
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Stop file watching
app.post('/api/files/unwatch', (req, res) => {
    stopWatching();
    res.json({ success: true });
});

// Get file content
app.get('/api/files/content', (req, res) => {
    try {
        const filePath = req.query.path;
        if (!filePath) {
            return res.status(400).json({ error: 'Path required' });
        }

        if (!existsSync(filePath)) {
            return res.status(404).json({ error: 'File not found' });
        }

        // Security: Prevent reading files outside workspace
        const resolvedPath = resolve(filePath);
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(resolvedPath, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }

        const stats = statSync(filePath);
        if (stats.isDirectory()) {
            return res.status(400).json({ error: 'Cannot read directory' });
        }

        // Limit file size to 1MB for safety
        if (stats.size > 1024 * 1024) {
            return res.status(400).json({ error: 'File too large (max 1MB)' });
        }

        const ext = extname(filePath).toLowerCase();
        const textExtensions = [
            '.txt', '.md', '.js', '.mjs', '.cjs', '.ts', '.jsx', '.tsx', '.json', '.jsonc',
            '.html', '.htm', '.css', '.scss', '.less', '.vue', '.svelte', '.py', '.sh', '.bat',
            '.cmd', '.ps1', '.yml', '.yaml', '.toml', '.xml', '.svg', '.csv', '.log', '.env',
            '.gitignore', '.gitattributes', '.editorconfig', '.kt', '.kts', '.java', '.gradle',
            '.properties', '.rs', '.go', '.c', '.cpp', '.h', '.hpp', '.cs', '.php', '.rb',
            '.sql', '.graphql', '.ini', '.cfg', '.conf', '.dockerfile', '.lock', ''
        ];
        const knownTextNames = ['dockerfile', 'makefile', 'license', 'readme', 'procfile'];
        const baseLower = basename(filePath).toLowerCase();

        if (!textExtensions.includes(ext) && !knownTextNames.includes(baseLower)) {
            return res.status(400).json({ error: '二进制文件 — 无法直接预览', extension: ext });
        }

        const content = readFileSync(filePath, 'utf-8');
        res.json({
            path: filePath,
            name: basename(filePath),
            extension: ext,
            size: stats.size,
            content
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Save file content
app.post('/api/files/save', (req, res) => {
    try {
        const { path: filePath, content } = req.body;
        if (!filePath) {
            return res.status(400).json({ error: 'Path required' });
        }
        if (content === undefined) {
            return res.status(400).json({ error: 'Content required' });
        }

        // Security: Prevent editing files outside workspace
        const resolvedPath = resolve(filePath);
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(resolvedPath, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }

        if (!existsSync(filePath)) {
            return res.status(404).json({ error: 'File not found' });
        }

        const ext = extname(filePath).toLowerCase();
        const textExtensions = [
            '.txt', '.md', '.js', '.mjs', '.cjs', '.ts', '.jsx', '.tsx', '.json', '.jsonc',
            '.html', '.htm', '.css', '.scss', '.less', '.vue', '.svelte', '.py', '.sh', '.bat',
            '.cmd', '.ps1', '.yml', '.yaml', '.toml', '.xml', '.svg', '.csv', '.log', '.env',
            '.gitignore', '.gitattributes', '.editorconfig', '.kt', '.kts', '.java', '.gradle',
            '.properties', '.rs', '.go', '.c', '.cpp', '.h', '.hpp', '.cs', '.php', '.rb',
            '.sql', '.graphql', '.ini', '.cfg', '.conf', '.dockerfile', ''
        ];
        const knownTextNames = ['dockerfile', 'makefile', 'license', 'readme', 'procfile'];
        const baseLower = basename(filePath).toLowerCase();

        if (!textExtensions.includes(ext) && !knownTextNames.includes(baseLower)) {
            return res.status(400).json({ error: '无法编辑二进制文件' });
        }

        writeFileSync(filePath, content, 'utf-8');
        res.json({ success: true, path: filePath });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Serve raw file (for images)
app.get('/api/files/raw', (req, res) => {
    try {
        const filePath = req.query.path;
        if (!filePath) {
            return res.status(400).json({ error: 'Path required' });
        }

        // Security: Prevent accessing files outside workspace
        const resolvedPath = resolve(filePath);
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(resolvedPath, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }

        if (!existsSync(filePath)) {
            return res.status(404).json({ error: 'File not found' });
        }

        const ext = extname(filePath).toLowerCase();
        const imageExtensions = ['.png', '.jpg', '.jpeg', '.gif', '.webp', '.svg', '.ico', '.bmp'];

        if (!imageExtensions.includes(ext)) {
            return res.status(400).json({ error: 'Only image files supported' });
        }

        // Limit file size to 10MB
        const stats = statSync(filePath);
        if (stats.size > 10 * 1024 * 1024) {
            return res.status(400).json({ error: 'Image too large (max 10MB)' });
        }

        // Set content type based on extension
        const mimeTypes = {
            '.png': 'image/png',
            '.jpg': 'image/jpeg',
            '.jpeg': 'image/jpeg',
            '.gif': 'image/gif',
            '.webp': 'image/webp',
            '.svg': 'image/svg+xml',
            '.ico': 'image/x-icon',
            '.bmp': 'image/bmp'
        };

        res.set('Content-Type', mimeTypes[ext] || 'application/octet-stream');
        res.sendFile(resolvedPath);
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Download a single file (any type) to the mobile device.
app.get('/api/files/download', (req, res) => {
    try {
        const filePath = req.query.path;
        if (!filePath) return res.status(400).json({ error: 'Path required' });

        const resolvedPath = resolve(filePath);
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(resolvedPath, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }
        if (!existsSync(resolvedPath)) return res.status(404).json({ error: 'File not found' });
        if (statSync(resolvedPath).isDirectory()) {
            return res.status(400).json({ error: 'Path is a folder — use /api/files/download-zip' });
        }
        res.download(resolvedPath, basename(resolvedPath));
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Upload files from the phone into the workspace (any type, multiple at once).
app.post('/api/files/upload', uploadAny.array('files'), (req, res) => {
    try {
        const files = req.files || [];
        if (files.length === 0) return res.status(400).json({ error: 'No files uploaded' });

        const targetDir = resolve(req.body?.dir || workspacePath);
        const workspaceRoot = resolve(workspacePath);
        if (!pathStartsWith(targetDir, workspaceRoot)) {
            return res.status(403).json({ error: 'Access denied - outside workspace' });
        }
        if (!existsSync(targetDir) || !statSync(targetDir).isDirectory()) {
            return res.status(400).json({ error: 'Target folder does not exist' });
        }

        const saved = [];
        for (const f of files) {
            // basename() strips any path components in the supplied name (no traversal).
            const name = basename(f.originalname || 'upload.bin');
            const dest = join(targetDir, name);
            if (!pathStartsWith(resolve(dest), workspaceRoot)) continue;
            writeFileSync(dest, f.buffer);
            saved.push(name);
        }
        res.json({ success: true, saved, dir: targetDir });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Clipboard sync (phone <-> PC) via PowerShell Get/Set-Clipboard.
app.get('/api/clipboard', (req, res) => {
    try {
        const child = process.platform === 'darwin'
            ? spawn('pbpaste')
            : spawn('powershell', ['-NoProfile', '-NonInteractive', '-Command', 'Get-Clipboard -Raw']);
        let out = '';
        child.stdout.on('data', d => { out += d.toString(); });
        child.on('error', e => res.status(500).json({ error: e.message }));
        child.on('close', () => res.json({ text: out.replace(/\r\n$/, '') }));
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

app.post('/api/clipboard', (req, res) => {
    try {
        const text = String(req.body?.text ?? '');
        if (process.platform === 'darwin') {
            const child = spawn('pbcopy');
            child.on('error', e => res.status(500).json({ success: false, error: e.message }));
            child.on('close', (code) => {
                if (code === 0) res.json({ success: true });
                else res.status(500).json({ success: false, error: `exit ${code}` });
            });
            child.stdin.end(text);
            return;
        }
        // Pass the text via env to avoid any quoting/escaping issues.
        const child = spawn('powershell', ['-NoProfile', '-NonInteractive', '-Command', 'Set-Clipboard -Value $env:AGCLIP'], {
            env: { ...process.env, AGCLIP: text },
        });
        child.on('close', (code) => {
            if (code === 0) res.json({ success: true });
            else res.status(500).json({ success: false, error: `exit ${code}` });
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// Download multiple files and/or folders as a single ZIP. Built with PowerShell
// Compress-Archive so no extra npm dependency is needed (the bridge is Windows).
app.post('/api/files/download-zip', (req, res) => {
    try {
        const paths = Array.isArray(req.body?.paths) ? req.body.paths : [];
        if (paths.length === 0) return res.status(400).json({ error: 'No paths provided' });

        const workspaceRoot = resolve(workspacePath);
        const resolved = [];
        for (const p of paths) {
            const rp = resolve(p);
            if (!pathStartsWith(rp, workspaceRoot)) {
                return res.status(403).json({ error: 'Access denied - outside workspace' });
            }
            if (!existsSync(rp)) return res.status(404).json({ error: `Not found: ${p}` });
            resolved.push(rp);
        }

        const stamp = Date.now().toString(36) + randomBytes(3).toString('hex');
        const listFile = join(tmpdir(), `agz-list-${stamp}.txt`);
        const zipFile = join(tmpdir(), `agz-${stamp}.zip`);
        writeFileSync(listFile, resolved.join('\n'), 'utf-8');

        // Read the path list from a file + pass output path via env to avoid any
        // command-injection / quoting issues with spaces or special characters.
        const ps = "$ErrorActionPreference='Stop'; " +
            "$items = Get-Content -LiteralPath $env:AGZ_LIST; " +
            "Compress-Archive -LiteralPath $items -DestinationPath $env:AGZ_OUT -Force";
        const child = spawn('powershell', ['-NoProfile', '-NonInteractive', '-Command', ps], {
            env: { ...process.env, AGZ_LIST: listFile, AGZ_OUT: zipFile },
        });
        let errOut = '';
        child.stderr.on('data', d => { errOut += d.toString(); });
        child.on('close', (code) => {
            try { unlinkSync(listFile); } catch (e) { /* best effort */ }
            if (code !== 0 || !existsSync(zipFile)) {
                return res.status(500).json({ error: 'Failed to create archive: ' + (errOut.slice(0, 200) || `exit ${code}`) });
            }
            const zipName = (resolved.length === 1 ? basename(resolved[0]) : `antigravity-files-${resolved.length}`) + '.zip';
            res.download(zipFile, zipName, () => { try { unlinkSync(zipFile); } catch (e) { /* best effort */ } });
        });
    } catch (e) {
        res.status(500).json({ error: e.message });
    }
});

// ============================================================================
// Message Endpoints
// ============================================================================

// Broadcast a message
app.post('/api/broadcast', (req, res) => {
    const { type, content, context_summary, timestamp } = req.body;

    const msg = {
        type: type || 'agent',
        content: content || '',
        context_summary,
        timestamp: timestamp || new Date().toISOString()
    };

    messages.push(msg);
    saveMessages();
    broadcast('message', msg);

    console.log(`📡 [${type}] ${content.substring(0, 60)}...`);

    res.json({ success: true, clients: clients.size });
});

// Get messages (called by mobile UI)
app.get('/api/messages', (req, res) => {
    const limit = parseInt(req.query.limit) || 100;
    res.json({ messages: messages.slice(-limit), count: messages.length });
});

// Add message to inbox (called by mobile UI)
app.post('/api/inbox', (req, res) => {
    const { message } = req.body;
    if (!message) return res.status(400).json({ error: 'Message required' });

    inbox.push({
        content: message,
        from: 'mobile',
        timestamp: new Date().toISOString()
    });

    broadcast('inbox_updated', { count: inbox.length });
    console.log(`📥 [INBOX] ${message.substring(0, 50)}...`);

    res.json({ success: true, inbox_count: inbox.length });
});

// Read inbox
app.get('/api/inbox/read', (req, res) => {
    const result = { messages: [...inbox], count: inbox.length };
    inbox = []; // Clear after reading
    res.json(result);
});

// Clear all messages
app.post('/api/messages/clear', (req, res) => {
    messages = [];
    saveMessages();
    broadcast('messages_cleared', {});
    res.json({ success: true });
});

// Status
app.get('/api/status', async (req, res) => {
    let cdpStatus = { available: false };
    try {
        cdpStatus = await CDP.isAvailable();
    } catch (e) { }

    res.json({
        ok: true,
        clients: clients.size,
        inbox_count: inbox.length,
        message_count: messages.length,
        cdp: cdpStatus
    });
});

// ============================================================================
// WebSocket (with server-side ping/pong zombie reaper + TCP keepalive + dual-endpoint discovery)
// ============================================================================
wss.on('connection', (ws, req) => {
    ws.isAlive = true;
    ws.on('pong', () => { ws.isAlive = true; });
    try {
        req?.socket?.setNoDelay?.(true);
        req?.socket?.setKeepAlive?.(true, 10000);
    } catch { /* ignore */ }

    clients.add(ws);
    console.log(`🔌 Client connected. Total: ${clients.size}`);

    // Announce both LAN & Tailscale endpoints so mobile auto-learns both routes
    // for instant seamless failover whenever Tailscale/Wi-Fi toggles!
    try {
        const net = detectNetworkAddresses();
        ws.send(JSON.stringify({
            event: 'host_endpoints',
            data: {
                hostname: os.hostname(),
                port: HTTP_PORT,
                lanIP: net.lanIP,
                tailscaleIP: net.tailscaleIP,
                allLanIPs: net.allLanIPs,
                mac: net.mac,
            },
            ts: new Date().toISOString()
        }));
    } catch { /* ignore */ }

    // Send history
    ws.send(JSON.stringify({
        event: 'history',
        data: { messages: messages.slice(-50) },
        ts: new Date().toISOString()
    }));

    // Do not push unsolicited raw JPEG frames on socket connect — wait for explicit `watch_screen`
    // so H.264 clients never receive a stale 350KB JPEG burst before video_config takes effect.

    // Handle messages from mobile
    ws.on('message', async (data) => {
        try {
            const msg = JSON.parse(data.toString());

            if (msg.action === 'inject') {
                // CDP command injection
                const result = await CDP.injectAndSubmit(msg.text);
                ws.send(JSON.stringify({ event: 'inject_result', data: result }));
            } else if (msg.action === 'mouse') {
                // Low-latency ordered mouse input over WebSocket (used for smooth window dragging)
                if (!Pairing.isAuthorized(msg.token)) {
                    if (ws.readyState === WebSocket.OPEN) {
                        ws.send(JSON.stringify({ event: 'input_rejected', data: { reason: 'pairing_required' } }));
                    }
                    return;
                }
                const nx = Number(msg.x), ny = Number(msg.y);
                const type = String(msg.type || '');
                const button = String(msg.button || 'left');
                if (!Number.isFinite(nx) || !Number.isFinite(ny)) return;
                if (HelperBridge.isConnected()) {
                    if (type === 'mouseMoved') {
                        HelperBridge.sendInput({ type: 'move', x: nx, y: ny });
                    } else if (type === 'mousePressed') {
                        HelperBridge.sendInput({ type: 'button', x: nx, y: ny, button, down: true });
                    } else if (type === 'mouseReleased') {
                        HelperBridge.sendInput({ type: 'button', x: nx, y: ny, button, down: false });
                    }
                } else {
                    CDP.dispatchMouse(type, nx, ny, button || 'none').catch(() => {});
                }
            } else if (msg.action === 'rel_move') {
                // Ultra-low-latency relative mouse delta for 3D games (Genshin Impact / FPS camera)
                if (!Pairing.isAuthorized(msg.token)) {
                    if (ws.readyState === WebSocket.OPEN) {
                        ws.send(JSON.stringify({ event: 'input_rejected', data: { reason: 'pairing_required' } }));
                    }
                    return;
                }
                const dx = Math.round(Number(msg.dx) || 0);
                const dy = Math.round(Number(msg.dy) || 0);
                if ((dx !== 0 || dy !== 0) && HelperBridge.isConnected()) {
                    HelperBridge.sendInput({ type: 'relMove', dx, dy });
                }
            } else if (msg.action === 'rel_button') {
                // Press/release mouse button without warping locked 3D game cursor
                if (!Pairing.isAuthorized(msg.token)) {
                    if (ws.readyState === WebSocket.OPEN) {
                        ws.send(JSON.stringify({ event: 'input_rejected', data: { reason: 'pairing_required' } }));
                    }
                    return;
                }
                const button = String(msg.button || 'left');
                const down = Boolean(msg.down);
                if (HelperBridge.isConnected()) {
                    HelperBridge.sendInput({ type: 'relButton', button, down });
                }
            } else if (msg.action === 'key') {
                // Raw press/release keyboard key over WS (<3ms latency, supports simultaneous holds for WASD/E/Q/Shift)
                if (!Pairing.isAuthorized(msg.token)) {
                    if (ws.readyState === WebSocket.OPEN) {
                        ws.send(JSON.stringify({ event: 'input_rejected', data: { reason: 'pairing_required' } }));
                    }
                    return;
                }
                const key = String(msg.key || '');
                if (!key) return;
                if (HelperBridge.isConnected()) {
                    HelperBridge.sendInput({
                        type: 'key',
                        key,
                        down: Boolean(msg.down),
                        ctrl: Boolean(msg.ctrl),
                        alt: Boolean(msg.alt),
                        shift: Boolean(msg.shift),
                        meta: Boolean(msg.meta),
                    });
                }
            } else if (msg.action === 'video_config') {
                // Live switch between H.264 60fps game streaming and JPEG desktop mode
                const codec = msg.codec === 'h264' ? 'h264' : 'jpeg';
                ws._videoCodec = codec;
                ws._needsKeyframe = codec === 'h264';
                if (HelperBridge.isConnected()) {
                    HelperBridge.setVideoConfig({
                        codec,
                        fps: msg.fps,
                        bitrateKbps: msg.bitrateKbps,
                        maxW: msg.maxW,
                    });
                }
            } else if (msg.action === 'request_keyframe') {
                ws._needsKeyframe = true;
                if (HelperBridge.isConnected()) {
                    HelperBridge.requestKeyframe();
                }
            } else if (msg.action === 'screenshot') {
                // Request screenshot
                const base64 = await CDP.captureScreenshot();
                ws.send(JSON.stringify({ event: 'screenshot', data: { image: base64 } }));
            } else if (msg.action === 'watch_screen') {
                // Mark this WS client as actively watching the Screen tab (8s TTL refreshed by 2s heartbeat).
                const now = Date.now();
                const wasWatching = Boolean(ws._screenWatchUntil && ws._screenWatchUntil >= now);
                ws._screenWatchUntil = now + 8000;
                if (HelperBridge.isConnected()) {
                    HelperBridge.setWatching(true);
                }
                if (!wasWatching && ws._videoCodec === 'h264' && HelperBridge.isConnected()) {
                    ws._needsKeyframe = true;
                    HelperBridge.requestKeyframe();
                }
                // Only send cached latestFrame on initial open or when live stream has been quiet >1.5s,
                // and never queue if the socket already has buffered outbound bytes.
                const quiet = !ws._lastFrameAt || (now - ws._lastFrameAt > 1500);
                if (quiet && ws.readyState === WebSocket.OPEN && ws.bufferedAmount < 64 * 1024) {
                    if (HelperBridge.isConnected()) {
                        if (ws._videoCodec === 'h264') {
                            const key = HelperBridge.getLatestH264Key();
                            if (key) {
                                ws._lastFrameAt = now;
                                ws._needsKeyframe = false;
                                ws.send(key);
                            } else {
                                HelperBridge.requestKeyframe();
                            }
                        } else {
                            const latest = HelperBridge.getLatestFrame();
                            if (latest) {
                                ws._lastFrameAt = now;
                                ws.send(Buffer.concat([Buffer.from([0x4A]), latest]));
                            }
                        }
                    } else {
                        const b64 = await CDP.keepScreenAlive().catch(() => CDP.getCachedLiveFrame());
                        if (b64 && ws.readyState === WebSocket.OPEN && ws.bufferedAmount < 64 * 1024) {
                            ws._lastFrameAt = now;
                            ws.send(Buffer.concat([Buffer.from([0x4A]), Buffer.from(b64, 'base64')]));
                        }
                    }
                }
            } else if (msg.action === 'udp_active') {
                // Phone confirmed direct Rust -> Android UDP 5002 H.264 stream is flowing:
                // stop sending H.264 over TCP WebSocket so WS stays 100% free for <2ms inputs!
                ws._udpVideoActive = Boolean(msg.active);
            } else if (msg.action === 'stream_stats') {
                latestClientStreamStats = {
                    codec: String(msg.codec || ''),
                    transport: String(msg.transport || ''),
                    rxFps: Number(msg.rxFps) || 0,
                    decFps: Number(msg.decFps) || 0,
                    fecHealed: Number(msg.fecHealed) || 0,
                    droppedFrames: Number(msg.droppedFrames) || 0,
                    queueSize: Number(msg.queueSize) || 0,
                    preset: String(msg.preset || ''),
                    updatedAt: new Date().toISOString(),
                };
            } else if (msg.action === 'unwatch_screen') {
                ws._screenWatchUntil = 0;
                ws._udpVideoActive = false;
                const now = Date.now();
                let anyWatching = false;
                for (const c of clients) {
                    if (c.readyState === WebSocket.OPEN && c._screenWatchUntil && c._screenWatchUntil >= now) {
                        anyWatching = true;
                        break;
                    }
                }
                if (HelperBridge.isConnected()) {
                    HelperBridge.setWatching(anyWatching);
                }
            }
        } catch (e) {
            ws.send(JSON.stringify({ event: 'error', data: { message: e.message } }));
        }
    });

    ws.on('close', () => {
        clients.delete(ws);
        console.log(`🔌 Client disconnected. Total: ${clients.size}`);
    });
    ws.on('error', () => {
        clients.delete(ws);
        try { ws.terminate(); } catch { /* ignore */ }
    });
});

// Reap half-open / zombie WebSocket clients (e.g. after Tailscale VPN toggle or Wi-Fi drop)
// every 15s so dead sockets never linger or clog broadcasts on Windows/macOS.
setInterval(() => {
    for (const ws of clients) {
        if (ws.isAlive === false) {
            clients.delete(ws);
            try { ws.terminate(); } catch { /* ignore */ }
            continue;
        }
        ws.isAlive = false;
        try { ws.ping(); } catch {
            clients.delete(ws);
            try { ws.terminate(); } catch { /* ignore */ }
        }
    }
}, 15000).unref();

// Periodically sync active screen-watcher state to desktop-helper so idle GPU encoder sleeps at 0W.
setInterval(() => {
    if (!HelperBridge.isConnected()) return;
    const now = Date.now();
    let anyWatching = false;
    for (const c of clients) {
        if (c.readyState === WebSocket.OPEN && c._screenWatchUntil && c._screenWatchUntil >= now) {
            anyWatching = true;
            break;
        }
    }
    HelperBridge.setWatching(anyWatching);
}, 4000).unref();

// Broadcast binary frames from the Rust helper (whole-desktop capture) ONLY to
// clients actively viewing the Screen tab, with strict WebSocket backpressure
// frame-dropping so slow Wi-Fi / 5G / Tailscale links NEVER pile up stale frames!
HelperBridge.helperEvents.on('frame', (buf) => {
    const now = Date.now();
    const isJpeg = buf.length > 0 && buf[0] === 0x4A;
    const isH264 = buf.length > 1 && (buf[0] === 0x48 || buf[0] === 0x49);
    const isH264Key = isH264 && buf[1] === 1;
    // Real-time H.264 backpressure ceiling: strict-VBV NVENC caps IDRs at ~48-80KB, so 192KB/384KB
    // gives 4x headroom for normal frames while capping Wi-Fi/Tailscale stall buildup under ~150ms!
    const maxBuffered = isJpeg ? 96 * 1024 : (isH264Key ? 384 * 1024 : 192 * 1024);

    for (const ws of clients) {
        if (ws.readyState !== WebSocket.OPEN) continue;
        // Skip clients not currently viewing the Screen tab (prevents wasting bandwidth & blocking chat/input).
        if (!ws._screenWatchUntil || ws._screenWatchUntil < now) continue;
        // Skip TCP WebSocket H.264 when direct UDP 5002 video transport is active for this phone!
        if (isH264 && ws._udpVideoActive) continue;
        // For H.264, if a client missed a P-frame due to congestion, wait for the next IDR keyframe
        // so the hardware MediaCodec decoder never shows green artifacts!
        if (isH264 && ws._needsKeyframe && !isH264Key) continue;
        if (ws.bufferedAmount > maxBuffered) {
            if (isH264) {
                ws._needsKeyframe = true;
                HelperBridge.requestKeyframe();
            }
            continue;
        }
        if (isH264Key) ws._needsKeyframe = false;
        ws._lastFrameAt = now;
        try {
            ws.send(buf, { binary: true, compress: false });
        } catch {
            clients.delete(ws);
        }
    }
});
HelperBridge.helperEvents.on('hello', ({ geometry, monitors, elevated }) => {
    broadcast('monitors_changed', {
        activeMonitor: geometry?.monitor ?? 0,
        width: geometry?.width ?? 0,
        height: geometry?.height ?? 0,
        elevated: Boolean(elevated),
        monitors: monitors || [],
    });
});
HelperBridge.helperEvents.on('cursor_mode', ({ free }) => {
    broadcast('cursor_mode', { free: Boolean(free) });
});
HelperBridge.helperEvents.on('game_detected', ({ profile }) => {
    broadcast('game_detected', { profile });
});
// Fallback: broadcast live CDP screencast frames (tagged 0x4A 'J') when desktop-helper is offline
CDP.screenEvents.on('frame', (b64) => {
    if (HelperBridge.isConnected() || clients.size === 0) return;
    const now = Date.now();
    const tagged = Buffer.concat([Buffer.from([0x4A]), Buffer.from(b64, 'base64')]);
    for (const ws of clients) {
        if (ws.readyState !== WebSocket.OPEN) continue;
        if (!ws._screenWatchUntil || ws._screenWatchUntil < now) continue;
        if (ws.bufferedAmount > 96 * 1024) continue;
        ws._lastFrameAt = now;
        try {
            ws.send(tagged);
        } catch {
            clients.delete(ws);
        }
    }
});
HelperBridge.start();

// Foolproof auto-sidecar: if someone (or an AI assistant) starts the bridge via
// `npm start` / `node src/http-server.mjs` instead of `start-tray.bat` / `点我一键启动-macOS.command`,
// automatically spawn `desktop-helper` in sidecar mode so the Screen tab has full
// whole-desktop capture + native mouse/keyboard control on BOTH Windows and macOS!
if ((process.platform === 'win32' || process.platform === 'darwin') && process.env.MOBILE_SUPERVISED !== '1' && process.env.MOBILE_NO_HELPER !== '1') {
    setTimeout(() => {
        if (HelperBridge.isConnected()) return;
        const exe = findHelperExe();
        if (!exe) {
            console.log('⚠️  未找到 desktop-helper 桌面控制程序，屏幕页将仅支持窗口预览。请下载对应系统（Windows / macOS）的完整便携包。');
            return;
        }
        try {
            console.log(`🖥️  检测到桌面助手未运行，正在自动拉起 sidecar: ${exe}`);
            spawn(exe, [], {
                detached: true,
                stdio: 'ignore',
                windowsHide: true,
                cwd: PROJECT_ROOT,
                env: { ...process.env, HELPER_NO_SUPERVISE: '1', MOBILE_NO_WINDOW: '1' },
            }).unref();
        } catch (e) {
            console.log(`⚠️  自动启动 desktop-helper 失败: ${e.message}`);
        }
    }, 1200);
}

// ============================================================================
// Start
// ============================================================================
async function startServer() {
    // Prompt for authentication setup
    await promptForAuth();

    // One-time device pairing (gates full-PC input injection). Prints the code.
    Pairing.init();

    // Set active CDP device from config
    const devices = Config.getConfig('devices') || [];
    const activeDevice = devices.find(d => d.active);
    if (activeDevice) CDP.setActiveDevice(activeDevice.cdpPort);

    // Register Telegram bot callbacks (always, so /status etc work even if bot started later via admin panel)
    TelegramBot.registerCallbacks({
        getStatus: async () => {
            let cdpConnected = false;
            try { cdpConnected = (await CDP.isAvailable()).available; } catch (e) { }
            const uptimeMs = Date.now() - serverStartTime;
            const hours = Math.floor(uptimeMs / 3600000);
            const mins = Math.floor((uptimeMs % 3600000) / 60000);
            return { cdpConnected, uptime: `${hours}h ${mins}m`, activeClients: clients.size };
        },
        getScreenshot: async () => {
            try { return await CDP.captureScreenshot(); } catch (e) { return null; }
        },
        clickByXPath: async (xpath) => {
            try { return await CDP.clickElementByXPath(xpath); } catch (e) { return { success: false, error: e.message }; }
        },
        getQuota: async () => {
            try { return await QuotaService.getQuota(); } catch (e) { return { available: false, error: e.message, models: [] }; }
        }
    });

    // Initialize Telegram bot if enabled in config
    const tgConfig = Config.getConfig('telegram');
    if (tgConfig?.enabled && tgConfig?.botToken) {
        await TelegramBot.initBot(tgConfig);
    }

    // Auto-start tunnel if configured (only if PIN auth is enabled)
    const tunnelConfig = Config.getConfig('tunnel');
    if (tunnelConfig?.autoStart && authEnabled) {
        console.log('🌐 Auto-starting tunnel...');
        const result = await Tunnel.startTunnel(HTTP_PORT);
        if (result.success) {
            process.env.MOBILE_TUNNEL_ACTIVE = '1';
            emitEvent('success', `Tunnel auto-started: ${result.url}`);
        } else {
            emitEvent('error', `Tunnel auto-start failed: ${result.error}`);
        }
    }

    httpServer.keepAliveTimeout = 10000;
    httpServer.headersTimeout = 15000;
    // Prevent half-open zombie HTTP sockets from piling up across long overnight / 5G / Tailscale runs
    httpServer.keepAliveTimeout = 30000;
    httpServer.headersTimeout = 35000;
    httpServer.requestTimeout = 60000;
    httpServer.on('error', (err) => {
        console.error(`[${new Date().toISOString()}] ❌ HTTP server error:`, err?.message || err);
        if (err?.code === 'EADDRINUSE') process.exit(1);
    });

    httpServer.listen(HTTP_PORT, '0.0.0.0', async () => {
        const conn = buildConnectPayload('auto');
        const lanText = conn.lanIP || '未检测到（请检查 Wi-Fi/网线）';
        const tsText = conn.tailscaleIP || '未检测到（如需外网连接请启动 Tailscale）';

        console.log(`
╔══════════════════════════════════════════════════════════════╗
║         📱 Antigravity Mobile 手机端连接信息 (中文版)         ║
╠══════════════════════════════════════════════════════════════╣
║  👉 手机端「连接设置」填入以下任意一个 IP（端口均为 ${HTTP_PORT}）：
║     🌐 Tailscale 远程 IP :  ${tsText}
║     🏠 本地局域网 IP     :  ${lanText}
║     🔌 端口 (REST & WS)  :  ${HTTP_PORT}
║     🔑 6 位配对码        :  ${conn.code || '免配对'}
╠══════════════════════════════════════════════════════════════╣
║  📷 推荐：手机端点击「扫码一键连接」直接扫描下方二维码       ║
║     （自动包含 Tailscale + 局域网双 IP 与配对码，免手输！）  ║
║  🖥️ 高清网页扫码页:  http://localhost:${HTTP_PORT}/connect
║  ⚙️ 本机管理后台  :  http://localhost:${HTTP_PORT}/admin
╚══════════════════════════════════════════════════════════════╝
`);
        try {
            console.log(renderTerminalQr(conn.uri));
            console.log(`\n📋 配对链接（发到手机可直接粘贴连接）:`);
            console.log(`   ${conn.uri}`);
            console.log(`💡 手机同 Wi-Fi 下可直接点「自动发现局域网电脑」，或浏览器打开 http://localhost:${HTTP_PORT}/connect 扫高清大图。\n`);
        } catch (e) {
            console.log(`💡 请在电脑浏览器打开 http://localhost:${HTTP_PORT}/connect 查看高清二维码。\n`);
        }

        // Start UDP 5001 LAN auto-discovery so phones find this PC with 1 tap on Wi-Fi
        startLanDiscoveryResponder();

        // Start workspace auto-detection
        startWorkspacePolling();

        ChatStream.setAutoAcceptCallback((label) => emitEvent('success', `已自动同意: "${label}"`));
        ChatStream.setDebugCallback((msg) => {
            // Only log actionable events, skip noisy polling messages
            if (msg.startsWith('Buttons found') || msg.startsWith('No accept button')) return;
            emitEvent('info', msg);
        });
        ChatStream.setErrorCallback((errorMsg) => {
            trackMetric('errors');
        });
        startScreenshotScheduler();

        // Initialize supervisor
        Supervisor.registerCallbacks({
            injectAndSubmit: CDP.injectAndSubmit,
            clickByXPath: CDP.clickElementByXPath,
            captureScreenshot: CDP.captureScreenshot,
            emitEvent,
            broadcast
        });
        const supervisorConfig = Config.getConfig('supervisor') || {};
        if (supervisorConfig.enabled) {
            Supervisor.start();
            emitEvent('supervisor', 'AI 监督器已自动启动');
        }

        // Auto-start chat stream with retry (CDP may not be ready immediately)
        const startChatStreamWithRetry = async (retries = 30, delayMs = 5000) => {
            for (let i = 0; i < retries; i++) {
                try {
                    const result = await ChatStream.startChatStream((chat) => {
                        broadcast('chat_update', {
                            conversationId: chat.conversationId,
                            messageCount: chat.messageCount,
                            timestamp: new Date().toISOString()
                        });
                        // Feed chat updates to supervisor
                        if (chat.html && Supervisor.isEnabled()) {
                            Supervisor.processChatUpdate(chat.html);
                        }
                    }, 2000);
                    if (result?.success) {
                        emitEvent('success', '对话流已连接');
                        return;
                    }
                } catch (e) { }
                await new Promise(r => setTimeout(r, delayMs));
            }
            emitEvent('info', '对话流：多次重试后仍未检测到 CDP 连接');
        };
        setTimeout(() => startChatStreamWithRetry(), 3000);

        // Background warm-up & periodic refresh for model quota (instant response for mobile)
        QuotaService.startBackgroundRefresh(45000);

        emitEvent('success', `HTTP 服务已启动，监听端口 ${HTTP_PORT}`);
    });

    // Optional HTTPS server
    const httpsEnabled = Config.getConfig('server.https');
    if (httpsEnabled) {
        try {
            const { generateKeyPairSync, createCertificate } = await import('crypto');
            const CERTS_DIR = join(PROJECT_ROOT, 'data', 'certs');
            if (!existsSync(CERTS_DIR)) mkdirSync(CERTS_DIR, { recursive: true });
            const keyFile = join(CERTS_DIR, 'server.key');
            const certFile = join(CERTS_DIR, 'server.cert');

            if (!existsSync(keyFile) || !existsSync(certFile)) {
                // Generate self-signed cert using openssl
                const { execSync } = await import('child_process');
                execSync(`openssl req -x509 -newkey rsa:2048 -keyout "${keyFile}" -out "${certFile}" -days 365 -nodes -subj "/CN=Antigravity Mobile"`, { stdio: 'pipe' });
                emitEvent('info', 'Generated self-signed SSL certificate');
            }

            const { createServer: createHttpsServer } = await import('https');
            const httpsServer = createHttpsServer({
                key: readFileSync(keyFile),
                cert: readFileSync(certFile)
            }, app);

            const HTTPS_PORT = HTTP_PORT + 443; // 3444 by default
            httpsServer.listen(HTTPS_PORT, '0.0.0.0', () => {
                console.log(`  🔒 HTTPS: https://localhost:${HTTPS_PORT}`);
                emitEvent('success', `HTTPS server listening on port ${HTTPS_PORT}`);
            });
        } catch (e) {
            console.error('⚠️ HTTPS setup failed:', e.message);
            emitEvent('error', `HTTPS setup failed: ${e.message}`);
        }
    }
}

startServer();
