/**
 * CDP Client - Chrome DevTools Protocol interface for Antigravity
 * 
 * Provides:
 * - Screenshot capture (zero-token screen streaming)
 * - Command injection (type into agent input)
 * - Page inspection
 */

import { readFileSync, existsSync, readdirSync } from 'fs';
import { execFile } from 'child_process';
import { dirname, join, resolve } from 'path';
import { homedir } from 'os';
import { EventEmitter } from 'events';

/**
 * Walk up from a file's directory to locate the enclosing repository/project root
 * (preferring `.git`, then common project manifests) instead of returning a transient
 * subfolder like `src` or `scripts` that changes every time another file is opened.
 */
function findProjectRoot(startDir) {
    if (!startDir) return startDir;
    let cur;
    try { cur = resolve(startDir); } catch { return startDir; }
    if (!existsSync(cur)) return startDir;

    const home = (() => { try { return resolve(homedir()).toLowerCase(); } catch { return ''; } })();
    const chain = [];
    let p = cur;
    for (let depth = 0; depth < 12; depth++) {
        if (home && p.toLowerCase() === home) break;
        chain.push(p);
        const parent = dirname(p);
        if (!parent || parent === p) break;
        p = parent;
    }

    // Pass 1: enclosing .git directory/file is the most authoritative workspace root
    for (const dir of chain) {
        try {
            if (existsSync(join(dir, '.git'))) return dir;
        } catch {}
    }

    // Pass 2: common project root markers (pick the outermost marker inside the chain)
    const markers = ['package.json', 'Cargo.toml', 'pyproject.toml', 'go.mod', 'settings.gradle.kts', 'settings.gradle', 'pom.xml'];
    for (let i = chain.length - 1; i >= 0; i--) {
        const dir = chain[i];
        if (markers.some(m => { try { return existsSync(join(dir, m)); } catch { return false; } })) {
            return dir;
        }
    }

    return cur;
}

export const screenEvents = new EventEmitter();

const CDP_PORTS = [9222, 9333, 9000, 9001, 9002, 9003];
let cdpPort = null; // auto-discovered
let preferredWorkspace = null;
let cdpPreference = 'auto'; // 'auto' | 'app' (Antigravity 2.0) | 'ide' (Antigravity IDE)

// Which Antigravity app each user-data dir belongs to.
const APP_DIRS = [
    { id: 'app', dir: 'Antigravity', name: 'Antigravity 2.0' },
    { id: 'ide', dir: 'Antigravity IDE', name: 'Antigravity IDE' },
];

/**
 * The Antigravity desktop apps are Electron/Chromium and write their live remote-
 * debugging port to a `DevToolsActivePort` file in their user-data dir. The port is
 * random per launch, so reading this file is the reliable way to find each running
 * app (the 2.0 app holds the agent chat; the IDE has the Cascade panel).
 */
function devToolsSources() {
    const out = [];
    const roots = [process.env.APPDATA, process.env.LOCALAPPDATA].filter(Boolean);
    if (process.platform === 'darwin') {
        roots.push(join(homedir(), 'Library', 'Application Support'));
    } else if (process.platform === 'linux') {
        roots.push(process.env.XDG_CONFIG_HOME || join(homedir(), '.config'));
    }
    for (const root of roots) {
        for (const app of APP_DIRS) {
            try {
                const f = join(root, app.dir, 'DevToolsActivePort');
                if (existsSync(f)) {
                    const port = parseInt(readFileSync(f, 'utf-8').split(/\r?\n/)[0].trim());
                    if (port > 0 && !out.find(s => s.port === port)) {
                        out.push({ id: app.id, name: app.name, port });
                    }
                }
            } catch (e) { /* ignore unreadable */ }
        }
        // Dynamic scan for any custom Antigravity profile (e.g. Antigravity_Account2)
        try {
            const entries = readdirSync(root, { withFileTypes: true });
            for (const entry of entries) {
                if (entry.isDirectory() && entry.name.toLowerCase().startsWith('antigravity')) {
                    const f = join(root, entry.name, 'DevToolsActivePort');
                    if (existsSync(f)) {
                        const port = parseInt(readFileSync(f, 'utf-8').split(/\r?\n/)[0].trim());
                        if (port > 0 && !out.find(s => s.port === port)) {
                            out.push({ id: entry.name, name: entry.name, port });
                        }
                    }
                }
            }
        } catch (e) { /* ignore read errors */ }
    }
    return out;
}

/** Set which app to mirror ('auto' | 'app' | 'ide'); forces rediscovery. */
export function setCdpPreference(pref) {
    cdpPreference = ['app', 'ide'].includes(pref) ? pref : 'auto';
    resetPort();
}

export function getCdpPreference() {
    return cdpPreference;
}

/** Report the discoverable sources, their reachability, and the active one. */
export async function getSources() {
    const sources = devToolsSources();
    const result = [];
    for (const s of sources) {
        result.push({ ...s, available: await isCdpReachable(s.port) });
    }
    return { sources: result, preference: cdpPreference, activePort: cdpPort };
}

/** Candidate ports honouring the current preference. */
export function candidatePorts() {
    const sources = devToolsSources();
    if (cdpPreference === 'ide') {
        return [...sources.filter(s => s.id === 'ide').map(s => s.port), 9222];
    }
    if (cdpPreference === 'app') {
        return sources.filter(s => s.id === 'app').map(s => s.port);
    }
    return [...sources.map(s => s.port), ...CDP_PORTS];
}

async function isCdpReachable(port) {
    try {
        const res = await fetch(`http://localhost:${port}/json/version`, {
            signal: AbortSignal.timeout(1500)
        });
        return res.ok;
    } catch (e) {
        return false;
    }
}

/**
 * Auto-discover the active CDP port. Prefers the DevToolsActivePort file (finds the
 * Antigravity app on its random port), then falls back to the fixed port list.
 * Re-validates a cached port so a stale/dead port (e.g. an IDE restart) self-heals.
 */
async function discoverPort() {
    if (cdpPort) {
        if (await isCdpReachable(cdpPort)) return cdpPort;
        cdpPort = null; // cached port is dead — rediscover
    }

    for (const port of candidatePorts()) {
        if (await isCdpReachable(port)) {
            cdpPort = port;
            console.log(`🔌 CDP discovered on port ${port} (preference: ${cdpPreference})`);
            return port;
        }
    }
    throw new Error(`CDP not available for preference "${cdpPreference}" (tried DevToolsActivePort + ${CDP_PORTS.join(', ')})`);
}

function getCdpUrl() {
    return `http://localhost:${cdpPort}`;
}

/**
 * Set the active CDP device port (skips auto-discovery)
 */
export function setActiveDevice(port) {
    cdpPort = parseInt(port) || 9222;
}

/**
 * Get the active CDP device port
 */
export function getActiveDevice() {
    return cdpPort;
}

/**
 * Reset cached port so next call re-discovers (useful if IDE restarts on a different port)
 */
export function resetPort() {
    cdpPort = null;
    stopLive(); // live screencast points at the old target/port
}

/**
 * Set the preferred workspace name for targeting
 * When set, findEditorTarget() will prefer windows whose title starts with this name
 */
export function setPreferredWorkspace(name) {
    preferredWorkspace = name || null;
    if (name) console.log(`🎯 CDP workspace preference set: "${name}"`);
}

/**
 * Get the current preferred workspace
 */
export function getPreferredWorkspace() {
    return preferredWorkspace;
}

/**
 * Get list of available CDP targets (pages/tabs)
 */
export async function getTargets() {
    await discoverPort();
    const response = await fetch(`${getCdpUrl()}/json/list`);
    return response.json();
}

/**
 * Get CDP version info
 */
export async function getVersion() {
    await discoverPort();
    const response = await fetch(`${getCdpUrl()}/json/version`);
    return response.json();
}

/**
 * Find the main Antigravity editor page
 * If preferredWorkspace is set, targets the window whose title starts with that name
 */
export async function findEditorTarget() {
    const targets = await getTargets();
    const pages = targets.filter(t =>
        t.type === 'page' &&
        !t.url.includes('devtools')
    );

    // 1. If preferred workspace is configured, find exact match by title prefix
    if (preferredWorkspace) {
        const preferred = pages.find(t =>
            t.title.toLowerCase().startsWith(preferredWorkspace.toLowerCase() + ' ') ||
            t.title.toLowerCase().startsWith(preferredWorkspace.toLowerCase() + ' —') ||
            t.title.toLowerCase() === preferredWorkspace.toLowerCase()
        );
        if (preferred) return preferred;
        // Log warning but don't fail — fall through to default behavior
        console.log(`⚠️ Preferred workspace "${preferredWorkspace}" not found among ${pages.length} targets`);
    }

    // 2. Fallback: find Antigravity page (excluding Launchpad/Manager)
    const editor = pages.find(t =>
        t.title.includes('Antigravity') &&
        !t.title.includes('Launchpad') &&
        !t.title.includes('Manager')
    );

    return editor || pages.find(t => t.type === 'page');
}

/**
 * Connect to a CDP target via WebSocket
 */
export async function connectToTarget(target) {
    const wsUrl = target.webSocketDebuggerUrl;
    if (!wsUrl) throw new Error('No WebSocket URL for target');

    return new Promise((resolve, reject) => {
        // Dynamic import for WebSocket (works in Node)
        import('ws').then(({ default: WebSocket }) => {
            const ws = new WebSocket(wsUrl);
            let messageId = 1;
            const pending = new Map();

            // Fail the connect attempt if the socket never opens.
            const connectTimer = setTimeout(() => {
                try { ws.close(); } catch (e) { }
                reject(new Error('CDP connect timeout'));
            }, 8000);

            ws.on('open', () => {
                clearTimeout(connectTimer);
                const client = {
                    send: (method, params = {}, timeoutMs = 10000) => {
                        return new Promise((res, rej) => {
                            const id = messageId++;
                            // Per-command timeout so a dropped CDP response never hangs forever.
                            const timer = setTimeout(() => {
                                if (pending.has(id)) {
                                    pending.delete(id);
                                    rej(new Error(`CDP command timeout: ${method}`));
                                }
                            }, timeoutMs);
                            pending.set(id, {
                                resolve: (v) => { clearTimeout(timer); res(v); },
                                reject: (e) => { clearTimeout(timer); rej(e); },
                            });
                            ws.send(JSON.stringify({ id, method, params }));
                        });
                    },
                    // Fire-and-forget: send without awaiting a response. Used for input
                    // events, whose CDP ack waits on the (possibly idle) renderer and
                    // would otherwise hang. The effect still happens; we watch the result
                    // via the live screencast.
                    sendNoWait: (method, params = {}) => {
                        ws.send(JSON.stringify({ id: messageId++, method, params }));
                    },
                    close: () => { try { ws.close(); } catch (e) { } },
                    ws
                };
                resolve(client);
            });

            ws.on('message', (data) => {
                const msg = JSON.parse(data.toString());
                if (msg.id && pending.has(msg.id)) {
                    const { resolve, reject } = pending.get(msg.id);
                    pending.delete(msg.id);
                    if (msg.error) reject(new Error(msg.error.message));
                    else resolve(msg.result);
                }
            });

            ws.on('error', (e) => { clearTimeout(connectTimer); reject(e); });
        }).catch(reject);
    });
}

// Serialise screen capture/input so overlapping CDP connections don't contend
// (which was causing intermittent multi-second hangs on the 2.0 app).
let cdpLock = Promise.resolve();
export function withCdpLock(fn) {
    const run = cdpLock.then(fn, fn);
    // keep the chain alive regardless of success/failure
    cdpLock = run.then(() => {}, () => {});
    return run;
}

// ----------------------------------------------------------------------------
// Live screen via CDP screencast.
// Page.captureScreenshot blocks until the window composites a frame, so it hangs
// for an idle/background window. A running screencast forces frame production and
// delivers the current frame in ~50ms; we keep one running and cache the latest
// frame so the phone can fetch it instantly. Auto-stops after inactivity.
// ----------------------------------------------------------------------------
let live = null;          // { client, latest, lastAccess }
let liveStarting = null;  // in-flight start guard
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

