/**
 * Quota Service — 3-Tier Auto-Fallback Quota Engine for Antigravity (v2.42+ & Legacy)
 *
 * Tier 1 (Best / Silent): Official `agy usage --json` CLI (v1.5.22+) if installed
 * Tier 2 (Zero-Config for v2.42+ Desktop App): Direct CDP UI readout from
 *         Antigravity's own Models & Usage / Model Selector panel (auto-restores UI,
 *         cached 3 min, never clicks during background ticks!)
 * Tier 3 (Legacy IDE / older versions): Language Server `GetUserStatus` via
 *         ANTIGRAVITY_LS_ADDRESS or `--csrf_token` process discovery
 */

import https from 'https';
import http from 'http';
import { exec, execFile } from 'child_process';
import { promisify } from 'util';
import { existsSync } from 'fs';
import { join } from 'path';
import { homedir } from 'os';
import * as CDP from './cdp-client.mjs';

const execAsync = promisify(exec);
const execFileAsync = promisify(execFile);

const GET_USER_STATUS_PATH = '/exa.language_server_pb.LanguageServerService/GetUserStatus';
const GET_COMMAND_MODEL_CONFIGS_PATH = '/exa.language_server_pb.LanguageServerService/GetCommandModelConfigs';

const THRESHOLDS = {
    WARNING: 30,
    CRITICAL: 10
};

// Caches
let cachedQuota = null;
let lastFetch = 0;
const CACHE_TTL = 25000;          // 25s for silent CLI / LS sources
const CDP_UI_CACHE_TTL = 180000;  // 3 min for CDP UI peek (keeps desktop undisturbed)

// Stale fallback kept up to 30 minutes so transient network/CDP hiccups never blank the UI
let lastGoodQuota = null;
let lastGoodAt = 0;
const STALE_MAX_AGE = 30 * 60 * 1000;

let cachedConnection = null;
let lastConnectionCheck = 0;
const CONNECTION_CACHE_TTL = 120000;

// In-flight deduplication
let inflightQuota = null;
let inflightDiscovery = null;
let bgTimer = null;

// Diagnostics & raw payload (for /api/quota/raw and /api/quota/diag)
let lastRawUserStatus = null;
let lastDiag = { stage: 'init', updatedAt: null };
export function getRawUserStatus() { return lastRawUserStatus; }
export function getDiagnostics() { return lastDiag; }

// ============================================================================
// Shared formatting & normalization helpers
// ============================================================================

function getStatus(remainingPercent) {
    if (remainingPercent <= 0) return 'exhausted';
    if (remainingPercent <= THRESHOLDS.CRITICAL) return 'danger';
    if (remainingPercent <= THRESHOLDS.WARNING) return 'warning';
    return 'healthy';
}

function parseTimestampMs(raw) {
    if (!raw) return null;
    if (typeof raw === 'number') return raw < 1e12 ? raw * 1000 : raw;
    if (typeof raw === 'string') {
        const asNum = Number(raw);
        if (!Number.isNaN(asNum) && /^\d+(\.\d+)?$/.test(raw.trim())) {
            return asNum < 1e12 ? asNum * 1000 : asNum;
        }
        const t = Date.parse(raw);
        return Number.isNaN(t) ? null : t;
    }
    if (typeof raw === 'object' && raw.seconds != null) {
        const secs = Number(raw.seconds);
        const nanos = Number(raw.nanos || 0);
        if (!Number.isNaN(secs)) return secs * 1000 + Math.floor(nanos / 1e6);
    }
    return null;
}

function formatDurationSeconds(secs) {
    if (secs == null || !Number.isFinite(Number(secs))) return null;
    const total = Math.max(0, Math.floor(Number(secs)));
    if (total <= 60) return '即将重置';
    const days = Math.floor(total / 86400);
    const hours = Math.floor((total % 86400) / 3600);
    const minutes = Math.floor((total % 3600) / 60);
    if (days > 0) return `${days}天 ${hours}小时`;
    if (hours > 0) return `${hours}小时 ${minutes}分钟`;
    return `${minutes}分钟`;
}

