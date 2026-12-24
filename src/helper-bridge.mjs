/**
 * Helper Bridge — Node side of the localhost link to desktop-helper.exe.
 *
 * The Rust helper does whole-desktop capture (scrap) and input injection
 * (enigo). Node is a thin relay: it connects to the helper's localhost
 * WebSocket, forwards binary frames to the phone's existing frame stream, and
 * forwards JSON input commands the phone triggers.
 *
 *   helper -> Node : BINARY  = JPEG frames        (re-emitted as 'frame')
 *   helper -> Node : TEXT    = events (hello, ...) (parsed: geometry, pairing)
 *   Node   -> helper: TEXT   = InputCommand JSON   (sendInput)
 *
 * Connection is resilient: Node reconnects with backoff, so startup order with
 * the helper never matters (whoever is up first waits for the other).
 */

import { WebSocket } from 'ws';
import { EventEmitter } from 'events';

const HELPER_PORT = Number(process.env.HELPER_PORT || process.env.RUSTDESK_HELPER_PORT) || 47632;
const HELPER_URL = `ws://127.0.0.1:${HELPER_PORT}`;

export const helperEvents = new EventEmitter();

let ws = null;
let connected = false;
let backoff = 500;
const MAX_BACKOFF = 10000;

let geometry = { width: 0, height: 0, monitor: 0 };
let monitors = [];
let pairingCode = null;
let elevated = false;
let keepAwake = true;
let cursorFree = false;
let detectedGame = null;
let helperVersion = null;
let encoderName = null;
let latestFrame = null; // last JPEG Buffer, for instant first paint on idle desktops
let latestH264Key = null; // last tagged H.264 IDR keyframe packet
let lastKeyReqAt = 0;

// Outbound queue for keystroke/text commands that arrive while the helper WS is
// mid-reconnect (backoff up to 10 s). Without this, typing "sometimes does
// nothing" because the command is silently dropped during the gap. We queue ONLY
// text/key (the input field): they're order- but not time-sensitive, so flushing
// them a moment late is correct. Mouse move/button/scroll are position- and
// time-sensitive, so we never replay stale ones — they're dropped if offline.
const QUEUEABLE = new Set(['text', 'key']);
const PENDING_TTL_MS = 8000;
const PENDING_MAX = 50;
let pending = []; // [{ cmd, at }]

function flushPending() {
    if (!connected || !ws || pending.length === 0) return;
    const now = Date.now();
    const due = pending.filter((p) => now - p.at <= PENDING_TTL_MS);
    pending = [];
    for (const p of due) {
        try { ws.send(JSON.stringify(p.cmd)); } catch (e) { /* dropped on send error */ }
    }
}

function connect() {
    ws = new WebSocket(HELPER_URL);

    ws.on('open', () => {
        connected = true;
        backoff = 500;
        try { ws._socket?.setNoDelay?.(true); } catch { /* ignore */ }
        console.log(`🖥️  Connected to desktop-helper at ${HELPER_URL}`);
        helperEvents.emit('status', { connected: true });
        flushPending(); // deliver keystrokes typed during the reconnect gap
    });

    ws.on('message', (data, isBinary) => {
        if (isBinary) {
            // Frames are tagged: 0x4A 'J' = JPEG, 0x48 'H' = H.264 access unit.
            // Keep latestFrame as the most recent JPEG so /api/screen/live.jpg (web
            // thumbnail) stays valid even while the phone is on the H.264 stream.
            if (data.length > 0 && data[0] === 0x4A) {
                latestFrame = data.subarray(1);
            } else if (data.length > 1 && (data[0] === 0x48 || data[0] === 0x49) && data[1] === 1) {
                latestH264Key = data;
            }
            // Forward the full tagged buffer to phone clients (they demux it).
            helperEvents.emit('frame', data);
        } else {
            try {
                const msg = JSON.parse(data.toString());
                if (msg.event === 'hello') {
                    geometry = { width: msg.width, height: msg.height, monitor: msg.monitor };
                    if (Array.isArray(msg.monitors)) {
                        monitors = msg.monitors;
                    }
                    pairingCode = msg.pairing_code ?? null;
                    elevated = Boolean(msg.elevated);
                    if (typeof msg.keep_awake === 'boolean') keepAwake = msg.keep_awake;
                    if (typeof msg.version === 'string') helperVersion = msg.version;
                    if (typeof msg.encoder === 'string') encoderName = msg.encoder;
                    helperEvents.emit('hello', { geometry, monitors, pairingCode, elevated, keepAwake, version: helperVersion, encoder: encoderName });
                    console.log(`🖥️  Helper v${helperVersion || '1.x'} capture ${geometry.width}x${geometry.height} (monitor #${geometry.monitor}, total ${monitors.length || 1}, elevated=${elevated}, encoder=${encoderName || 'jpeg'})`);
                } else if (msg.event === 'cursorMode') {
                    cursorFree = Boolean(msg.free);
                    helperEvents.emit('cursor_mode', { free: cursorFree });
                } else if (msg.event === 'gameDetected' && typeof msg.profile === 'string') {
                    detectedGame = msg.profile;
                    helperEvents.emit('game_detected', { profile: detectedGame });
                }
            } catch (e) { /* ignore malformed control msg */ }
        }
    });

    const reconnect = () => {
        if (connected) console.log('🖥️  desktop-helper disconnected; reconnecting…');
        connected = false;
        helperEvents.emit('status', { connected: false });
        ws = null;
        setTimeout(connect, backoff);
        backoff = Math.min(backoff * 2, MAX_BACKOFF);
    };

    ws.on('close', reconnect);
    ws.on('error', () => { try { ws.close(); } catch (e) {} });
}