async function ensureLive() {
    if (live && live.client.ws.readyState === 1) return live;
    if (liveStarting) return liveStarting;
    liveStarting = (async () => {
        await stopLive();
        const target = await findEditorTarget();
        if (!target) throw new Error('No editor target found');
        const client = await connectToTarget(target);
        const state = { client, latest: null, lastAccess: Date.now() };
        // Screencast frames arrive as events (no id); listen alongside the RPC handler.
        client.ws.on('message', (data) => {
            let m;
            try { m = JSON.parse(data.toString()); } catch (e) { return; }
            if (m.method === 'Page.screencastFrame') {
                state.latest = m.params.data;
                screenEvents.emit('frame', m.params.data);
                client.send('Page.screencastFrameAck', { sessionId: m.params.sessionId }).catch(() => {});
            }
        });
        client.ws.on('close', () => { if (live === state) live = null; });
        await client.send('Page.enable');
        // Refresh CSS viewport dimensions so normalized (0..1) taps map accurately
        await cssViewport(client).catch(() => {});
        // Best-effort: nudge an occluded window to composite. (Won't un-minimize —
        // a minimized Electron window has no surface for CDP to capture.)
        await client.send('Page.bringToFront').catch(() => {});
        await client.send('Page.startScreencast', {
            format: 'jpeg', quality: 60, everyNthFrame: 1, maxWidth: 1600, maxHeight: 1000,
        });
        live = state;
        return state;
    })();
    try { return await liveStarting; }
    finally { liveStarting = null; }
}

async function stopLive() {
    const cur = live;
    live = null;
    if (cur) {
        try { await cur.client.send('Page.stopScreencast'); } catch (e) { }
        try { cur.client.close(); } catch (e) { }
    }
}

/** True while a live screencast is running (it monopolises the 2.0 app's single CDP slot). */
export function isLiveActive() {
    return live != null;
}

/** Get the latest live frame (base64 jpeg); starts the screencast if needed. */
export async function getLiveFrame(maxWaitMs = 4000) {
    return withCdpLock(async () => {
        const state = await ensureLive();
        state.lastAccess = Date.now();
        const start = Date.now();
        while (!state.latest && Date.now() - start < maxWaitMs) await sleep(40);
        if (!state.latest) throw new Error('No live frame yet');
        return state.latest;
    });
}

/** Return the latest cached CDP screencast frame (base64 jpeg) without blocking. */
export function getCachedLiveFrame() {
    return live?.latest || null;
}

/** Keep the screencast running for WebSocket clients. */
export async function keepScreenAlive() {
    return withCdpLock(async () => {
        const state = await ensureLive();
        state.lastAccess = Date.now();
        return state.latest;
    });
}

// Stop the screencast soon after the Screen tab stops fetching frames, so the single
// CDP slot is freed for approvals/workspace polling again.
setInterval(() => {
    if (live && Date.now() - live.lastAccess > 6000) stopLive();
}, 2000).unref?.();

// Input/capture can't run while a screencast holds the (single) CDP slot, so each
// op stops the live screencast, runs on a fresh connection, then closes — the next
// getLiveFrame restarts the screencast. withCdpLock serialises this with frame
// fetches so they never overlap on the 2.0 app's CDP.
function screenOp(fn) {
    return withCdpLock(async () => {
        const wasLive = !!live;
        await stopLive();
        if (wasLive) await sleep(250); // let the 2.0 app release the CDP after stopScreencast
        const target = await findEditorTarget();
        if (!target) throw new Error('No editor target found');
        const client = await connectToTarget(target);
        try {
            return await fn(client);
        } finally {
            client.close();
        }
    });
}

/**
 * Capture screenshot of the current page
 * Returns base64-encoded PNG
 */
export async function captureScreenshot(options = {}) {
  return screenOp(async (client) => {
    const result = await client.send('Page.captureScreenshot', {
        format: options.format || 'png',
        quality: options.quality || 80,
        captureBeyondViewport: false
    }, options.timeoutMs || 8000);
    return result.data; // base64 string
  });
}

/**
 * Get page dimensions
 */
export async function getPageMetrics() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const metrics = await client.send('Page.getLayoutMetrics');
        return metrics;
    } finally {
        client.close();
    }
}

/**
 * Inject text into the agent input field
 */
export async function injectCommand(text) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        // First, try to find and focus the input field
        await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    // Look for common input selectors in VS Code-like editors
                    const selectors = [
                        'textarea.inputarea',
                        'textarea[aria-label*="input"]',
                        'div[contenteditable="true"]',
                        '.monaco-inputbox textarea',
                        'textarea'
                    ];
                    
                    for (const sel of selectors) {
                        const el = document.querySelector(sel);
                        if (el) {
                            el.focus();
                            return { found: true, selector: sel };
                        }
                    }
                    
                    // If no textarea, try to click the input area
                    const inputArea = document.querySelector('.input-area, .chat-input, [class*="input"]');
                    if (inputArea) {
                        inputArea.click();
                        return { found: true, clicked: true };
                    }
                    
                    return { found: false };
                })()
            `,
            returnByValue: true
        });

        // Small delay for focus
        await new Promise(r => setTimeout(r, 100));

        // Type each character
        for (const char of text) {
            await client.send('Input.dispatchKeyEvent', {
                type: 'keyDown',
                text: char,
                key: char,
                code: `Key${char.toUpperCase()}`
            });
            await client.send('Input.dispatchKeyEvent', {
                type: 'keyUp',
                key: char,
                code: `Key${char.toUpperCase()}`
            });
        }

        return { success: true, injected: text };
    } finally {
        client.close();
    }
}

/**
 * Inject text and press Enter to submit
 */
export async function injectAndSubmit(text) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        // Focus the Antigravity 2.x/IDE composer input box first so Input.insertText lands reliably
        await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    const box = document.getElementById('antigravity.agentSidePanelInputBox');
                    if (box) {
                        const inner = box.querySelector('[contenteditable="true"], textarea') || box;
                        inner.focus();
                        inner.click();
                        return true;
                    }
                    const sels = [
                        '[data-testid="conversation-view"] [contenteditable="true"]',
                        '[data-testid="conversation-view"] textarea',
                        'div[contenteditable="true"]',
                        'textarea.inputarea',
                        'textarea'
                    ];
                    for (const s of sels) {
                        const el = document.querySelector(s);
                        if (el) { el.focus(); el.click(); return true; }
                    }
                    return false;
                })()
            `,
            returnByValue: true
        }).catch(() => {});

        await new Promise(r => setTimeout(r, 80));

        // Use insertText for bulk text (more reliable)
        await client.send('Input.insertText', { text });

        // Small delay
        await new Promise(r => setTimeout(r, 60));

        // Press Enter
        await client.send('Input.dispatchKeyEvent', {
            type: 'keyDown',
            key: 'Enter',
            code: 'Enter',
            windowsVirtualKeyCode: 13,
            nativeVirtualKeyCode: 13
        });
        await client.send('Input.dispatchKeyEvent', {
            type: 'keyUp',
            key: 'Enter',
            code: 'Enter',
            windowsVirtualKeyCode: 13,
            nativeVirtualKeyCode: 13
        });

        return { success: true, submitted: text };
    } finally {
        client.close();
    }
}

/**
 * Copy an image file onto the Windows system clipboard (STA thread) so real Ctrl+V
 * works in Electron / Antigravity even if synthetic DOM paste events are ignored.
 */
function setWindowsClipboardImage(filePath) {
    return new Promise((resolveDone) => {
        if (process.platform !== 'win32') return resolveDone(false);
        const ps = [
            'Add-Type -AssemblyName System.Windows.Forms;',
            'Add-Type -AssemblyName System.Drawing;',
            '$img = [System.Drawing.Image]::FromFile($env:AGM_IMG_PATH);',
            '[System.Windows.Forms.Clipboard]::SetImage($img);',
            '$img.Dispose();',
        ].join(' ');
        execFile(
            'powershell.exe',
            ['-NoProfile', '-STA', '-WindowStyle', 'Hidden', '-Command', ps],
            { env: { ...process.env, AGM_IMG_PATH: filePath }, timeout: 8000, windowsHide: true },
            (err) => resolveDone(!err)
        );
    });
}

/**
 * Inject one or more images (plus optional text) directly into the Antigravity composer
 * and submit. Uses a 3-layer native pipeline with automatic attachment verification:
 *   1. Synthetic DOM `ClipboardEvent('paste')` with real `DataTransfer` + `File`s (background-safe)
 *   2. Native CDP `DOM.setFileInputFiles` (if `<input type="file">` exists) / `DragEvent('drop')`
 *   3. Native Windows Clipboard `SetImage` + CDP `Ctrl+V` (`commands: ['paste']`)
 *   4. Safety net: if none of the visual paste layers attached, prepends saved paths so AI can read them!
 */