function formatResetTime(resetAtMs) {
    if (!resetAtMs) return null;
    const resetAt = typeof resetAtMs === 'string' ? parseInt(resetAtMs, 10) : resetAtMs;
    const diffSec = Math.floor((resetAt - Date.now()) / 1000);
    if (diffSec <= 0) return '即将重置';
    return formatDurationSeconds(diffSec);
}

const MODEL_NAMES = {
    'MODEL_GEMINI_4_NEON': 'Gemini Neon',
    'MODEL_GEMINI_4_CARBON': 'Gemini Carbon',
    'MODEL_GEMINI_4_HYDROGEN': 'Gemini Hydrogen',
    'MODEL_GEMINI_4_ARGON': 'Gemini Argon',
    'MODEL_GEMINI_HELIUM': 'Gemini Helium',
    'MODEL_ORCHESTRATOR': 'Orchestrator',
    'MODEL_CLAUDE_5_5_SONNET': 'Claude Sonnet 5.5',
    'MODEL_CLAUDE_5_5_SONNET_THINKING': 'Claude Sonnet 5.5 (Thinking)',
    'MODEL_CLAUDE_5_5_OPUS': 'Claude Opus 5.5',
    'MODEL_CLAUDE_5_5_OPUS_THINKING': 'Claude Opus 5.5 (Thinking)',
    'MODEL_PLACEHOLDER_M12': 'Claude Opus 4.6',
    'MODEL_CLAUDE_4_5_SONNET': 'Claude Sonnet 4.6',
    'MODEL_CLAUDE_4_5_SONNET_THINKING': 'Claude Sonnet 4.6 Thinking',
    'MODEL_PLACEHOLDER_M18': 'Gemini 3 Flash',
    'MODEL_PLACEHOLDER_M7': 'Gemini 3.1 Pro High',
    'MODEL_PLACEHOLDER_M8': 'Gemini 3.1 Pro Low',
    'MODEL_PLACEHOLDER_M9': 'Gemini 3.1 Pro Image',
    'MODEL_OPENAI_GPT_OSS_120B_MEDIUM': 'GPT-OSS 120B'
};

function getDisplayName(modelId) {
    return MODEL_NAMES[modelId] || String(modelId || 'Unknown').replace(/^MODEL_/, '').replace(/_/g, ' ');
}

function buildQuotaResult(models, { source, plan = null } = {}) {
    const resets = models.map(m => m.resetAt).filter(Boolean);
    const soonestReset = resets.length ? Math.min(...resets) : null;
    const peakUsed = models.length ? Math.max(...models.map(m => m.usedPercent ?? (100 - (m.remainingPercent ?? 100)))) : 0;
    const firstResetText = soonestReset ? formatResetTime(soonestReset) : (models.find(m => m.resetIn)?.resetIn || null);
    return {
        available: true,
        source,
        models,
        weekly: {
            usedPercent: peakUsed,
            resetAt: soonestReset,
            resetIn: firstResetText,
        },
        ...(plan ? { plan } : {}),
        fetchedAt: new Date().toISOString()
    };
}

// ============================================================================
// TIER 1: Official Antigravity CLI (`agy usage --json`)
// ============================================================================

function findAgyBinary() {
    const candidates = [
        process.env.AGY_BIN,
        process.env.LOCALAPPDATA ? join(process.env.LOCALAPPDATA, 'agy', 'bin', 'agy.exe') : null,
        process.env.LOCALAPPDATA ? join(process.env.LOCALAPPDATA, 'agy', 'bin', 'agy.cmd') : null,
        join(homedir(), '.local', 'bin', 'agy'),
        join(homedir(), '.local', 'bin', 'agy.exe'),
    ].filter(Boolean);

    for (const p of candidates) {
        if (existsSync(p)) return p;
    }
    return 'agy'; // fallback to PATH
}