/** Start the reconnecting connection to the helper. */
export function start() {
    if (ws) return;
    connect();
}

/**
 * Forward an InputCommand to the helper.
 * Returns true if the command was sent or queued for imminent delivery, false if
 * it was dropped (helper offline and the command is not queueable). Callers can
 * surface `false` instead of pretending the input landed.
 */
export function sendInput(cmd) {
    if (connected && ws) {
        try {
            ws.send(JSON.stringify(cmd));
            return true;
        } catch (e) {
            // fall through to queue attempt below
        }
    }
    // Offline (or send failed): queue keystrokes/text so a brief helper
    // reconnect doesn't silently swallow what the user typed.
    if (cmd && QUEUEABLE.has(cmd.type)) {
        pending.push({ cmd, at: Date.now() });
        if (pending.length > PENDING_MAX) pending.shift();
        return true;
    }
    return false;
}

/**
 * Press-and-release a key with optional modifiers (chip row, Phase 4).
 * Returns true if both events were sent or queued.
 */
export function sendKeyPress(key, mods = {}) {
    const base = { type: 'key', key, ctrl: !!mods.ctrl, alt: !!mods.alt, shift: !!mods.shift, meta: !!mods.meta };
    const a = sendInput({ ...base, down: true });
    const b = sendInput({ ...base, down: false });
    return a && b;
}

export function selectMonitor(index) {
    const idx = Math.max(0, Math.floor(Number(index) || 0));
    const ok = sendInput({ type: 'monitor', index: idx });
    if (ok) geometry = { ...geometry, monitor: idx };
    return ok;
}

export function setKeepAwake(enabled) {
    const on = Boolean(enabled);
    const ok = sendInput({ type: 'keep_awake', enabled: on });
    if (ok) keepAwake = on;
    return ok;
}

export function setVideoConfig({ codec = 'jpeg', fps, bitrateKbps, maxW } = {}) {
    const cmd = { type: 'video', codec: codec === 'h264' ? 'h264' : 'jpeg' };
    if (Number.isFinite(Number(fps))) cmd.fps = Math.round(Number(fps));
    if (Number.isFinite(Number(bitrateKbps))) cmd.bitrate_kbps = Math.round(Number(bitrateKbps));
    if (Number.isFinite(Number(maxW))) cmd.max_w = Math.round(Number(maxW));
    return sendInput(cmd);
}

export function requestKeyframe() {
    const now = Date.now();
    if (now - lastKeyReqAt < 400) return false;
    lastKeyReqAt = now;
    return sendInput({ type: 'keyframe' });
}

export function setWatching(active) {
    return sendInput({ type: 'watch', active: Boolean(active) });
}

export function isConnected() { return connected; }
export function isElevated() { return elevated; }
export function isKeepAwake() { return keepAwake; }
export function isCursorFree() { return cursorFree; }
export function getDetectedGame() { return detectedGame; }
export function getHelperVersion() { return helperVersion; }
export function getEncoderName() { return encoderName; }
export function getGeometry() { return geometry; }
export function getMonitors() { return monitors; }
export function getPairingCode() { return pairingCode; }
export function getLatestFrame() { return latestFrame; }
export function getLatestH264Key() { return latestH264Key; }