export async function injectImagesAndSubmit(images, text = '') {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    const focusAndCountJs = `
        (function() {
            const box = document.getElementById('antigravity.agentSidePanelInputBox');
            const root = box
                || document.querySelector('[data-testid="conversation-view"] form')
                || document.querySelector('[data-testid="conversation-view"]')
                || document.body;
            const input = (box && (box.querySelector('[contenteditable="true"], textarea') || box))
                || document.querySelector('[data-testid="conversation-view"] [contenteditable="true"]')
                || document.querySelector('[data-testid="conversation-view"] textarea')
                || document.querySelector('div[contenteditable="true"]')
                || document.querySelector('textarea.inputarea')
                || document.querySelector('textarea');
            if (input) {
                input.focus();
                input.click();
            }
            const scope = (input && (input.closest('form') || input.closest('[id*="InputBox"]') || input.parentElement?.parentElement?.parentElement)) || root;
            const imgs = scope ? scope.querySelectorAll('img[src^="blob:"], img[src^="data:"], [data-testid*="image"], [data-testid*="attachment"], [class*="attachment"] img, [class*="preview"] img').length : 0;
            return { found: !!input, count: imgs };
        })()
    `;

    const countAttachments = async () => {
        const res = await client.send('Runtime.evaluate', {
            expression: focusAndCountJs,
            returnByValue: true,
        }).catch(() => null);
        return res?.result?.value?.count ?? 0;
    };

    try {
        const beforeCount = await countAttachments();
        await new Promise(r => setTimeout(r, 80));

        let attached = false;
        let method = 'none';

        // ── Layer 1: Synthetic ClipboardEvent('paste') with real DataTransfer File(s) ──
        const payloadJson = JSON.stringify(
            images.map(i => ({ name: i.filename, mime: i.mime || 'image/jpeg', b64: i.base64 }))
        );
        await client.send('Runtime.evaluate', {
            expression: `
                (function(items) {
                    const box = document.getElementById('antigravity.agentSidePanelInputBox');
                    const input = (box && (box.querySelector('[contenteditable="true"], textarea') || box))
                        || document.querySelector('[data-testid="conversation-view"] [contenteditable="true"]')
                        || document.querySelector('[data-testid="conversation-view"] textarea')
                        || document.querySelector('div[contenteditable="true"]')
                        || document.querySelector('textarea');
                    if (!input) return false;
                    input.focus();
                    const dt = new DataTransfer();
                    for (const it of items) {
                        const bin = atob(it.b64);
                        const arr = new Uint8Array(bin.length);
                        for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                        dt.items.add(new File([arr], it.name, { type: it.mime }));
                    }
                    const ev = new ClipboardEvent('paste', {
                        bubbles: true,
                        cancelable: true,
                        clipboardData: dt,
                    });
                    input.dispatchEvent(ev);
                    return true;
                })(${payloadJson})
            `,
            returnByValue: true,
        }).catch(() => {});

        await new Promise(r => setTimeout(r, 280));
        if ((await countAttachments()) > beforeCount) {
            attached = true;
            method = 'dom_paste';
        }

        // ── Layer 2a: Native CDP DOM.setFileInputFiles if a file input exists in composer ──
        if (!attached) {
            try {
                await client.send('DOM.enable').catch(() => {});
                const doc = await client.send('DOM.getDocument', { depth: 1 });
                const rootId = doc?.root?.nodeId;
                if (rootId) {
                    const q = await client.send('DOM.querySelector', {
                        nodeId: rootId,
                        selector: 'input[type="file"]',
                    }).catch(() => null);
                    if (q?.nodeId) {
                        await client.send('DOM.setFileInputFiles', {
                            nodeId: q.nodeId,
                            files: images.map(i => i.filePath),
                        });
                        await new Promise(r => setTimeout(r, 320));
                        if ((await countAttachments()) > beforeCount) {
                            attached = true;
                            method = 'file_input';
                        }
                    }
                }
            } catch {}
        }

        // ── Layer 2b: Synthetic DragEvent('drop') on composer ──
        if (!attached) {
            await client.send('Runtime.evaluate', {
                expression: `
                    (function(items) {
                        const box = document.getElementById('antigravity.agentSidePanelInputBox');
                        const target = (box && (box.querySelector('[contenteditable="true"], textarea') || box))
                            || document.querySelector('[data-testid="conversation-view"] [contenteditable="true"]')
                            || document.querySelector('[data-testid="conversation-view"]')
                            || document.querySelector('div[contenteditable="true"]');
                        if (!target) return false;
                        const dt = new DataTransfer();
                        for (const it of items) {
                            const bin = atob(it.b64);
                            const arr = new Uint8Array(bin.length);
                            for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                            dt.items.add(new File([arr], it.name, { type: it.mime }));
                        }
                        for (const type of ['dragenter', 'dragover', 'drop']) {
                            target.dispatchEvent(new DragEvent(type, {
                                bubbles: true,
                                cancelable: true,
                                dataTransfer: dt,
                            }));
                        }
                        return true;
                    })(${payloadJson})
                `,
                returnByValue: true,
            }).catch(() => {});

            await new Promise(r => setTimeout(r, 300));
            if ((await countAttachments()) > beforeCount) {
                attached = true;
                method = 'dom_drop';
            }
        }

        // ── Layer 3: Windows native Clipboard SetImage + real CDP Ctrl+V ──
        if (!attached && process.platform === 'win32') {
            for (const img of images) {
                const okClip = await setWindowsClipboardImage(img.filePath);
                if (!okClip) continue;
                await countAttachments(); // re-focus composer
                await new Promise(r => setTimeout(r, 70));
                await client.send('Input.dispatchKeyEvent', {
                    type: 'rawKeyDown',
                    modifiers: 2, // Ctrl
                    key: 'v',
                    code: 'KeyV',
                    windowsVirtualKeyCode: 86,
                    nativeVirtualKeyCode: 86,
                    commands: ['paste'],
                });
                await client.send('Input.dispatchKeyEvent', {
                    type: 'keyUp',
                    modifiers: 2,
                    key: 'v',
                    code: 'KeyV',
                    windowsVirtualKeyCode: 86,
                    nativeVirtualKeyCode: 86,
                });
                await new Promise(r => setTimeout(r, 320));
            }
            if ((await countAttachments()) > beforeCount) {
                attached = true;
                method = 'win_clipboard_paste';
            }
        }

        // Compose final text (with path safety net ONLY if visual paste wasn't detected)
        const trimmed = String(text || '').trim();
        let finalText = trimmed;
        if (!attached) {
            const pathHint = images.map(i => i.filePath).join('\n');
            finalText = trimmed
                ? `${trimmed}\n\n[手机上传的图片路径，请使用 read_file 查看]\n${pathHint}`
                : `[手机上传的图片，请使用 read_file 查看]\n${pathHint}`;
            method = 'path_fallback';
        }

        // Re-focus composer & insert text if any
        await countAttachments();
        await new Promise(r => setTimeout(r, 60));
        if (finalText) {
            await client.send('Input.insertText', { text: finalText });
            await new Promise(r => setTimeout(r, 90));
        }

        // Press Enter to submit
        await client.send('Input.dispatchKeyEvent', {
            type: 'keyDown',
            key: 'Enter',
            code: 'Enter',
            windowsVirtualKeyCode: 13,
            nativeVirtualKeyCode: 13,
        });
        await client.send('Input.dispatchKeyEvent', {
            type: 'keyUp',
            key: 'Enter',
            code: 'Enter',
            windowsVirtualKeyCode: 13,
            nativeVirtualKeyCode: 13,
        });

        // If attachment chips are still sitting in composer after Enter (e.g. image-only send
        // where Enter didn't trigger submit), click the composer Send button directly!
        await new Promise(r => setTimeout(r, 220));
        const stillHasAttachments = attached && (await countAttachments()) > beforeCount;
        if (stillHasAttachments) {
            await client.send('Runtime.evaluate', {
                expression: `
                    (function() {
                        const box = document.getElementById('antigravity.agentSidePanelInputBox')
                            || document.querySelector('[data-testid="conversation-view"]');
                        if (!box) return false;
                        const btn = box.querySelector('button[type="submit"], button[aria-label*="Send"], button[aria-label*="发送"], button[title*="Send"], button[data-testid*="send"]');
                        if (btn && !btn.disabled) { btn.click(); return true; }
                        return false;
                    })()
                `,
                returnByValue: true,
            }).catch(() => {});
        }

        return {
            success: true,
            attached,
            method,
            count: images.length,
            paths: images.map(i => i.filePath),
        };
    } finally {
        client.close();
    }
}

// ============================================================================
// Tap-to-control — coordinate input injection for the live screen view.
// Coordinates are NORMALISED (0..1) so they are resolution-independent; the
// server maps them to the page's CSS viewport.
// ============================================================================

let cachedViewport = { x: 0, y: 0, w: 1280, h: 800 };

export function getAbsoluteViewport() {
    return cachedViewport;
}

async function cssViewport(client) {
    // CDP Input.dispatchMouseEvent operates in CSS pixels (window.innerWidth/innerHeight).
    const res = await client.send('Runtime.evaluate', {
        expression: '({x: window.screenLeft, y: window.screenTop, w: window.innerWidth, h: window.innerHeight})',
        returnByValue: true,
    });
    const v = res?.result?.value || {};
    cachedViewport = { x: v.x || 0, y: v.y || 0, w: v.w || 1280, h: v.h || 800 };
    return cachedViewport;
}

export function liveSendNoWait(method, params) {
    if (live) {
        live.client.sendNoWait(method, params);
        return true;
    }
    return false;
}

/** Dispatch a single mouse event (useful for dragging). */
export async function dispatchMouse(type, normX, normY, button = 'none') {
    if (live) {
        const { w, h } = cachedViewport;
        const x = Math.max(0, Math.min(1, normX)) * w;
        const y = Math.max(0, Math.min(1, normY)) * h;
        liveSendNoWait('Input.dispatchMouseEvent', { type, x, y, button, clickCount: 1 });
        return { success: true, x, y };
    }
    return screenOp(async (client) => {
        const { w, h } = await cssViewport(client);
        const x = Math.max(0, Math.min(1, normX)) * w;
        const y = Math.max(0, Math.min(1, normY)) * h;
        client.sendNoWait('Input.dispatchMouseEvent', { type, x, y, button, clickCount: 1 });
        await sleep(50);
        return { success: true, x, y };
    });
}

/** Click at a normalised (0..1) point on the mirrored page. */
export async function clickAt(normX, normY, clickCount = 1) {
    if (live) {
        const { w, h } = cachedViewport;
        const x = Math.max(0, Math.min(1, normX)) * w;
        const y = Math.max(0, Math.min(1, normY)) * h;
        liveSendNoWait('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none' });
        liveSendNoWait('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount });
        liveSendNoWait('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount });
        return { success: true, x, y };
    }
  return screenOp(async (client) => {
    const { w, h } = await cssViewport(client);
    const x = Math.max(0, Math.min(1, normX)) * w;
    const y = Math.max(0, Math.min(1, normY)) * h;
    client.sendNoWait('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y, button: 'none' });
    client.sendNoWait('Input.dispatchMouseEvent', { type: 'mousePressed', x, y, button: 'left', clickCount });
    client.sendNoWait('Input.dispatchMouseEvent', { type: 'mouseReleased', x, y, button: 'left', clickCount });
    await sleep(150); // let the events flush before the connection closes
    return { success: true, x, y };
  });
}

/** Insert literal text at the current focus (after a click). */
export async function typeText(text) {
    if (live) {
        liveSendNoWait('Input.insertText', { text });
        return { success: true };
    }
  return screenOp(async (client) => {
    client.sendNoWait('Input.insertText', { text });
    await sleep(120);
    return { success: true };
  });
}

const KEY_MAP = {
    Enter: { code: 'Enter', vk: 13 },
    Backspace: { code: 'Backspace', vk: 8 },
    Tab: { code: 'Tab', vk: 9 },
    Escape: { code: 'Escape', vk: 27 },
    Delete: { code: 'Delete', vk: 46 },
    ArrowUp: { code: 'ArrowUp', vk: 38 },
    ArrowDown: { code: 'ArrowDown', vk: 40 },
    ArrowLeft: { code: 'ArrowLeft', vk: 37 },
    ArrowRight: { code: 'ArrowRight', vk: 39 },
};

/** Press a named special key. */
export async function pressKey(key) {
    const k = KEY_MAP[key];
    if (!k) throw new Error(`Unsupported key: ${key}`);
    
    const base = { key, code: k.code, windowsVirtualKeyCode: k.vk, nativeVirtualKeyCode: k.vk };
    if (live) {
        liveSendNoWait('Input.dispatchKeyEvent', { type: 'keyDown', ...base });
        liveSendNoWait('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
        return { success: true };
    }
  return screenOp(async (client) => {
    client.sendNoWait('Input.dispatchKeyEvent', { type: 'keyDown', ...base });
    client.sendNoWait('Input.dispatchKeyEvent', { type: 'keyUp', ...base });
    await sleep(120);
    return { success: true };
  });
}

/** Mouse-wheel scroll at a normalised point. */
export async function scrollAt(normX, normY, deltaY) {
    if (live) {
        const { w, h } = cachedViewport;
        liveSendNoWait('Input.dispatchMouseEvent', {
            type: 'mouseWheel',
            x: Math.max(0, Math.min(1, normX)) * w,
            y: Math.max(0, Math.min(1, normY)) * h,
            deltaX: 0,
            deltaY,
        });
        return { success: true };
    }
  return screenOp(async (client) => {
    const { w, h } = await cssViewport(client);
    client.sendNoWait('Input.dispatchMouseEvent', {
        type: 'mouseWheel',
        x: Math.max(0, Math.min(1, normX)) * w,
        y: Math.max(0, Math.min(1, normY)) * h,
        deltaX: 0,
        deltaY,
    });
    await sleep(150);
    return { success: true };
  });
}

/**
 * Focus the input area (click to activate)
 */
export async function focusInput() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    // Try multiple strategies to focus input
                    
                    // Strategy 1: Find textarea
                    const textarea = document.querySelector('textarea');
                    if (textarea) {
                        textarea.focus();
                        textarea.click();
                        return { method: 'textarea', success: true };
                    }
                    
                    // Strategy 2: Find contenteditable
                    const editable = document.querySelector('[contenteditable="true"]');
                    if (editable) {
                        editable.focus();
                        editable.click();
                        return { method: 'contenteditable', success: true };
                    }
                    
                    // Strategy 3: Simulate keyboard shortcut Ctrl+L or similar
                    document.body.dispatchEvent(new KeyboardEvent('keydown', {
                        key: 'l',
                        code: 'KeyL',
                        ctrlKey: true,
                        bubbles: true
                    }));
                    
                    return { method: 'keyboard_shortcut', success: true };
                })()
            `,
            returnByValue: true
        });

        return result.result?.value || { success: false };
    } finally {
        client.close();
    }
}

/**
 * Check if CDP is available
 */
export async function isAvailable() {
    try {
        const version = await getVersion();
        return { available: true, browser: version.Browser };
    } catch (e) {
        return { available: false, error: e.message };
    }
}

/**
 * Scrape chat messages from the Antigravity UI
 * Returns array of { role: 'user'|'agent', content: string, timestamp: string }
 */
export async function getChatMessages() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    const messages = [];
                    
                    // Blacklist patterns - things to ignore
                    const blacklist = [
                        /^(gemini|claude|gpt|model|opus|sonnet|flash)/i,
                        /^(pro|low|high|medium|thinking)/i,
                        /^(submit|cancel|dismiss|retry)/i,
                        /^(planning|execution|verification)/i,
                        /^(agent|assistant|user)$/i,
                        /^\\d+:\\d+/,  // timestamps like 3:35 AM
                        /terminated due to error/i,
                        /troubleshooting guide/i,
                        /can plan before executing/i,
                        /deep research.*complex tasks/i,
                        /conversation mode/i,
                        /fast agent/i,
                        /\\(thinking\\)/i,
                        /ask anything/i,
                        /add context/i,
                        /workflows/i,
                        /mentions/i
                    ];
                    
                    function isBlacklisted(text) {
                        const trimmed = text.trim();
                        if (trimmed.length < 20) return true; // Too short
                        if (trimmed.split(' ').length < 4) return true; // Not enough words
                        
                        for (const pattern of blacklist) {
                            if (pattern.test(trimmed)) return true;
                        }
                        return false;
                    }
                    
                    // Look specifically for conversation content
                    // Target the main chat/agent panel area
                    const conversationSelectors = [
                        // Specific conversation containers
                        '.conversation-content',
                        '.agent-response',
                        '.assistant-message',
                        '.user-query',
                        // Monaco editor markers
                        '[data-mode-id] .view-lines',
                        // Fallback - look in right panel
                        '.auxiliary-bar .content',
                        '.panel-content'
                    ];
                    
                    // Try to find conversation elements
                    for (const sel of conversationSelectors) {
                        const els = document.querySelectorAll(sel);
                        for (const el of els) {
                            const text = el.innerText?.trim();
                            if (text && !isBlacklisted(text) && text.length > 30 && text.length < 5000) {
                                // Check if it looks like a conversation message
                                const hasProperSentences = /[.!?]/.test(text);
                                const wordCount = text.split(/\\s+/).length;
                                
                                if (hasProperSentences && wordCount > 5) {
                                    const classStr = (el.className || '').toLowerCase();
                                    let role = 'agent';
                                    if (classStr.includes('user') || classStr.includes('human')) {
                                        role = 'user';
                                    }
                                    
                                    messages.push({
                                        role,
                                        content: text.substring(0, 1500),
                                        timestamp: new Date().toISOString()
                                    });
                                }
                            }
                        }
                        if (messages.length > 0) break;
                    }
                    
                    return { 
                        messages: messages.slice(-20), 
                        count: messages.length,
                        note: 'Use MCP broadcast_interaction for reliable chat streaming'
                    };
                })()
            `,
            returnByValue: true
        });

        return result.result?.value || { messages: [], count: 0 };
    } finally {
        client.close();
    }
}