function parseAgyUsageJson(json) {
    const models = [];
    const seen = new Set();

    // Shape 1: statusline/CLI `quota` bucket map: { "gemini_5h": { remaining_fraction, reset_time, reset_in_seconds } }
    const bucketMap = json?.quota || json?.quotas || json?.buckets;
    if (bucketMap && typeof bucketMap === 'object' && !Array.isArray(bucketMap)) {
        for (const [bucketId, info] of Object.entries(bucketMap)) {
            if (!info || typeof info !== 'object') continue;
            const rawFrac = info.remaining_fraction ?? info.remainingFraction;
            const rawPct = info.remaining_percentage ?? info.remainingPercentage;
            const rawUsed = info.used_percentage ?? info.usedPercentage;
            let remainingPercent = 100;
            if (typeof rawFrac === 'number' && Number.isFinite(rawFrac)) {
                remainingPercent = Math.round(rawFrac * 100);
            } else if (typeof rawPct === 'number' && Number.isFinite(rawPct)) {
                remainingPercent = Math.round(rawPct <= 1 && rawPct > 0 ? rawPct * 100 : rawPct);
            } else if (typeof rawUsed === 'number' && Number.isFinite(rawUsed)) {
                remainingPercent = Math.round(100 - (rawUsed <= 1 && rawUsed > 0 ? rawUsed * 100 : rawUsed));
            } else if (info.reset_time || info.reset_in_seconds) {
                remainingPercent = 0;
            }
            remainingPercent = Math.max(0, Math.min(100, remainingPercent));
            const resetAt = parseTimestampMs(info.reset_time ?? info.resetTime ?? info.reset_at ?? info.resetAt);
            const resetIn = info.reset_in_seconds != null
                ? formatDurationSeconds(info.reset_in_seconds)
                : formatResetTime(resetAt);
            const name = info.label || info.name || getDisplayName(bucketId);
            if (seen.has(name)) continue;
            seen.add(name);
            models.push({
                id: bucketId,
                name,
                remaining: remainingPercent,
                limit: 100,
                remainingPercent,
                usedPercent: 100 - remainingPercent,
                resetAt,
                resetIn,
                status: getStatus(remainingPercent)
            });
        }
    }

    // Shape 2: Arrays / nested model configs (reuse recursive parser)
    if (models.length === 0) {
        return parseQuotaResponse(json);
    }
    return models;
}

let agyUsageUnsupported = false;

async function fetchQuotaViaAgyCli() {
    if (agyUsageUnsupported) return null;
    const bin = findAgyBinary();
    try {
        const { stdout } = await execFileAsync(bin, ['usage', '--json'], {
            timeout: 15000,
            windowsHide: true,
            maxBuffer: 1024 * 1024,
        });
        const trimmed = (stdout || '').trim();
        if (!trimmed) return null;

        let parsedJson = null;
        try {
            const start = Math.min(
                trimmed.indexOf('{') >= 0 ? trimmed.indexOf('{') : Infinity,
                trimmed.indexOf('[') >= 0 ? trimmed.indexOf('[') : Infinity
            );
            if (Number.isFinite(start)) parsedJson = JSON.parse(trimmed.slice(start));
        } catch { /* fall through to text parse */ }

        if (parsedJson) {
            lastRawUserStatus = parsedJson;
            const models = parseAgyUsageJson(parsedJson);
            if (models.length > 0) {
                lastDiag = { stage: 'ok_agy_cli', bin, models: models.length, updatedAt: new Date().toISOString() };
                return buildQuotaResult(models, { source: 'agy_cli', plan: parsePlanSummary(parsedJson) });
            }
        }
        return null;
    } catch (e) {
        const msg = `${e.message || ''} ${e.stderr || ''}`;
        if (e.code === 'ENOENT' || /unexpected argument|unknown (?:command|subcommand)/i.test(msg)) {
            // CLI not installed or this build of agy doesn't ship `usage` subcommand — skip silently
            agyUsageUnsupported = true;
        } else {
            console.log('[QuotaService] agy usage --json failed:', e.message);
        }
        return null;
    }
}

// ============================================================================
// TIER 2: CDP Direct UI Readout (Zero extra installs — works on v2.42+ App!)
// ============================================================================