/**
 * Get the current agent panel/chat content as text
 */
export async function getAgentPanelContent() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    // Look for the agent panel or chat view
                    const panelSelectors = [
                        '.agent-panel',
                        '.chat-panel', 
                        '[class*="agent"]',
                        '[class*="chat-view"]',
                        '.panel.right',
                        '.sidebar-right',
                        '.auxiliary-bar'
                    ];
                    
                    for (const sel of panelSelectors) {
                        const panel = document.querySelector(sel);
                        if (panel) {
                            return {
                                found: true,
                                selector: sel,
                                content: panel.innerText?.substring(0, 5000) || '',
                                html: panel.innerHTML?.substring(0, 10000) || ''
                            };
                        }
                    }
                    
                    // Fallback: get all visible text
                    return {
                        found: false,
                        content: document.body.innerText?.substring(0, 5000) || ''
                    };
                })()
            `,
            returnByValue: true
        });

        return result.result?.value || { found: false, content: '' };
    } finally {
        client.close();
    }
}

/**
 * Get all visible conversation text from the right-side panel/chat area
 * This looks for the actual rendered conversation content
 */
export async function getConversationText() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    // Get text from the right side of the window (where chat typically is)
                    const rightPanel = document.querySelector('.split-view-container .split-view-view:last-child') 
                        || document.querySelector('.editor-group-container + *')
                        || document.querySelector('.auxiliary-bar-content')
                        || document.querySelector('[id*="workbench.panel"]');
                    
                    if (rightPanel) {
                        const text = rightPanel.innerText || '';
                        // Split into potential messages based on patterns
                        const lines = text.split('\\n').filter(l => l.trim().length > 20);
                        
                        return {
                            found: true,
                            rawText: text.substring(0, 8000),
                            lines: lines.slice(0, 50)
                        };
                    }
                    
                    // Try to get any visible markdown/rendered content
                    const markdownContainers = document.querySelectorAll('.rendered-markdown, .markdown-body, [class*="markdown"]');
                    if (markdownContainers.length > 0) {
                        const texts = Array.from(markdownContainers).map(el => el.innerText).filter(t => t.length > 30);
                        return {
                            found: true,
                            source: 'markdown',
                            lines: texts.slice(0, 20)
                        };
                    }
                    
                    return { found: false };
                })()
            `,
            returnByValue: true
        });

        return result.result?.value || { found: false };
    } finally {
        client.close();
    }
}

/**
 * Get the current workspace path from Antigravity IDE
 * Extracts the workspace folder from open file paths in the IDE
 */
/**
 * Get the current workspace path from Antigravity IDE
 * Extracts the workspace folder from open file paths in the IDE
 * Cross-platform: supports Windows, Mac, and Linux
 */