async function fetchQuotaViaCdpUi({ allowClick = true } = {}) {
    try {
        const ui = await CDP.extractQuotaFromUI({ allowClick });
        if (ui?.available && Array.isArray(ui.items) && ui.items.length > 0) {
            const models = ui.items.map((item, idx) => ({
                id: `UI_QUOTA_${idx}`,
                name: item.name || '模型配额',
                remaining: item.remainingPercent,
                limit: 100,
                remainingPercent: item.remainingPercent,
                usedPercent: item.usedPercent ?? (100 - item.remainingPercent),
                resetAt: null,
                resetIn: item.resetIn || null,
                status: getStatus(item.remainingPercent),
            }));
            lastRawUserStatus = ui;
            lastDiag = { stage: 'ok_cdp_ui', source: ui.source, models: models.length, debug: ui.debug, updatedAt: new Date().toISOString() };
            return buildQuotaResult(models, {
                source: ui.source || 'cdp_ui',
                plan: ui.planName ? { planName: ui.planName } : null,
            });
        }
        if (allowClick) {
            lastDiag = { stage: 'cdp_ui_empty', debug: ui?.debug || null, updatedAt: new Date().toISOString() };
        }
        return null;
    } catch (e) {
        console.log('[QuotaService] CDP UI quota readout failed:', e.message);
        return null;
    }
}

// ============================================================================
// TIER 3: Legacy Language Server (`GetUserStatus` via --csrf_token / env)
// ============================================================================

async function getAllListeningPortsByPid(targetPids) {
    const pidSet = new Set(targetPids.map(Number));
    const map = new Map();
    for (const pid of pidSet) map.set(pid, new Set());

    try {
        const { stdout } = await execAsync('netstat -ano -p TCP', { timeout: 5000, maxBuffer: 2 * 1024 * 1024 });
        for (const line of stdout.split(/\r?\n/)) {
            if (!/(LISTENING|侦听|0\.0\.0\.0:0|\[::\]:0)/i.test(line)) continue;
            const m = line.match(/^\s*TCP\s+\S+:(\d+)\s+\S+\s+\S+\s+(\d+)\s*$/i);
            if (!m) continue;
            const port = parseInt(m[1], 10);
            const pid = parseInt(m[2], 10);
            if (pidSet.has(pid) && port > 0 && port <= 65535) map.get(pid).add(port);
        }
    } catch { /* fallback below */ }

    for (const pid of pidSet) {
        if (map.get(pid).size === 0) {
            try {
                const cmd = `powershell -NoProfile -NonInteractive -Command "$p = Get-NetTCPConnection -State Listen -OwningProcess ${pid} -ErrorAction SilentlyContinue | Select-Object -ExpandProperty LocalPort; if ($p) { $p | Sort-Object -Unique }"`;
                const { stdout } = await execAsync(cmd, { timeout: 6000 });
                for (const s of (stdout.match(/\b\d{1,5}\b/g) || [])) {
                    const port = parseInt(s, 10);
                    if (port > 0 && port <= 65535) map.get(pid).add(port);
                }
            } catch { /* ignore */ }
        }
    }

    const result = new Map();
    for (const [pid, set] of map.entries()) result.set(pid, [...set].sort((a, b) => b - a));
    return result;
}

function extractCmdlinePorts(cmdLine) {
    const ports = [];
    const re = /--(?:https_server_port|http_server_port|server_port|extension_server_port|lsp_port|port)[=\s]+(\d{2,5})/gi;
    let m;
    while ((m = re.exec(cmdLine)) !== null) {
        const p = parseInt(m[1], 10);
        if (p > 0 && p <= 65535) ports.push(p);
    }
    return ports;
}