export async function getWorkspacePath() {
    const target = await findEditorTarget();
    if (!target) {
        console.log('[CDP getWorkspacePath] No editor target found');
        return null;
    }

    console.log(`[CDP getWorkspacePath] Target title: "${target.title}"`);

    // Extract project name from title: "ProjectName — filename" or "ProjectName - Antigravity - filename"
    const titleMatch = target.title.match(/^([^\u2014-]+)\s*[\u2014-]/);
    const projectName = titleMatch ? titleMatch[1].trim() : (preferredWorkspace || null);
    console.log(`[CDP getWorkspacePath] Extracted project name: "${projectName}"`);

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                (function() {
                    try {
                        var tabs = document.querySelectorAll('[role="tab"], [class*="tab-label"], .tab');
                        for (var i = 0; i < tabs.length; i++) {
                            var tab = tabs[i];
                            var ariaLabel = tab.getAttribute('aria-label') || '';
                            var title = tab.getAttribute('title') || '';
                            var sources = [ariaLabel, title];
                            
                            for (var j = 0; j < sources.length; j++) {
                                var src = sources[j];
                                if (!src || src.length < 5) continue;
                                
                                // Windows: look for C: or D: pattern
                                for (var k = 0; k < src.length - 1; k++) {
                                    var ch = src.charAt(k);
                                    var next = src.charAt(k + 1);
                                    if (((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) && next === ':') {
                                        var pathPart = src.substring(k);
                                        var delims = [',', ';', ' - '];
                                        var endIdx = pathPart.length;
                                        for (var d = 0; d < delims.length; d++) {
                                            var idx = pathPart.indexOf(delims[d]);
                                            if (idx > 0 && idx < endIdx) endIdx = idx;
                                        }
                                        return { path: pathPart.substring(0, endIdx).trim(), source: 'tab', isWindows: true };
                                    }
                                }
                                
                                // Unix: /home, /Users, etc.
                                var unixRoots = ['/home/', '/Users/', '/var/', '/opt/'];
                                for (var u = 0; u < unixRoots.length; u++) {
                                    var idx = src.indexOf(unixRoots[u]);
                                    if (idx >= 0) {
                                        var pathPart = src.substring(idx);
                                        var endIdx = pathPart.length;
                                        var delims = [',', ';', ' - ', "'", '"'];
                                        for (var d = 0; d < delims.length; d++) {
                                            var di = pathPart.indexOf(delims[d]);
                                            if (di > 0 && di < endIdx) endIdx = di;
                                        }
                                        return { path: pathPart.substring(0, endIdx).trim(), source: 'tab', isWindows: false };
                                    }
                                }
                            }
                        }
                        
                        // Method 2: data-uri
                        var uris = document.querySelectorAll('[data-uri]');
                        for (var i = 0; i < uris.length; i++) {
                            var uri = uris[i].getAttribute('data-uri');
                            if (uri && uri.indexOf('file:///') === 0) {
                                try {
                                    var decoded = decodeURIComponent(uri.substring(8));
                                    var isWin = decoded.length > 1 && decoded.charAt(1) === ':';
                                    if (isWin) decoded = decoded.split('/').join(String.fromCharCode(92));
                                    return { path: decoded, source: 'data-uri', isWindows: isWin };
                                } catch(e) {}
                            }
                        }
                        
                        return { path: null, error: 'No path found' };
                    } catch (err) {
                        return { path: null, error: err.message };
                    }
                })()
            `,
            returnByValue: true
        });

        const data = result.result?.value;
        console.log(`[CDP getWorkspacePath] DOM result:`, JSON.stringify(data));

        if (!data?.path) {
            console.log(`[CDP getWorkspacePath] No path: ${data?.error || 'unknown'}`);
            return null;
        }

        const filePath = data.path;
        const isWindows = data.isWindows;
        const sep = isWindows ? /[\\/]+/ : /\/+/;
        const pathParts = filePath.split(sep).filter(Boolean);

        if (projectName) {
            for (let i = 0; i < pathParts.length; i++) {
                if (pathParts[i].toLowerCase() === projectName.toLowerCase()) {
                    const ws = isWindows
                        ? pathParts[0] + '\\' + pathParts.slice(1, i + 1).join('\\')
                        : '/' + pathParts.slice(0, i + 1).join('/');
                    console.log(`[CDP getWorkspacePath] Found: "${ws}"`);
                    return ws;
                }
            }
        }

        // Fallback: walk up from the open file's directory to the true project/repo root
        // so workspacePath doesn't jump between subfolders like `src` and `scripts`.
        const parentParts = pathParts.slice(0, -1);
        const rawParent = isWindows
            ? parentParts[0] + '\\' + parentParts.slice(1).join('\\')
            : '/' + parentParts.join('/');
        const fallback = findProjectRoot(rawParent);
        console.log(`[CDP getWorkspacePath] Fallback: "${rawParent}" -> "${fallback}"`);
        return fallback;

    } finally {
        client.close();
    }
}

/**
 * Get the current model and mode from the IDE input area
 * Searches through all execution contexts (including webviews) to find the model selector
 * Returns: { model: string, mode: string }
 */
export async function getModelAndMode() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            // Timeout after 3s
            setTimeout(() => {
                if (pending.has(id)) {
                    pending.delete(id);
                    rej(new Error('Timeout'));
                }
            }, 3000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                // Enable runtime to receive execution context events
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 500)); // Let contexts load

                const SCRIPT = `
                    (function() {
                        let model = null;
                        let mode = null;

                        // Priority 1: Durable Antigravity 2.x ARIA hook
                        const ml = document.querySelector('[aria-label^="Select model, current:"]');
                        if (ml) {
                            const rawAria = (ml.getAttribute('aria-label') || '').replace('Select model, current:', '').trim();
                            const cleanAria = rawAria.replace(/\.\s*Applies to.*$/i, '').trim();
                            model = ((ml.innerText || '').trim().replace(/\s+/g, ' ')) || cleanAria;
                        }
                        
                        // Look for model selector - P/SPAN/BUTTON matching current Antigravity model catalog
                        const allElements = document.querySelectorAll('p, span, div, button');
                        
                        for (const el of allElements) {
                            const text = (el.innerText || el.textContent || '').trim();
                            
                            // Skip empty or very long text (min 4 chars for "Fast")
                            if (text.length < 4 || text.length > 60) continue;
                            
                            // Check for model patterns (Gemini 4 Neon/Carbon/Helium/Hydrogen/Argon, Orchestrator, Claude 5.5/4.6, GPT)
                            if (!model && (/^(orchestrator)/i.test(text) ||
                                (/^(claude|gemini|gpt)/i.test(text) &&
                                /(neon|carbon|helium|hydrogen|argon|orchestrator|opus|sonnet|flash|pro|thinking|high|low|medium|extra|xhigh)/i.test(text)))) {
                                model = text;
                            }
                            
                            // Check for mode - take first match (selected mode appears before dropdown)
                            if (!mode && /^(planning|fast|auto|agent)$/i.test(text)) {
                                mode = text;
                            }
                            
                            if (model && mode) break;
                        }
                        
                        return { 
                            model: model || null,
                            mode: mode || null
                        };
                    })()
                `;

                // Search all execution contexts for model/mode
                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            contextId: ctx.id
                        });

                        if (result.result?.value?.model) {
                            ws.close();
                            resolve(result.result.value);
                            return;
                        }
                    } catch (e) { }
                }

                // If no context had model, return default
                ws.close();
                resolve({ model: 'Unknown', mode: 'Planning' });
            } catch (e) {
                ws.close();
                resolve({ model: 'Unknown', mode: 'Planning' });
            }
        });

        ws.on('error', () => {
            resolve({ model: 'Unknown', mode: 'Planning' });
        });
    });
}

/**
 * Structured Antigravity 2.42+ model catalog with exact per-model reasoning effort levels.
 */
export const MODEL_CATALOG = [
    {
        name: 'Gemini Neon',
        family: 'Gemini',
        efforts: ['Low', 'Medium', 'High', 'Extra High'],
        defaultEffort: 'High',
        isNew: true,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Gemini Carbon',
        family: 'Gemini',
        efforts: ['Low', 'Medium', 'High'],
        defaultEffort: 'Medium',
        isNew: false,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Gemini Helium',
        family: 'Gemini',
        efforts: ['Low', 'Medium', 'High', 'Extra High'],
        defaultEffort: 'Medium',
        isNew: true,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Gemini Hydrogen',
        family: 'Gemini',
        efforts: ['Low', 'Medium', 'High', 'Extra High'],
        defaultEffort: 'Medium',
        isNew: false,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Claude Opus 5.5',
        family: 'Claude',
        efforts: ['Low', 'Medium', 'High'],
        defaultEffort: 'Medium',
        isNew: false,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Claude Sonnet 5.5',
        family: 'Claude',
        efforts: ['Low', 'Medium', 'High'],
        defaultEffort: 'Medium',
        isNew: false,
        isOrchestrator: false,
        subOptions: [],
    },
    {
        name: 'Orchestrator',
        family: 'Orchestrator',
        efforts: [],
        defaultEffort: '',
        isNew: true,
        isOrchestrator: true,
        subOptions: ['Gemini Neon Medium', 'Gemini Carbon Medium', 'Claude Opus 5.5 Medium'],
    },
];

export const KNOWN_MODELS = MODEL_CATALOG.flatMap((m) =>
    m.efforts.length > 0 ? m.efforts.map((e) => `${m.name} (${e})`) : [m.name]
);

/**
 * Normalize an effort label (e.g. "xhigh", "extra", "Extra High", "超高" -> "Extra High").
 */
export function normalizeEffort(raw) {
    if (!raw) return null;
    const s = String(raw).trim().toLowerCase();
    if (!s) return null;
    if (s === 'extra high' || s === 'extra' || s === 'xhigh' || s === 'max' || s === '超高' || s === '极限') return 'Extra High';
    if (s === 'high' || s === '高') return 'High';
    if (s === 'medium' || s === 'med' || s === 'mid' || s === '中') return 'Medium';
    if (s === 'low' || s === '低') return 'Low';
    return raw.trim();
}

/**
 * Parse a combined Antigravity model label such as:
 * - "Gemini Neon High"
 * - "Gemini Neon (Extra High)"
 * - "Gemini Neon High. Applies to /btw..."
 * - "Orchestrator (Gemini Neon)" / "Orchestrator"
 * into `{ clean, baseModel, effort }`.
 */
export function parseModelAndEffort(rawModel, explicitEffort = null) {
    const clean = String(rawModel || '')
        .replace(/\.\s*Applies to.*$/i, '')
        .replace(/\s+/g, ' ')
        .trim();
    const normExplicit = normalizeEffort(explicitEffort);
    if (!clean || clean === 'Unknown') {
        return { clean: 'Unknown', baseModel: null, effort: normExplicit };
    }

    if (/^orchestrator\b/i.test(clean)) {
        const sub = clean.replace(/^orchestrator\b/i, '').replace(/^\s*[\(\-:·]\s*|\s*[\)]\s*$/g, '').trim();
        return {
            clean: sub ? `Orchestrator (${sub})` : 'Orchestrator',
            baseModel: 'Orchestrator',
            effort: explicitEffort ? String(explicitEffort).trim() : (sub || null),
        };
    }

    // Check trailing parenthetical effort "(Extra High)" / "(XHigh)" / "(High)" / "(Medium)" / "(Low)"
    const parenMatch = clean.match(/^(.*?)\s*\((extra\s*high|extra|xhigh|high|medium|low|thinking)\)\s*$/i);
    if (parenMatch) {
        const base = parenMatch[1].trim();
        const eff = parenMatch[2].toLowerCase() === 'thinking' ? null : normalizeEffort(parenMatch[2]);
        return {
            clean: eff ? `${base} ${eff}` : base,
            baseModel: base,
            effort: normExplicit || eff,
        };
    }

    // Check trailing space-separated effort: "Gemini Neon Extra High" or "Claude Opus 5.5 Medium"
    const tailMatch = clean.match(/^(.*?)\s+(extra\s*high|xhigh|high|medium|low)\s*$/i);
    if (tailMatch) {
        const base = tailMatch[1].trim();
        const eff = normalizeEffort(tailMatch[2]);
        return {
            clean: `${base} ${eff}`,
            baseModel: base,
            effort: normExplicit || eff,
        };
    }

    return {
        clean: normExplicit ? `${clean} ${normExplicit}` : clean,
        baseModel: clean,
        effort: normExplicit,
    };
}

/**
 * Get list of available models + structured catalog with per-model reasoning effort options.
 * Returns: { models: string[], catalog: Array, current: string, currentBaseModel: string|null, currentEffort: string|null }
 */
export async function getAvailableModels(liveModelNames = []) {
    const catalog = MODEL_CATALOG.map((item) => ({ ...item, efforts: [...item.efforts], subOptions: [...item.subOptions] }));
    const merged = [...KNOWN_MODELS];

    for (const name of liveModelNames || []) {
        if (!name) continue;
        const parsed = parseModelAndEffort(name);
        if (parsed.clean && parsed.clean !== 'Unknown' && !merged.some(m => m.toLowerCase() === parsed.clean.toLowerCase())) {
            merged.push(parsed.clean);
        }
        if (parsed.baseModel && !catalog.some(c => c.name.toLowerCase() === parsed.baseModel.toLowerCase())) {
            // Skip aggregate quota bucket names like "Gemini" / "Claude"
            if (parsed.baseModel.includes(' ') || /orchestrator/i.test(parsed.baseModel)) {
                const fam = /claude/i.test(parsed.baseModel) ? 'Claude' : (/gemini/i.test(parsed.baseModel) ? 'Gemini' : 'Other');
                catalog.push({
                    name: parsed.baseModel,
                    family: fam,
                    efforts: ['Low', 'Medium', 'High'],
                    defaultEffort: parsed.effort || 'Medium',
                    isNew: false,
                    isOrchestrator: false,
                    subOptions: [],
                });
            }
        }
    }

    try {
        const current = await getModelAndMode();
        const parsed = parseModelAndEffort(current.model);
        if (parsed.clean && parsed.clean !== 'Unknown' && !merged.some(m => m.toLowerCase() === parsed.clean.toLowerCase())) {
            merged.unshift(parsed.clean);
        }
        return {
            models: merged,
            catalog,
            current: parsed.clean || 'Unknown',
            currentBaseModel: parsed.baseModel,
            currentEffort: parsed.effort,
            currentMode: current.mode || 'Unknown',
        };
    } catch (e) {
        return {
            models: merged,
            catalog,
            current: 'Unknown',
            currentBaseModel: null,
            currentEffort: null,
            currentMode: 'Unknown',
        };
    }
}

/**
 * Set the active model AND optional reasoning effort level by driving Antigravity's
 * native model selector menu (`[data-testid="model-selector-effort-group-row"]` +
 * effort submenu `[data-testid="model-selector-effort-option"]`), with fallback for
 * legacy IDE dropdowns.
 */
export async function setModel(modelName, explicitEffort = null) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const parsed = parseModelAndEffort(modelName, explicitEffort);
    const targetBase = (parsed.baseModel || modelName || '').trim();
    const targetEffort = parsed.effort || null;

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => {
                if (pending.has(id)) {
                    pending.delete(id);
                    rej(new Error('Timeout'));
                }
            }, 7000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 400));

                async function selectInDom(rawModelName, reqBase, reqEffort) {
                    const norm = (s) => String(s || '').trim().toLowerCase().replace(/\s+/g, ' ');
                    const targetModel = norm(rawModelName);
                    const baseLower = norm(reqBase);
                    const effortLower = norm(reqEffort);
                    const sleep = (ms) => new Promise(r => setTimeout(r, ms));
                    const closeMenus = async () => {
                        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
                        await sleep(80);
                        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
                    };
                    const readCurrentButton = (btn) => {
                        const rawAria = (btn.getAttribute('aria-label') || '').replace('Select model, current:', '').trim();
                        const cleanAria = rawAria.replace(/\.\s*Applies to.*$/i, '').trim();
                        return ((btn.innerText || '').trim().replace(/\s+/g, ' ')) || cleanAria;
                    };

                    // Priority 1: Antigravity 2.x durable ARIA selector
                    let modelButton = document.querySelector('[aria-label^="Select model, current:"]')
                        || document.querySelector('[aria-label^="Select model"]');

                    const modelKeywords = ['gemini', 'claude', 'gpt', 'opus', 'sonnet', 'flash', 'neon', 'carbon', 'helium', 'hydrogen', 'argon', 'orchestrator', 'model'];
                    if (!modelButton) {
                        const allElements = document.querySelectorAll('button, div[role="button"], p, span');
                        for (const el of allElements) {
                            const text = norm(el.innerText);
                            if (text.length < 3 || text.length > 60) continue;
                            if (modelKeywords.some(k => text.includes(k))) {
                                modelButton = el.closest('button') || el.closest('[role="button"]') || el;
                                break;
                            }
                        }
                    }

                    if (!modelButton) {
                        return { found: false, success: false, error: 'Model button not found' };
                    }

                    modelButton.click();
                    await sleep(380);

                    const mainMenu = document.querySelector('[role="menu"]');
                    if (mainMenu) {
                        // Path A: Orchestrator row (with optional sub-model choice)
                        if (baseLower === 'orchestrator') {
                            const orchRow = [...mainMenu.querySelectorAll('[role="menuitem"]')].find(
                                (it) => it.querySelector('[data-testid="model-selector-orchestrator-model"]') || /^orchestrator\b/i.test((it.innerText || '').trim())
                            );
                            if (orchRow) {
                                if (effortLower) {
                                    const rect = orchRow.getBoundingClientRect();
                                    const cx = rect.left + rect.width / 2;
                                    const cy = rect.top + rect.height / 2;
                                    orchRow.focus();
                                    orchRow.dispatchEvent(new PointerEvent('pointerover', { bubbles: true, clientX: cx, clientY: cy, pointerType: 'mouse' }));
                                    orchRow.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: cx, clientY: cy, pointerType: 'mouse' }));
                                    orchRow.dispatchEvent(new MouseEvent('mouseover', { bubbles: true, clientX: cx, clientY: cy }));
                                    orchRow.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', code: 'ArrowRight', bubbles: true }));
                                    await sleep(320);

                                    const menus = [...document.querySelectorAll('[role="menu"]')];
                                    const subMenu = menus.length > 1 ? menus[menus.length - 1] : null;
                                    if (subMenu) {
                                        const subRows = [...subMenu.querySelectorAll('[data-testid="orchestrator-picker-row"], [role="menuitem"], [role="menuitemradio"]')];
                                        const match = subRows.find(r => norm(r.innerText) === effortLower)
                                            || subRows.find(r => norm(r.innerText).includes(effortLower));
                                        if (match) {
                                            match.click();
                                            await sleep(250);
                                            return { found: true, success: true, selected: readCurrentButton(modelButton), baseModel: 'Orchestrator', effort: reqEffort };
                                        }
                                    }
                                }
                                orchRow.click();
                                await sleep(250);
                                return { found: true, success: true, selected: readCurrentButton(modelButton), baseModel: 'Orchestrator', effort: null };
                            }
                        }

                        // Path B: Antigravity 2.42+ Effort-Group Rows (`[data-testid="model-selector-effort-group-row"]`)
                        const effortRows = [...mainMenu.querySelectorAll('[data-testid="model-selector-effort-group-row"], [role="menuitem"][data-model-base]')];
                        if (effortRows.length > 0) {
                            let row = effortRows.find(r => norm(r.getAttribute('data-model-base')) === baseLower)
                                || effortRows.find(r => norm(r.getAttribute('data-model-base')).includes(baseLower) || baseLower.includes(norm(r.getAttribute('data-model-base'))));

                            if (row) {
                                const resolvedBase = row.getAttribute('data-model-base') || reqBase;
                                if (effortLower) {
                                    const rect = row.getBoundingClientRect();
                                    const cx = rect.left + rect.width / 2;
                                    const cy = rect.top + rect.height / 2;
                                    row.focus();
                                    row.dispatchEvent(new PointerEvent('pointerover', { bubbles: true, clientX: cx, clientY: cy, pointerType: 'mouse' }));
                                    row.dispatchEvent(new PointerEvent('pointerenter', { bubbles: false, clientX: cx, clientY: cy, pointerType: 'mouse' }));
                                    row.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: cx, clientY: cy, pointerType: 'mouse' }));
                                    row.dispatchEvent(new MouseEvent('mouseover', { bubbles: true, clientX: cx, clientY: cy }));
                                    row.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', code: 'ArrowRight', bubbles: true }));
                                    await sleep(320);

                                    const menus = [...document.querySelectorAll('[role="menu"]')];
                                    const subMenu = menus.length > 1 ? menus[menus.length - 1] : null;
                                    if (subMenu) {
                                        const opts = [...subMenu.querySelectorAll('[data-testid="model-selector-effort-option"], [role="menuitemradio"], [role="menuitem"]')];
                                        const opt = opts.find(o => norm(o.innerText) === effortLower)
                                            || opts.find(o => effortLower === 'extra high' && /extra|xhigh/i.test(norm(o.innerText)))
                                            || opts.find(o => norm(o.innerText).includes(effortLower));
                                        if (opt) {
                                            const chosenEffort = (opt.innerText || '').trim().replace(/\s+/g, ' ');
                                            opt.click();
                                            await sleep(260);
                                            return {
                                                found: true,
                                                success: true,
                                                selected: readCurrentButton(modelButton) || `${resolvedBase} ${chosenEffort}`,
                                                baseModel: resolvedBase,
                                                effort: chosenEffort,
                                            };
                                        }
                                        // Requested effort not offered by this model (e.g. Extra High on Claude) -> pick highest available
                                        if (effortLower === 'extra high' && opts.length > 0) {
                                            const fallbackOpt = opts[opts.length - 1];
                                            const chosenEffort = (fallbackOpt.innerText || '').trim().replace(/\s+/g, ' ');
                                            fallbackOpt.click();
                                            await sleep(260);
                                            return {
                                                found: true,
                                                success: true,
                                                selected: readCurrentButton(modelButton) || `${resolvedBase} ${chosenEffort}`,
                                                baseModel: resolvedBase,
                                                effort: chosenEffort,
                                            };
                                        }
                                    }
                                }
                                // Click the base row directly (uses its remembered default effort)
                                row.click();
                                await sleep(260);
                                return {
                                    found: true,
                                    success: true,
                                    selected: readCurrentButton(modelButton) || resolvedBase,
                                    baseModel: resolvedBase,
                                    effort: reqEffort || null,
                                };
                            }
                        }
                    }

                    // Path C: Legacy dropdown fallback (older IDE / Cascade panels)
                    let candidates = [];
                    const cursorPointerItems = document.querySelectorAll('[class*="cursor-pointer"], [role="listbox"] [role="option"], [role="menu"] [role="menuitem"], .monaco-list-row');
                    for (const item of cursorPointerItems) {
                        const text = norm(item.innerText || item.textContent);
                        if (text.length > 3 && text.length < 100 && modelKeywords.some(k => text.includes(k))) {
                            if (!candidates.some(c => c.el === item)) candidates.push({ el: item, text });
                        }
                    }
                    const targetParts = targetModel.split(/[^a-z0-9]+/i).filter(p => p.length > 1);
                    let bestMatch = null;
                    for (const cand of candidates) {
                        if (cand.text === targetModel) { bestMatch = cand.el; break; }
                        if (targetParts.length > 0 && targetParts.every(p => cand.text.includes(p))) { bestMatch = cand.el; break; }
                    }
                    if (bestMatch) {
                        bestMatch.scrollIntoView({ block: 'center', inline: 'center' });
                        await sleep(100);
                        bestMatch.click();
                        await sleep(250);
                        return { found: true, success: true, selected: readCurrentButton(modelButton) || bestMatch.innerText.trim(), baseModel: reqBase, effort: reqEffort };
                    }

                    await closeMenus();
                    return { found: true, success: false, error: 'Model option not found' };
                }

                const SCRIPT = `(${selectInDom.toString()})(${JSON.stringify(modelName)}, ${JSON.stringify(targetBase)}, ${JSON.stringify(targetEffort)})`;

                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            awaitPromise: true,
                            contextId: ctx.id
                        });

                        if (result.result?.value?.found) {
                            ws.close();
                            const val = result.result.value;
                            const p = parseModelAndEffort(val.selected || `${val.baseModel || targetBase} ${val.effort || ''}`);
                            resolve({
                                ...val,
                                selected: p.clean !== 'Unknown' ? p.clean : val.selected,
                                baseModel: val.baseModel || p.baseModel,
                                effort: val.effort || p.effort,
                            });
                            return;
                        }
                    } catch (e) { }
                }

                ws.close();
                resolve({ success: false, error: 'Webview context not found' });
            } catch (e) {
                ws.close();
                resolve({ success: false, error: e.message });
            }
        });

        ws.on('error', () => {
            resolve({ success: false, error: 'WebSocket error' });
        });
    });
}

/**
 * Get available conversation modes
 * Returns: { modes: [{name, description}], current: string }
 */
export async function getAvailableModes() {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    const client = await connectToTarget(target);

    try {
        const result = await client.send('Runtime.evaluate', {
            expression: `
                    (function () {
                        // Known modes
                        const knownModes = [
                            { name: 'Planning', description: 'Agent can plan before executing. Use for deep research, complex tasks.' },
                            { name: 'Fast', description: 'Agent will execute tasks directly. Use for simple tasks.' }
                        ];

                        // Try to find current mode
                        let currentMode = null;
                        const modeKeywords = ['planning', 'fast'];

                        const buttons = document.querySelectorAll('button, [role="button"]');
                        for (const btn of buttons) {
                            const text = (btn.innerText || btn.textContent || '').toLowerCase();
                            if (modeKeywords.some(k => text.includes(k))) {
                                currentMode = btn.innerText || btn.textContent;
                                break;
                            }
                        }

                        return {
                            modes: knownModes,
                            current: currentMode ? currentMode.trim() : 'Planning'
                        };
                    })()
                    `,
            returnByValue: true
        });

        return result.result?.value || { modes: [], current: 'Unknown' };
    } finally {
        client.close();
    }
}

/**
 * Set the conversation mode
 * Searches through all execution contexts (including webviews) to find the mode selector
 */
export async function setMode(modeName) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => {
                if (pending.has(id)) {
                    pending.delete(id);
                    rej(new Error('Timeout'));
                }
            }, 5000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 500));

                const SCRIPT = `
                    (async function() {
                        const targetMode = ${JSON.stringify(modeName)}.toLowerCase();
                        console.log('[MobileSetMode] Target:', targetMode);
                        
                        // Find mode button - look for Planning/Fast text
                        const modeKeywords = ['planning', 'fast'];
                        let modeButton = null;
                        const allElements = document.querySelectorAll('button, div[role="button"], p, span');
                        
                        for (const el of allElements) {
                            const text = (el.innerText || '').trim().toLowerCase();
                            if (text.length < 2 || text.length > 30) continue;
                            
                            if (modeKeywords.some(k => text === k || text.startsWith(k))) {
                                const clickable = el.closest('button') || el.closest('[role="button"]') || el;
                                modeButton = clickable;
                                console.log('[MobileSetMode] Found mode button:', text);
                                break;
                            }
                        }
                        
                        if (!modeButton) {
                            console.log('[MobileSetMode] Mode button not found');
                            return { found: true, success: false, error: 'Mode button not found' };
                        }
                        
                        // Click to open dropdown
                        console.log('[MobileSetMode] Clicking mode button...');
                        modeButton.click();
                        
                        // Wait for dropdown to appear
                        await new Promise(r => setTimeout(r, 600));
                        
                        // Look for cursor-pointer elements in the dropdown
                        let candidates = [];
                        let allCursorPointerTexts = [];
                        const getNorm = (el) => (el.innerText || el.textContent || '').trim().toLowerCase();
                        
                        const cursorPointerItems = document.querySelectorAll('[class*="cursor-pointer"]');
                        console.log('[MobileSetMode] Found', cursorPointerItems.length, 'cursor-pointer elements');
                        
                        // First collect ALL cursor-pointer element texts for debugging
                        for (const item of cursorPointerItems) {
                            const text = getNorm(item);
                            if (text.length > 1 && text.length < 150) {
                                allCursorPointerTexts.push(text.substring(0, 60));
                                // Add to candidates if it looks like a mode option
                                // (either contains mode keywords OR is short text that could be a mode name)
                                if (modeKeywords.some(k => text.includes(k)) || 
                                    text.length < 30) {
                                    candidates.push({ el: item, text });
                                    console.log('[MobileSetMode] Candidate:', text.substring(0, 50));
                                }
                            }
                        }
                        
                        console.log('[MobileSetMode] All cursor-pointer texts:', allCursorPointerTexts);
                        console.log('[MobileSetMode] Total candidates:', candidates.length);
                        
                        // Find best match
                        let bestMatch = null;
                        for (const cand of candidates) {
                            if (cand.text.includes(targetMode)) {
                                bestMatch = cand.el;
                                console.log('[MobileSetMode] Match found:', cand.text);
                                break;
                            }
                        }
                        
                        if (bestMatch) {
                            console.log('[MobileSetMode] Clicking:', bestMatch.innerText);
                            const debugInfo = {
                                tagName: bestMatch.tagName,
                                className: bestMatch.className,
                                outerHTML: bestMatch.outerHTML.substring(0, 200)
                            };
                            bestMatch.scrollIntoView({block: 'center', inline: 'center'});
                            await new Promise(r => setTimeout(r, 100));
                            bestMatch.click();
                            return { found: true, success: true, selected: bestMatch.innerText, debug: debugInfo };
                        }
                        
                        console.log('[MobileSetMode] No match found!');
                        const candidateTexts = candidates.map(c => c.text.substring(0, 50));
                        document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
                        return { found: true, success: false, error: 'Mode option not found', candidatesFound: candidateTexts, allTexts: allCursorPointerTexts.slice(0, 10) };
                    })()
                `;

                // Search all execution contexts
                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            awaitPromise: true,
                            contextId: ctx.id
                        });

                        if (result.result?.value?.found) {
                            ws.close();
                            resolve(result.result.value);
                            return;
                        }
                    } catch (e) { }
                }

                ws.close();
                resolve({ success: false, error: 'Webview context not found' });
            } catch (e) {
                ws.close();
                resolve({ success: false, error: e.message });
            }
        });

        ws.on('error', () => {
            resolve({ success: false, error: 'WebSocket error' });
        });
    });
}

/**
 * Get pending command approvals from the IDE
 * Returns info about commands waiting for user input
 */
export async function getPendingApprovals() {
    const target = await findEditorTarget();
    if (!target) return { pending: false, count: 0, error: 'No editor target' };

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => {
                if (pending.has(id)) {
                    pending.delete(id);
                    rej(new Error('Timeout'));
                }
            }, 5000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 500));

                const SCRIPT = `
                    (function() {
                        // Look for various approval/input indicators
                        const allText = document.body.innerText || '';
                        
                        // Check for multiple patterns that indicate pending approval
                        // Pattern 1: "X step requires input" (original)
                        const hasStepRequiresInput = /\\d+\\s*step.*requires.*input/i.test(allText);
                        // Pattern 2: "Suggested sending input to command" 
                        const hasSendingInput = /suggested.*sending.*input.*command/i.test(allText);
                        // Pattern 3: "Send command input?"
                        const hasSendCommandInput = /send.*command.*input/i.test(allText);
                        
                        const hasPendingApproval = hasStepRequiresInput || hasSendingInput || hasSendCommandInput;
                        
                        if (!hasPendingApproval) {
                            return { found: true, pending: false, count: 0, debug: { allTextSample: allText.substring(0, 500) } };
                        }
                        
                        // Extract the count if possible (for "X step requires input" pattern)
                        const match = allText.match(/(\\d+)\\s*step.*requires.*input/i);
                        const count = match ? parseInt(match[1]) : 1;
                        
                        // Look for approve/reject buttons
                        // Common patterns: "Run", "Accept", "Approve", "Yes", "Cancel", "Reject", "No"
                        const buttons = document.querySelectorAll('button, [role="button"], [class*="cursor-pointer"]');
                        let approveBtn = null;
                        let rejectBtn = null;
                        
                        const approveKeywords = ['run', 'accept', 'approve', 'yes', 'confirm', 'allow'];
                        const rejectKeywords = ['cancel', 'reject', 'no', 'deny', 'skip'];
                        
                        for (const btn of buttons) {
                            const text = (btn.innerText || btn.textContent || '').toLowerCase().trim();
                            if (text.length < 20) {
                                if (approveKeywords.some(k => text === k || text.includes(k))) {
                                    approveBtn = { text, found: true };
                                }
                                if (rejectKeywords.some(k => text === k || text.includes(k))) {
                                    rejectBtn = { text, found: true };
                                }
                            }
                        }
                        
                        return {
                            found: true,
                            pending: true,
                            count: count,
                            approveButton: approveBtn,
                            rejectButton: rejectBtn
                        };
                    })()
                `;

                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            contextId: ctx.id
                        });

                        if (result.result?.value?.found && result.result.value.pending) {
                            ws.close();
                            resolve(result.result.value);
                            return;
                        }
                    } catch (e) { }
                }

                ws.close();
                resolve({ pending: false, count: 0 });
            } catch (e) {
                ws.close();
                resolve({ pending: false, count: 0, error: e.message });
            }
        });

        ws.on('error', () => {
            resolve({ pending: false, count: 0, error: 'WebSocket error' });
        });
    });
}

/**
 * Respond to a pending approval (approve or reject)
 */
export async function respondToApproval(action) {
    const target = await findEditorTarget();
    if (!target) return { success: false, error: 'No editor target' };

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => {
                if (pending.has(id)) {
                    pending.delete(id);
                    rej(new Error('Timeout'));
                }
            }, 5000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 500));

                const isApprove = action === 'approve';
                const keywords = isApprove
                    ? ['run', 'accept', 'approve', 'yes', 'confirm', 'allow']
                    : ['cancel', 'reject', 'no', 'deny', 'skip'];

                const SCRIPT = `
                    (async function() {
                        const keywords = ${JSON.stringify(keywords)};
                        const isApprove = ${isApprove};
                        
                        // Find buttons with matching text
                        const buttons = document.querySelectorAll('button, [role="button"], [class*="cursor-pointer"]');
                        let targetBtn = null;
                        
                        for (const btn of buttons) {
                            const text = (btn.innerText || btn.textContent || '').toLowerCase().trim();
                            if (text.length < 20 && keywords.some(k => text === k || text.includes(k))) {
                                targetBtn = btn;
                                break;
                            }
                        }
                        
                        if (targetBtn) {
                            targetBtn.scrollIntoView({ block: 'center' });
                            await new Promise(r => setTimeout(r, 100));
                            targetBtn.click();
                            return { 
                                found: true, 
                                success: true, 
                                action: isApprove ? 'approved' : 'rejected',
                                buttonText: targetBtn.innerText 
                            };
                        }
                        
                        return { found: true, success: false, error: 'Button not found' };
                    })()
                `;

                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            awaitPromise: true,
                            contextId: ctx.id
                        });

                        if (result.result?.value?.found && result.result.value.success) {
                            ws.close();
                            resolve(result.result.value);
                            return;
                        }
                    } catch (e) { }
                }

                ws.close();
                resolve({ success: false, error: 'Could not find approval button' });
            } catch (e) {
                ws.close();
                resolve({ success: false, error: e.message });
            }
        });

        ws.on('error', () => {
            resolve({ success: false, error: 'WebSocket error' });
        });
    });
}

/**
 * Click an element in the Antigravity chat by XPath
 * Searches all execution contexts for #cascade, then clicks the element
 */
/**
 * Fill a text input/textarea identified by xpath with `text` (React-safe:
 * uses the native value setter + dispatches input/change), then optionally
 * click a submit element identified by `submitXpath`.
 * Used for the "Other (write your answer)" field in multiple-choice prompts.
 */
export async function fillAndSubmitByXPath(xpath, text, submitXpath = null) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);
        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => { if (pending.has(id)) { pending.delete(id); rej(new Error('Timeout')); } }, 4000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message)); else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 400));

                const SCRIPT = `(async () => {
                    const find = (xp) => document.evaluate(xp, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
                    try {
                        const el = find(${JSON.stringify(xpath)});
                        if (!el) return { found: false };
                        el.focus();
                        const proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        const setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                        setter.call(el, ${JSON.stringify(text)});
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                        await new Promise(r => setTimeout(r, 150));
                        ${submitXpath ? `const sb = find(${JSON.stringify(submitXpath)}); if (sb) sb.click();` : ''}
                        return { found: true, filled: true };
                    } catch(e) { return { found: false, error: e.message }; }
                })()`;

                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT, returnByValue: true, awaitPromise: true, contextId: ctx.id
                        });
                        const val = result.result?.value;
                        if (val?.found && val.filled) {
                            ws.close();
                            resolve({ success: true });
                            return;
                        }
                    } catch (e) { }
                }
                ws.close();
                resolve({ success: false, error: 'Input not found in any context' });
            } catch (e) {
                ws.close();
                resolve({ success: false, error: e.message });
            }
        });

        ws.on('error', () => resolve({ success: false, error: 'WebSocket error' }));
    });
}

export async function clickElementByXPath(xpath) {
    const target = await findEditorTarget();
    if (!target) throw new Error('No editor target found');

    return new Promise(async (resolve) => {
        const { default: WebSocket } = await import('ws');
        const ws = new WebSocket(target.webSocketDebuggerUrl);

        const contexts = [];
        let messageId = 1;
        const pending = new Map();

        const call = (method, params = {}) => new Promise((res, rej) => {
            const id = messageId++;
            pending.set(id, { resolve: res, reject: rej });
            ws.send(JSON.stringify({ id, method, params }));
            setTimeout(() => {
                if (pending.has(id)) { pending.delete(id); rej(new Error('Timeout')); }
            }, 4000);
        });

        ws.on('message', (msg) => {
            try {
                const data = JSON.parse(msg.toString());
                if (data.id && pending.has(data.id)) {
                    const { resolve, reject } = pending.get(data.id);
                    pending.delete(data.id);
                    if (data.error) reject(new Error(data.error.message));
                    else resolve(data.result);
                } else if (data.method === 'Runtime.executionContextCreated') {
                    contexts.push(data.params.context);
                }
            } catch (e) { }
        });

        ws.on('open', async () => {
            try {
                await call('Runtime.enable', {});
                await new Promise(r => setTimeout(r, 400));

                // NOTE: Antigravity 2.0 has no #cascade element, so we no longer
                // gate on it. We evaluate the xpath in every context and click in
                // whichever one actually contains the target element.
                const SCRIPT = `(() => {
                    try {
                        const el = document.evaluate(
                            ${JSON.stringify(xpath)},
                            document,
                            null,
                            XPathResult.FIRST_ORDERED_NODE_TYPE,
                            null
                        ).singleNodeValue;
                        if (!el) return { found: false };
                        el.scrollIntoView({ block: 'center' });
                        el.click();
                        return { found: true, clicked: true, tag: el.tagName, text: (el.innerText || '').slice(0, 60) };
                    } catch(e) {
                        return { found: false, error: e.message };
                    }
                })()`;

                for (const ctx of contexts) {
                    try {
                        const result = await call('Runtime.evaluate', {
                            expression: SCRIPT,
                            returnByValue: true,
                            contextId: ctx.id
                        });
                        const val = result.result?.value;
                        if (val?.found && val.clicked) {
                            ws.close();
                            resolve({ success: true, tag: val.tag, text: val.text });
                            return;
                        }
                    } catch (e) { }
                }

                ws.close();
                resolve({ success: false, error: 'Element not found in any context' });
            } catch (e) {
                ws.close();
                resolve({ success: false, error: e.message });
            }
        });

        ws.on('error', () => resolve({ success: false, error: 'WebSocket error' }));
    });
}

/**
 * Extract live model quota directly from Antigravity's own rendered UI via CDP
 * (Settings > Models & Usage or Model Selector > View Usage).
 * Zero extra tools required — works out-of-the-box on Antigravity v2.42+ Desktop App!
 *
 * @param {{ allowClick?: boolean }} [options]
 * @returns {Promise<{ available: boolean, items: Array, planName?: string, source?: string, debug?: object }>}
 */
async function __extractQuotaFromDOM(allowClick) {
    const sleep = (ms) => new Promise(r => setTimeout(r, ms));
    const origPath = location.pathname;
    let openedPopover = false;
    let openedSettings = false;

    function isVisible(el) {
        if (!el || el.nodeType !== 1) return false;
        const st = getComputedStyle(el);
        if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity) === 0) return false;
        const r = el.getBoundingClientRect();
        return r.width > 0 && r.height > 0;
    }

    function translateRefreshText(raw) {
        if (!raw) return null;
        let s = String(raw).trim();
        s = s.replace(/^.*?(?:refresh(?:es)?|resets?)\s+(?:in\s+)?/i, '');
        s = s.replace(/[.。]+$/, '').trim();
        s = s.replace(/(\d+)\s*days?\b/gi, '$1天')
             .replace(/(\d+)\s*hours?\b/gi, '$1小时')
             .replace(/(\d+)\s*minutes?\b/gi, '$1分钟')
             .replace(/(\d+)\s*mins?\b/gi, '$1分钟')
             .replace(/(\d+)\s*seconds?\b/gi, '$1秒')
             .replace(/\s*,\s*/g, ' ');
        return s.slice(0, 40) || null;
    }

    function parseQuotaFromRoot(root) {
        if (!root) return { items: [], planName: null };
        const items = [];
        const seen = new Set();

        const textAll = (root.innerText || '').replace(/\r/g, '');
        const planMatch = textAll.match(/(Google AI Ultra|Google AI Pro|Google AI Plus|Gemini Team Premium|Gemini Team Standard|Gemini Enterprise|Antigravity Starter Quota|Workspace Pay-As-You-Go)/i);
        const planName = planMatch ? planMatch[1] : null;

        const lines = textAll.split('\n').map(l => l.trim()).filter(Boolean);

        // Strategy 0 (Antigravity v2.42+ "Models & Usage" structured section parser):
        //   Group heading: "Gemini Models" / "Claude and GPT models" / "AI Credits"
        //   Bucket heading: "Weekly Limit Remaining" / "Five Hour Limit Remaining"
        //   Optional description: "You have used some of your weekly limit, it will fully refresh in 3 days, 20 hours."
        //   Percentage line: "17%" / "100%"
        let currentGroup = '';
        for (let i = 0; i < lines.length; i++) {
            const line = lines[i];
            if (/^gemini\s+models$/i.test(line)) { currentGroup = 'Gemini 模型'; continue; }
            if (/^claude\s+(?:and|&|\/)\s+gpt\s+models$/i.test(line)) { currentGroup = 'Claude / GPT'; continue; }
            if (/^(?:openai|gpt)\s+models$/i.test(line)) { currentGroup = 'GPT 模型'; continue; }
            if (/^claude\s+models$/i.test(line)) { currentGroup = 'Claude 模型'; continue; }
            if (/^[A-Za-z0-9\s/+&-]{3,35}\s+models$/i.test(line) && !/choose|use|pick|manage|enable/i.test(line)) {
                currentGroup = line;
                continue;
            }

            let bucketLabel = null;
            if (line.length <= 45 && !/^you(?:'ve|\s+have)\s+used/i.test(line)) {
                if (/weekly\s+limit/i.test(line) || /每周.*(?:限额|配额|额度)/.test(line)) {
                    bucketLabel = '每周配额';
                } else if (/(?:five[\s-]?hour|5[\s-]?hour|5h)\s+limit/i.test(line) || /5\s*小时.*(?:限额|配额|额度)/.test(line)) {
                    bucketLabel = '5小时配额';
                } else if (/daily\s+limit/i.test(line) || /每日.*(?:限额|配额|额度)/.test(line)) {
                    bucketLabel = '每日配额';
                }
            }
            if (!bucketLabel) continue;

            // Look ahead up to 3 lines for description + percentage
            let pct = null;
            let resetIn = null;
            let saysUsed = /(used|consumed|已用)/i.test(line) && !/(remaining|left|available|剩余)/i.test(line);
            for (let j = i; j <= Math.min(lines.length - 1, i + 3); j++) {
                const l = lines[j];
                if (j > i && l.length <= 45 && !/^you(?:'ve|\s+have)\s+used/i.test(l) && (/(?:weekly|five[\s-]?hour|5[\s-]?hour|daily)\s+limit/i.test(l) || /models$/i.test(l))) break;
                if (!resetIn && /(?:refresh|reset|重置)/i.test(l) && /\d+/.test(l)) {
                    resetIn = translateRefreshText(l);
                }
                const pm = l.match(/^(\d{1,3}(?:\.\d+)?)\s*%$/) || (j === i ? l.match(/(\d{1,3}(?:\.\d+)?)\s*%/) : null);
                if (pm && pct === null) {
                    pct = Math.round(parseFloat(pm[1]));
                    break;
                }
            }
            if (pct === null) continue;

            const remainingPercent = Math.max(0, Math.min(100, saysUsed ? 100 - pct : pct));
            const name = currentGroup ? `${currentGroup} · ${bucketLabel}` : bucketLabel;
            const key = name.toLowerCase();
            if (seen.has(key)) continue;
            seen.add(key);
            items.push({ name, remainingPercent, usedPercent: 100 - remainingPercent, resetIn });
        }

        if (items.length > 0) {
            return { items, planName };
        }

        const isQuotaLabel = (s) => /(gemini|neon|carbon|helium|hydrogen|argon|orchestrator|claude|opus|sonnet|haiku|gpt|openai|5[\s-]?hour|5h|weekly|daily|ai credit|credit|quota|limit|usage|model|模型|5小时|每周|本周|积分|配额|用量|额度)/i.test(s);

        // Strategy 1: ARIA progressbar / <progress> elements inside usage cards
        const bars = [...root.querySelectorAll('[role="progressbar"], progress')].filter(isVisible);
        for (const bar of bars) {
            let card = bar.parentElement;
            for (let i = 0; i < 6 && card && card !== root; i++) {
                const t = (card.innerText || '').trim();
                if (t.length >= 6 && t.length <= 500 && (/\d+\s*%/.test(t) || isQuotaLabel(t))) break;
                card = card.parentElement;
            }
            if (!card) continue;
            const cardText = (card.innerText || '').replace(/\r/g, '');
            const cLines = cardText.split('\n').map(l => l.trim()).filter(Boolean);
            if (cLines.length === 0) continue;

            let pct = null;
            const vNow = parseFloat(bar.getAttribute('aria-valuenow') ?? bar.getAttribute('value'));
            const vMax = parseFloat(bar.getAttribute('aria-valuemax') ?? bar.getAttribute('max') ?? '100');
            if (!Number.isNaN(vNow) && vMax > 0) {
                pct = Math.round((vNow / vMax) * 100);
            }
            const pctMatch = cardText.match(/(\d{1,3}(?:\.\d+)?)\s*%/);
            if (pct === null && pctMatch) pct = Math.round(parseFloat(pctMatch[1]));
            if (pct === null) continue;

            const saysUsed = /(used|consumed|已用|已使用)/i.test(cardText) && !/(remaining|left|available|剩余|可用)/i.test(cardText);
            const remainingPercent = Math.max(0, Math.min(100, saysUsed ? 100 - pct : pct));

            const resetLine = cLines.find(l => /(?:refresh|reset|重置)/i.test(l) && /\d+/.test(l));
            const resetIn = resetLine ? translateRefreshText(resetLine) : null;

            const labelLine = cLines.find(l => isQuotaLabel(l) && !/^\d+\s*%/.test(l) && !/^you have used/i.test(l) && !/^resets?/i.test(l))
                || cLines.find(l => !/^\d+\s*%/.test(l) && l.length < 60)
                || '模型配额';
            const name = labelLine.replace(/\s*\d{1,3}%\s*.*$/, '').trim().slice(0, 60);
            const key = name.toLowerCase();
            if (!name || seen.has(key)) continue;
            seen.add(key);
            items.push({ name, remainingPercent, usedPercent: 100 - remainingPercent, resetIn });
        }

        // Strategy 2: Line-window text parser (fallback for custom CSS bars)
        if (items.length === 0) {
            for (let i = 0; i < lines.length; i++) {
                const line = lines[i];
                const pm = line.match(/(\d{1,3}(?:\.\d+)?)\s*%/);
                if (!pm) continue;
                const win = lines.slice(Math.max(0, i - 2), Math.min(lines.length, i + 3)).join(' | ');
                if (!isQuotaLabel(win)) continue;

                const rawPct = Math.round(parseFloat(pm[1]));
                const saysUsed = /(used|consumed|已用|已使用)/i.test(win) && !/(remaining|left|available|剩余|可用)/i.test(win);
                const remainingPercent = Math.max(0, Math.min(100, saysUsed ? 100 - rawPct : rawPct));

                let name = line.replace(/\d{1,3}(?:\.\d+)?\s*%.*$/, '').trim();
                if (!name || !isQuotaLabel(name)) {
                    for (let j = i - 1; j >= Math.max(0, i - 2); j--) {
                        if (isQuotaLabel(lines[j]) && !/^\d+\s*%/.test(lines[j]) && !/^you have used/i.test(lines[j])) { name = lines[j]; break; }
                    }
                }
                name = (name || '模型配额').replace(/\s+/g, ' ').trim().slice(0, 60);
                const resetLine = lines.slice(Math.max(0, i - 2), Math.min(lines.length, i + 2)).find(l => /(?:refresh|reset|重置)/i.test(l) && /\d+/.test(l));
                const resetIn = resetLine ? translateRefreshText(resetLine) : null;
                const key = name.toLowerCase();
                if (seen.has(key)) continue;
                seen.add(key);
                items.push({ name, remainingPercent, usedPercent: 100 - remainingPercent, resetIn });
            }
        }

        return { items, planName };
    }

    const debug = { steps: [] };
    try {
        // 1. Passive check on currently visible dialogs / settings views (0 clicks)
        const activeModal = document.querySelector('[role="dialog"], [data-testid*="usage"], [data-testid*="settings"]');
        if (activeModal && isVisible(activeModal)) {
            const passive = parseQuotaFromRoot(activeModal);
            if (passive.items.length > 0) {
                debug.steps.push('passive_modal_hit');
                return { available: true, ...passive, source: 'cdp_ui_passive', debug };
            }
        }

        if (!allowClick) {
            return { available: false, items: [], debug: { reason: 'passive_only_no_modal' } };
        }

        // 2. Active peek Path A (Fastest & most reliable on v2.42+): Sidebar Settings -> Models & Usage
        const settingsBtn = document.querySelector('a[href*="settings"], button[aria-label*="Settings" i], button[aria-label*="设置"], [data-testid*="settings-button"]')
            || [...document.querySelectorAll('button, a')].find(el => isVisible(el) && /^(settings|设置|account|账户|usage|用量)$/i.test((el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '').trim()));

        if (settingsBtn && isVisible(settingsBtn)) {
            debug.steps.push('click_settings:' + (settingsBtn.innerText || settingsBtn.getAttribute('aria-label') || '').trim());
            settingsBtn.click();
            openedSettings = true;
            await sleep(550);

            const modelsTab = [...document.querySelectorAll('button, a, [role="tab"], [role="menuitem"], [role="option"], li')].find(el =>
                isVisible(el) && /(models\s*&\s*usage|模型与用量|usage|quota|用量|额度)/i.test((el.innerText || '').trim())
                && (el.innerText || '').trim().length < 40
            );
            if (modelsTab) {
                debug.steps.push('click_tab:' + (modelsTab.innerText || '').trim());
                modelsTab.click();
                await sleep(750);
            }

            const settingsRoot = [...document.querySelectorAll('[role="dialog"], main')]
                .filter(isVisible)
                .sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0] || document.body;
            const parsed = parseQuotaFromRoot(settingsRoot);
            if (parsed.items.length > 0) {
                return { available: true, ...parsed, source: 'cdp_ui_settings', debug };
            }
            debug.settingsTextSample = (settingsRoot.innerText || '').slice(0, 500);
        }

        // 3. Active peek Path B (Fallback): Model Selector -> View Usage
        const modelBtn = document.querySelector('[aria-label^="Select model, current:"]')
            || [...document.querySelectorAll('button')].find(b => isVisible(b) && /(gemini|neon|carbon|helium|hydrogen|claude|orchestrator)/i.test(b.innerText || '') && (b.innerText || '').length < 60);

        if (modelBtn && isVisible(modelBtn)) {
            debug.steps.push('click_model_selector');
            modelBtn.click();
            openedPopover = true;
            await sleep(450);

            const pop = [...document.querySelectorAll('[role="menu"], [role="listbox"], [role="dialog"], [data-radix-popper-content-wrapper]')]
                .filter(isVisible)
                .sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0];

            if (pop) {
                const viewUsageBtn = [...pop.querySelectorAll('button, a, [role="menuitem"]')].find(el =>
                    isVisible(el) && /(view usage|models\s*&\s*usage|usage|quota|查看用量|用量|额度)/i.test((el.innerText || el.getAttribute('aria-label') || '').trim())
                );
                if (viewUsageBtn) {
                    debug.steps.push('click_view_usage');
                    viewUsageBtn.click();
                    openedSettings = true;
                    await sleep(850);
                    const usageView = [...document.querySelectorAll('[role="dialog"], main, [data-testid*="settings"], [data-testid*="usage"]')]
                        .filter(isVisible)
                        .sort((a, b) => (b.innerText || '').length - (a.innerText || '').length)[0] || document.body;
                    const parsed = parseQuotaFromRoot(usageView);
                    if (parsed.items.length > 0) {
                        return { available: true, ...parsed, source: 'cdp_ui_usage_panel', debug };
                    }
                }
                const fromPop = parseQuotaFromRoot(pop);
                if (fromPop.items.length > 0) {
                    return { available: true, ...fromPop, source: 'cdp_ui_model_popover', debug };
                }
            }
        }

        return { available: false, items: [], debug };
    } finally {
        // Always restore the desktop UI back to the user's conversation!
        if (openedPopover || openedSettings) {
            try {
                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
                await sleep(150);
                const closeBtn = document.querySelector('[role="dialog"] button[aria-label*="Close" i], [role="dialog"] button[aria-label*="关闭"]');
                if (closeBtn && isVisible(closeBtn)) closeBtn.click();
                await sleep(150);
                if (location.pathname !== origPath) {
                    history.back();
                }
            } catch {}
        }
    }
}

export async function extractQuotaFromUI({ allowClick = true } = {}) {
    return withCdpLock(async () => {
        const target = await findEditorTarget();
        if (!target) return { available: false, items: [], debug: { reason: 'no_cdp_target' } };

        const client = await connectToTarget(target);
        try {
            const expression = `(${__extractQuotaFromDOM.toString()})(${JSON.stringify(Boolean(allowClick))})`;
            const res = await client.send('Runtime.evaluate', {
                expression,
                returnByValue: true,
                awaitPromise: true,
            }, 15000);

            if (res?.exceptionDetails) {
                const errText = res.exceptionDetails.exception?.description || res.exceptionDetails.text || 'eval_exception';
                return { available: false, items: [], debug: { reason: 'eval_exception', error: errText } };
            }
            return res?.result?.value || { available: false, items: [], debug: { reason: 'empty_eval' } };
        } catch (e) {
            return { available: false, items: [], debug: { reason: 'cdp_error', error: e.message } };
        } finally {
            client.close();
        }
    });
}