function probePortProto(port, token, isHttps, hostname = '127.0.0.1') {
    return new Promise((resolve) => {
        const proto = isHttps ? https : http;
        const data = JSON.stringify({ metadata: { ideName: 'antigravity', extensionName: 'antigravity', locale: 'en' } });
        const options = {
            hostname,
            port,
            path: GET_USER_STATUS_PATH,
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'Content-Length': Buffer.byteLength(data),
                'Connect-Protocol-Version': '1',
                'X-Codeium-Csrf-Token': token,
                'x-antigravity-csrf-token': token
            },
            rejectUnauthorized: false,
            timeout: 8000
        };
        const req = proto.request(options, (res) => {
            let body = '';
            res.on('data', chunk => { body += chunk; });
            res.on('end', () => {
                if (res.statusCode !== 200) return resolve({ ok: false, port, isHttps, statusCode: res.statusCode });
                try {
                    const json = JSON.parse(body);
                    const models = parseQuotaResponse(json);
                    const plan = parsePlanSummary(json);
                    const score = (models.length > 0 ? 100 + models.length : (plan ? 40 : 10));
                    resolve({ ok: true, hostname, port, isHttps, score, response: json, models, statusCode: 200 });
                } catch {
                    resolve({ ok: false, port, isHttps, statusCode: 200, parseErr: true });
                }
            });
        });
        req.on('error', () => resolve(null));
        req.on('timeout', () => { req.destroy(); resolve({ ok: false, port, isHttps, timedOut: true }); });
        req.write(data);
        req.end();
    });
}

async function findLanguageServer(forceRescan = false) {
    if (!forceRescan && cachedConnection && Date.now() - lastConnectionCheck < CONNECTION_CACHE_TTL) {
        return cachedConnection;
    }
    if (inflightDiscovery) return inflightDiscovery;

    inflightDiscovery = (async () => {
        try {
            if (process.env.ANTIGRAVITY_LS_ADDRESS && process.env.ANTIGRAVITY_CSRF_TOKEN) {
                const [envHost, envPortStr] = process.env.ANTIGRAVITY_LS_ADDRESS.split(':');
                const envPort = parseInt(envPortStr, 10);
                if (envPort > 0) {
                    const envResults = (await Promise.all([
                        probePortProto(envPort, process.env.ANTIGRAVITY_CSRF_TOKEN, false, envHost || '127.0.0.1'),
                        probePortProto(envPort, process.env.ANTIGRAVITY_CSRF_TOKEN, true, envHost || '127.0.0.1'),
                    ])).filter(r => r && r.ok);
                    if (envResults.length > 0) {
                        envResults.sort((a, b) => b.score - a.score);
                        const best = envResults[0];
                        cachedConnection = { hostname: best.hostname, port: best.port, token: process.env.ANTIGRAVITY_CSRF_TOKEN, pid: 0, isHttps: best.isHttps };
                        lastConnectionCheck = Date.now();
                        return { ...cachedConnection, initialResponse: best.response };
                    }
                }
            }

            const command = `powershell -NoProfile -NonInteractive -Command "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'csrf[_-]token' } | Select-Object ProcessId,Name,CommandLine | ConvertTo-Json -Compress"`;
            const { stdout } = await execAsync(command, { timeout: 12000, maxBuffer: 2 * 1024 * 1024 });
            if (!stdout || !stdout.trim()) return null;

            const trimmed = stdout.trim();
            const jsonStart = trimmed.indexOf('[') >= 0 ? trimmed.indexOf('[') : trimmed.indexOf('{');
            if (jsonStart < 0) return null;
            let processes = JSON.parse(trimmed.substring(jsonStart));
            if (!Array.isArray(processes)) processes = [processes];

            const candidates = [];
            for (const proc of processes) {
                const cmdLine = proc.CommandLine || '';
                const name = proc.Name || '';
                const tokenMatch = cmdLine.match(/--csrf[_-]token[=\s]+["']?([a-zA-Z0-9._-]+)["']?/i);
                if (!tokenMatch) continue;
                if (!/antigravity|language_server/i.test(cmdLine + ' ' + name)) continue;
                candidates.push({ pid: Number(proc.ProcessId), name, token: tokenMatch[1], cmdPorts: extractCmdlinePorts(cmdLine) });
            }
            if (candidates.length === 0) return null;

            const portsByPid = await getAllListeningPortsByPid(candidates.map(c => c.pid));
            const probeTasks = [];
            for (const c of candidates) {
                const allPorts = Array.from(new Set([...(portsByPid.get(c.pid) || []), ...c.cmdPorts]));
                for (const port of allPorts) {
                    probeTasks.push(probePortProto(port, c.token, true).then(r => r ? { ...r, pid: c.pid, token: c.token } : null));
                    probeTasks.push(probePortProto(port, c.token, false).then(r => r ? { ...r, pid: c.pid, token: c.token } : null));
                }
            }
            const okResults = (await Promise.all(probeTasks)).filter(r => r && r.ok);
            if (okResults.length === 0) return null;

            okResults.sort((a, b) => b.score - a.score);
            const best = okResults[0];
            cachedConnection = { hostname: best.hostname || '127.0.0.1', port: best.port, token: best.token, pid: best.pid, isHttps: best.isHttps };
            lastConnectionCheck = Date.now();
            return { ...cachedConnection, initialResponse: best.response };
        } catch {
            return null;
        } finally {
            inflightDiscovery = null;
        }
    })();

    return inflightDiscovery;
}

function apiRequest(port, token, path, body, isHttps = false, hostname = '127.0.0.1') {
    return new Promise((resolve, reject) => {
        const data = JSON.stringify(body);
        const proto = isHttps ? https : http;
        const req = proto.request({
            hostname, port, path, method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'Content-Length': Buffer.byteLength(data),
                'Connect-Protocol-Version': '1',
                'X-Codeium-Csrf-Token': token,
                'x-antigravity-csrf-token': token
            },
            rejectUnauthorized: false,
            timeout: 15000
        }, (res) => {
            let responseData = '';
            res.on('data', chunk => { responseData += chunk; });
            res.on('end', () => {
                if (res.statusCode !== 200) return reject(new Error(`HTTP ${res.statusCode}`));
                try { resolve(JSON.parse(responseData)); }
                catch (e) { reject(e); }
            });
        });
        req.on('error', reject);
        req.on('timeout', () => { req.destroy(); reject(new Error('timeout')); });
        req.write(data);
        req.end();
    });
}

function normalizeModelConfigItem(config) {
    if (!config || typeof config !== 'object') return null;
    const quotaInfo = config.quotaInfo || config.quota_info || config;
    const rawReset = quotaInfo?.resetTime ?? quotaInfo?.resetAt ?? quotaInfo?.reset_time ?? quotaInfo?.reset_at ?? null;
    const resetAt = parseTimestampMs(rawReset);

    const rawFraction = quotaInfo?.remainingFraction ?? quotaInfo?.remaining_fraction;
    const rawRemainingPct = quotaInfo?.remainingPercentage ?? quotaInfo?.remaining_percentage ?? quotaInfo?.remainingPercent;
    const rawUsedPct = quotaInfo?.usedPercentage ?? quotaInfo?.used_percentage ?? quotaInfo?.usedPercent;

    let remainingPercent;
    if (typeof rawFraction === 'number' && Number.isFinite(rawFraction)) {
        remainingPercent = Math.round(rawFraction * 100);
    } else if (typeof rawRemainingPct === 'number' && Number.isFinite(rawRemainingPct)) {
        remainingPercent = Math.round(rawRemainingPct <= 1 && rawRemainingPct > 0 ? rawRemainingPct * 100 : rawRemainingPct);
    } else if (typeof rawUsedPct === 'number' && Number.isFinite(rawUsedPct)) {
        const used = rawUsedPct <= 1 && rawUsedPct > 0 ? rawUsedPct * 100 : rawUsedPct;
        remainingPercent = Math.round(100 - used);
    } else if ((config.quotaInfo || config.quota_info) && rawReset != null) {
        remainingPercent = 0;
    } else {
        remainingPercent = 100;
    }

    remainingPercent = Math.max(0, Math.min(100, remainingPercent));
    const modelId =
        config.modelOrAlias?.model || config.model_or_alias?.model ||
        (typeof config.modelOrAlias === 'string' ? config.modelOrAlias : null) ||
        (typeof config.model_or_alias === 'string' ? config.model_or_alias : null) ||
        config.modelId || config.model_id || config.model || config.id || 'unknown';
    const label = config.label || config.displayName || config.display_name || config.name || getDisplayName(modelId);

    return {
        id: String(modelId),
        name: String(label),
        remaining: remainingPercent,
        limit: 100,
        remainingPercent,
        usedPercent: 100 - remainingPercent,
        resetAt,
        resetIn: quotaInfo?.reset_in_seconds != null ? formatDurationSeconds(quotaInfo.reset_in_seconds) : formatResetTime(resetAt),
        status: getStatus(remainingPercent)
    };
}

function findQuotaArraysRecursively(obj, depth = 0, out = []) {
    if (!obj || typeof obj !== 'object' || depth > 6) return out;
    if (Array.isArray(obj)) {
        const looksLikeQuotaList = obj.some(item =>
            item && typeof item === 'object' && (
                'quotaInfo' in item || 'quota_info' in item ||
                'remainingFraction' in item || 'remaining_fraction' in item ||
                'remainingPercentage' in item || 'remaining_percentage' in item
            )
        );
        if (looksLikeQuotaList) { out.push(obj); return out; }
        for (const item of obj) findQuotaArraysRecursively(item, depth + 1, out);
        return out;
    }
    for (const val of Object.values(obj)) findQuotaArraysRecursively(val, depth + 1, out);
    return out;
}

function parsePlanSummary(response) {
    const userStatus = response?.userStatus || response?.user_status || response || {};
    const planStatus = userStatus.planStatus || userStatus.plan_status;
    if (!planStatus) return null;
    const planInfo = planStatus.planInfo || planStatus.plan_info || {};
    return {
        planName: planInfo.planName || planInfo.plan_name || planInfo.teamsTier || planInfo.teams_tier || null,
        availablePromptCredits: planStatus.availablePromptCredits ?? planStatus.available_prompt_credits ?? null,
        monthlyPromptCredits: planInfo.monthlyPromptCredits ?? planInfo.monthly_prompt_credits ?? null,
        availableFlowCredits: planStatus.availableFlowCredits ?? planStatus.available_flow_credits ?? null,
    };
}

function parseQuotaResponse(response) {
    const models = [];
    const seen = new Set();
    const userStatus = response?.userStatus || response?.user_status || {};
    const cascadeData = userStatus.cascadeModelConfigData || userStatus.cascade_model_config_data || {};
    let clientConfigs =
        cascadeData.clientModelConfigs || cascadeData.client_model_configs ||
        response?.clientModelConfigs || response?.client_model_configs || [];

    if (!Array.isArray(clientConfigs) || clientConfigs.length === 0) {
        clientConfigs = findQuotaArraysRecursively(response).flat();
    }

    for (const config of clientConfigs) {
        const item = normalizeModelConfigItem(config);
        if (!item) continue;
        const key = `${item.id}|${item.name}`;
        if (seen.has(key)) continue;
        seen.add(key);
        models.push(item);
    }

    if (models.length === 0) {
        const plan = parsePlanSummary(response);
        if (plan && (plan.availablePromptCredits != null || plan.monthlyPromptCredits != null || plan.planName)) {
            const avail = Number(plan.availablePromptCredits ?? 0);
            const total = Number(plan.monthlyPromptCredits ?? 0);
            const pct = total > 0 ? Math.max(0, Math.min(100, Math.round((avail / total) * 100))) : 100;
            models.push({
                id: 'PLAN_CREDITS',
                name: plan.planName ? `${plan.planName} 额度` : 'AI 配额积分',
                remaining: pct,
                limit: 100,
                remainingPercent: pct,
                usedPercent: 100 - pct,
                resetAt: null,
                resetIn: total > 0 ? `剩余 ${avail} / ${total}` : null,
                status: getStatus(pct),
            });
        }
    }
    return models;
}

async function fetchQuotaViaLegacyLS(force = false) {
    const reqBody = { metadata: { ideName: 'antigravity', extensionName: 'antigravity', locale: 'en' } };
    let connection = await findLanguageServer(force);
    if (!connection) return null;

    let response = connection.initialResponse || null;
    if (!response) {
        try {
            response = await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps, connection.hostname);
        } catch {
            cachedConnection = null;
            lastConnectionCheck = 0;
            connection = await findLanguageServer(true);
            if (!connection) return null;
            response = connection.initialResponse || await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps, connection.hostname);
        }
    }

    let models = parseQuotaResponse(response);
    if (models.length === 0) {
        try {
            const fb = await apiRequest(connection.port, connection.token, GET_COMMAND_MODEL_CONFIGS_PATH, reqBody, connection.isHttps, connection.hostname);
            const fbModels = parseQuotaResponse(fb);
            if (fbModels.length > 0) models = fbModels;
        } catch { /* ignore */ }
    }

    lastRawUserStatus = response;
    if (models.length === 0) return null;
    lastDiag = { stage: 'ok_legacy_ls', port: connection.port, models: models.length, updatedAt: new Date().toISOString() };
    return buildQuotaResult(models, { source: 'legacy_ls', plan: parsePlanSummary(response) });
}

// ============================================================================
// Public API
// ============================================================================

function staleOrError(errorMessage) {
    if (lastGoodQuota && Date.now() - lastGoodAt < STALE_MAX_AGE) {
        return { ...lastGoodQuota, stale: true };
    }
    return {
        available: false,
        error: errorMessage,
        diag: lastDiag,
        models: []
    };
}

/**
 * Fetch quota using the 3-tier fallback chain:
 *   1) Official `agy usage --json` CLI (silent, zero UI interaction)
 *   2) Legacy language server `GetUserStatus` (silent, for IDE / older versions)
 *   3) CDP UI readout from Antigravity's Models & Usage panel (zero extra install!)
 *
 * Pass `{ background: true }` for silent periodic ticks (skips active UI clicks).
 */
export async function getQuota({ force = false, background = false } = {}) {
    const ttl = cachedQuota?.source?.startsWith('cdp_ui') ? CDP_UI_CACHE_TTL : CACHE_TTL;
    if (!force && cachedQuota && Date.now() - lastFetch < ttl) {
        return cachedQuota;
    }
    if (inflightQuota) return inflightQuota;

    inflightQuota = (async () => {
        try {
            // Tier 1: Official `agy usage --json` CLI (completely silent)
            let result = await fetchQuotaViaAgyCli();

            // Tier 2: Legacy language server (completely silent, works for IDE / older Antigravity)
            if (!result) {
                result = await fetchQuotaViaLegacyLS(force);
            }

            // Tier 3: CDP UI readout (passive during background ticks; active peek on user request!)
            if (!result) {
                result = await fetchQuotaViaCdpUi({ allowClick: !background });
            }

            if (result && result.available && result.models.length > 0) {
                cachedQuota = result;
                lastFetch = Date.now();
                lastGoodQuota = result;
                lastGoodAt = Date.now();
                return result;
            }

            return staleOrError(
                '暂未能读取到配额数据。请确认 Antigravity 窗口已打开且未最小化，点击刷新重试；也可在电脑安装官方 CLI（agy）实现后台静默同步。'
            );
        } catch (e) {
            console.error('[QuotaService] Error:', e.message);
            return staleOrError(e.message);
        } finally {
            inflightQuota = null;
        }
    })();

    return inflightQuota;
}

/**
 * Background warm-up & periodic refresh (silent only: agy CLI / legacy LS / passive CDP).
 */
export function startBackgroundRefresh(intervalMs = 45000) {
    if (bgTimer) return;
    setTimeout(() => { getQuota({ background: true }).catch(() => {}); }, 2500).unref?.();
    bgTimer = setInterval(() => { getQuota({ background: true }).catch(() => {}); }, intervalMs);
    bgTimer.unref?.();
}

export function clearCache() {
    cachedQuota = null;
    lastFetch = 0;
    lastGoodQuota = null;
    lastGoodAt = 0;
    cachedConnection = null;
    lastConnectionCheck = 0;
}

export async function isAvailable() {
    const q = await getQuota({ background: true });
    return {
        available: !!q?.available,
        source: q?.source || null,
    };
}
