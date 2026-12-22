/**
 * Quota Service - Fetches model quota data from Antigravity
 *
 * Designed for reliability on latest Antigravity (v2.42+) including over proxy/VPN:
 * - Background warm-up on server startup + 45s periodic refresh (1ms mobile response)
 * - Generous timeouts (8s probe / 15s request) so cloud RPC over VPN/proxy never false-fails
 * - Env var fast-path (ANTIGRAVITY_LS_ADDRESS / ANTIGRAVITY_CSRF_TOKEN) + process scan
 * - Fast single-pass `netstat -ano -p TCP` port lookup + PowerShell fallback
 * - Multi-process scoring: prefers the signed-in language server returning actual quota data
 * - Recursive schema-resilient parser (handles camelCase, snake_case, renamed fields,
 *   proto3 zero-omission, resetTime/resetAt, and planStatus AI Credits fallback)
 * - Stale-while-revalidate (30 min) so transient VPN/LS hiccups never blank out the display
 */

import https from 'https';
import http from 'http';
import { exec } from 'child_process';
import { promisify } from 'util';

const execAsync = promisify(exec);

const GET_USER_STATUS_PATH = '/exa.language_server_pb.LanguageServerService/GetUserStatus';
const GET_COMMAND_MODEL_CONFIGS_PATH = '/exa.language_server_pb.LanguageServerService/GetCommandModelConfigs';

const THRESHOLDS = {
    WARNING: 30,
    CRITICAL: 10
};

// Caches
let cachedQuota = null;
let lastFetch = 0;
const CACHE_TTL = 25000; // 25 seconds

// Stale fallback kept up to 30 minutes so transient VPN/LS reloads never blank the UI
let lastGoodQuota = null;
let lastGoodAt = 0;
const STALE_MAX_AGE = 30 * 60 * 1000;

let cachedConnection = null;
let lastConnectionCheck = 0;
const CONNECTION_CACHE_TTL = 120000; // 2 minutes

// In-flight deduplication promises
let inflightQuota = null;
let inflightDiscovery = null;
let bgTimer = null;

// Diagnostics & raw payload (for /api/quota/raw and /api/quota/diag)
let lastRawUserStatus = null;
let lastDiag = { stage: 'init', updatedAt: null };
export function getRawUserStatus() { return lastRawUserStatus; }
export function getDiagnostics() { return lastDiag; }

/**
 * Parse all listening TCP ports per PID in one fast `netstat -ano -p TCP` call.
 */
async function getAllListeningPortsByPid(targetPids) {
    const pidSet = new Set(targetPids.map(Number));
    const map = new Map();
    for (const pid of pidSet) map.set(pid, new Set());

    try {
        const { stdout } = await execAsync('netstat -ano -p TCP', { timeout: 5000, maxBuffer: 2 * 1024 * 1024 });
        const lines = stdout.split(/\r?\n/);
        for (const line of lines) {
            // Match English "LISTENING", Chinese "侦听", or wildcard foreign 0.0.0.0:0 / [::]:0
            if (!/(LISTENING|侦听|0\.0\.0\.0:0|\[::\]:0)/i.test(line)) continue;
            const m = line.match(/^\s*TCP\s+\S+:(\d+)\s+\S+\s+\S+\s+(\d+)\s*$/i);
            if (!m) continue;
            const port = parseInt(m[1], 10);
            const pid = parseInt(m[2], 10);
            if (pidSet.has(pid) && port > 0 && port <= 65535) {
                map.get(pid).add(port);
            }
        }
    } catch (e) {
        console.log('[QuotaService] netstat scan failed, falling back to PowerShell:', e.message);
    }

    for (const pid of pidSet) {
        if (map.get(pid).size === 0) {
            try {
                const cmd = `powershell -NoProfile -NonInteractive -Command "$p = Get-NetTCPConnection -State Listen -OwningProcess ${pid} -ErrorAction SilentlyContinue | Select-Object -ExpandProperty LocalPort; if ($p) { $p | Sort-Object -Unique }"`;
                const { stdout } = await execAsync(cmd, { timeout: 6000 });
                const matches = stdout.match(/\b\d{1,5}\b/g) || [];
                for (const s of matches) {
                    const port = parseInt(s, 10);
                    if (port > 0 && port <= 65535) map.get(pid).add(port);
                }
            } catch (e) { /* ignore */ }
        }
    }

    const result = new Map();
    for (const [pid, set] of map.entries()) {
        result.set(pid, [...set].sort((a, b) => b - a));
    }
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

/**
 * Probe a single (host, port, proto) with GetUserStatus using generous VPN-safe timeout.
 */
function probePortProto(port, token, isHttps, hostname = '127.0.0.1') {
    return new Promise((resolve) => {
        const proto = isHttps ? https : http;
        const data = JSON.stringify({
            metadata: { ideName: 'antigravity', extensionName: 'antigravity', locale: 'en' }
        });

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
                if (res.statusCode !== 200) {
                    return resolve({ ok: false, port, isHttps, statusCode: res.statusCode });
                }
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

/**
 * Scan running processes (or ANTIGRAVITY_LS_ADDRESS env) to find the best active
 * Antigravity language server. Deduplicated across concurrent callers.
 */
async function findLanguageServer(forceRescan = false) {
    if (!forceRescan && cachedConnection && Date.now() - lastConnectionCheck < CONNECTION_CACHE_TTL) {
        return cachedConnection;
    }
    if (inflightDiscovery) return inflightDiscovery;

    inflightDiscovery = (async () => {
        try {
            // Fast path: documented ANTIGRAVITY_LS_ADDRESS + ANTIGRAVITY_CSRF_TOKEN env vars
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
                        lastDiag = { stage: 'ok_env', port: best.port, models: best.models.length, updatedAt: new Date().toISOString() };
                        return { ...cachedConnection, initialResponse: best.response };
                    }
                }
            }

            const command = `powershell -NoProfile -NonInteractive -Command "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'csrf[_-]token' } | Select-Object ProcessId,Name,CommandLine | ConvertTo-Json -Compress"`;
            const { stdout } = await execAsync(command, { timeout: 15000, maxBuffer: 2 * 1024 * 1024 });

            if (!stdout || stdout.trim().length === 0) {
                lastDiag = { stage: 'no_process', updatedAt: new Date().toISOString() };
                console.log('[QuotaService] No language_server process with csrf_token found');
                return null;
            }

            let processes;
            try {
                const trimmed = stdout.trim();
                const jsonStart = trimmed.indexOf('[') >= 0 ? trimmed.indexOf('[') : trimmed.indexOf('{');
                if (jsonStart < 0) return null;
                processes = JSON.parse(trimmed.substring(jsonStart));
                if (!Array.isArray(processes)) processes = [processes];
            } catch (e) {
                lastDiag = { stage: 'parse_ps_error', error: e.message, updatedAt: new Date().toISOString() };
                console.log('[QuotaService] Failed to parse process list:', e.message);
                return null;
            }

            const candidates = [];
            for (const proc of processes) {
                const cmdLine = proc.CommandLine || '';
                const name = proc.Name || '';
                const tokenMatch = cmdLine.match(/--csrf[_-]token[=\s]+["']?([a-zA-Z0-9._-]+)["']?/i);
                if (!tokenMatch) continue;
                const isAntigravity = /antigravity/i.test(cmdLine) || /language_server/i.test(name) || /language_server/i.test(cmdLine);
                if (!isAntigravity) continue;

                candidates.push({
                    pid: Number(proc.ProcessId),
                    name,
                    token: tokenMatch[1],
                    cmdPorts: extractCmdlinePorts(cmdLine),
                });
            }

            if (candidates.length === 0) {
                lastDiag = { stage: 'no_matching_candidate', processCount: processes.length, updatedAt: new Date().toISOString() };
                console.log('[QuotaService] No valid Antigravity language server candidate found');
                return null;
            }

            const portsByPid = await getAllListeningPortsByPid(candidates.map(c => c.pid));

            const probeTasks = [];
            const probedSummary = [];
            for (const c of candidates) {
                const allPorts = Array.from(new Set([...(portsByPid.get(c.pid) || []), ...c.cmdPorts]));
                probedSummary.push({ pid: c.pid, name: c.name, ports: allPorts });
                console.log(`[QuotaService] Probing PID ${c.pid} (${c.name}) ports: [${allPorts.join(', ')}]`);
                for (const port of allPorts) {
                    probeTasks.push(
                        probePortProto(port, c.token, true).then(r => r ? { ...r, pid: c.pid, token: c.token } : null)
                    );
                    probeTasks.push(
                        probePortProto(port, c.token, false).then(r => r ? { ...r, pid: c.pid, token: c.token } : null)
                    );
                }
            }

            const allProbeResults = (await Promise.all(probeTasks)).filter(Boolean);
            const okResults = allProbeResults.filter(r => r.ok);

            if (okResults.length === 0) {
                const anyTimeout = allProbeResults.some(r => r.timedOut);
                const statuses = [...new Set(allProbeResults.map(r => r.statusCode).filter(Boolean))];
                lastDiag = {
                    stage: anyTimeout ? 'probe_timeout' : 'no_port_ok',
                    candidates: probedSummary,
                    statuses,
                    anyTimeout,
                    updatedAt: new Date().toISOString()
                };
                console.log('[QuotaService] No port responded OK:', JSON.stringify(lastDiag));
                return null;
            }

            okResults.sort((a, b) => b.score - a.score);
            const best = okResults[0];
            cachedConnection = { hostname: best.hostname || '127.0.0.1', port: best.port, token: best.token, pid: best.pid, isHttps: best.isHttps };
            lastConnectionCheck = Date.now();
            lastDiag = {
                stage: 'ok',
                port: best.port,
                isHttps: best.isHttps,
                pid: best.pid,
                models: best.models.length,
                responseKeys: Object.keys(best.response || {}),
                updatedAt: new Date().toISOString()
            };
            console.log(`[QuotaService] Selected API on port ${best.port} (HTTPS: ${best.isHttps}, PID: ${best.pid}, models: ${best.models.length})`);
            return { ...cachedConnection, initialResponse: best.response };
        } catch (e) {
            lastDiag = { stage: 'scan_exception', error: e.message, updatedAt: new Date().toISOString() };
            console.error('[QuotaService] Error scanning processes:', e.message);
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

        const options = {
            hostname,
            port,
            path,
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'Content-Length': Buffer.byteLength(data),
                'Connect-Protocol-Version': '1',
                'X-Codeium-Csrf-Token': token,
                'x-antigravity-csrf-token': token
            },
            rejectUnauthorized: false,
            timeout: 15000
        };

        const req = proto.request(options, (res) => {
            let responseData = '';
            res.on('data', chunk => { responseData += chunk; });
            res.on('end', () => {
                if (res.statusCode !== 200) {
                    reject(new Error(`HTTP ${res.statusCode}: ${responseData.substring(0, 200)}`));
                    return;
                }
                try {
                    resolve(JSON.parse(responseData));
                } catch (e) {
                    reject(new Error(`Failed to parse response: ${e.message}`));
                }
            });
        });

        req.on('error', reject);
        req.on('timeout', () => {
            req.destroy();
            reject(new Error('请求超时（请检查网络/代理连接）'));
        });

        req.write(data);
        req.end();
    });
}

function getStatus(remainingPercent) {
    if (remainingPercent <= 0) return 'exhausted';
    if (remainingPercent <= THRESHOLDS.CRITICAL) return 'danger';
    if (remainingPercent <= THRESHOLDS.WARNING) return 'warning';
    return 'healthy';
}

function parseTimestampMs(raw) {
    if (!raw) return null;
    if (typeof raw === 'number') {
        return raw < 1e12 ? raw * 1000 : raw;
    }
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

function formatResetTime(resetAtMs) {
    if (!resetAtMs) return null;
    const now = Date.now();
    const resetAt = typeof resetAtMs === 'string' ? parseInt(resetAtMs, 10) : resetAtMs;
    const diffMs = resetAt - now;
    if (diffMs <= 0) return '即将重置';
    const days = Math.floor(diffMs / (1000 * 60 * 60 * 24));
    const hours = Math.floor((diffMs % (1000 * 60 * 60 * 24)) / (1000 * 60 * 60));
    const minutes = Math.floor((diffMs % (1000 * 60 * 60)) / (1000 * 60));
    if (days > 0) return `${days}天 ${hours}小时`;
    if (hours > 0) return `${hours}小时 ${minutes}分钟`;
    return `${minutes}分钟`;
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
    return MODEL_NAMES[modelId] || modelId?.replace(/^MODEL_/, '').replace(/_/g, ' ') || 'Unknown';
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
        // Proto3 omits 0.0 float values! Presence of quotaInfo + resetTime means 0% remaining
        remainingPercent = 0;
    } else {
        remainingPercent = 100;
    }

    remainingPercent = Math.max(0, Math.min(100, remainingPercent));
    const usedPercent = Math.max(0, Math.min(100, 100 - remainingPercent));

    const modelId =
        config.modelOrAlias?.model ||
        config.model_or_alias?.model ||
        (typeof config.modelOrAlias === 'string' ? config.modelOrAlias : null) ||
        (typeof config.model_or_alias === 'string' ? config.model_or_alias : null) ||
        config.modelId ||
        config.model_id ||
        config.model ||
        config.id ||
        'unknown';
    const label = config.label || config.displayName || config.display_name || config.name || getDisplayName(modelId);

    return {
        id: String(modelId),
        name: String(label),
        remaining: remainingPercent,
        limit: 100,
        remainingPercent,
        usedPercent,
        resetAt,
        resetIn: formatResetTime(resetAt),
        status: getStatus(remainingPercent)
    };
}

/**
 * Recursively locate any model-quota arrays in the payload if Antigravity
 * renames wrapper fields across versions.
 */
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
        if (looksLikeQuotaList) {
            out.push(obj);
            return out;
        }
        for (const item of obj) findQuotaArraysRecursively(item, depth + 1, out);
        return out;
    }
    for (const val of Object.values(obj)) {
        findQuotaArraysRecursively(val, depth + 1, out);
    }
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

/**
 * Parse GetUserStatus / GetCommandModelConfigs response into normalized model quota entries.
 */
function parseQuotaResponse(response) {
    const models = [];
    const seen = new Set();

    const userStatus = response?.userStatus || response?.user_status || {};
    const cascadeData = userStatus.cascadeModelConfigData || userStatus.cascade_model_config_data || {};
    let clientConfigs =
        cascadeData.clientModelConfigs ||
        cascadeData.client_model_configs ||
        response?.clientModelConfigs ||
        response?.client_model_configs ||
        [];

    if (!Array.isArray(clientConfigs) || clientConfigs.length === 0) {
        const discovered = findQuotaArraysRecursively(response);
        clientConfigs = discovered.flat();
    }

    for (const config of clientConfigs) {
        const item = normalizeModelConfigItem(config);
        if (!item) continue;
        const key = `${item.id}|${item.name}`;
        if (seen.has(key)) continue;
        seen.add(key);
        models.push(item);
    }

    // If account tier (e.g. Workspace / AI Credits) has planStatus credits without per-model buckets,
    // synthesize a plan credits card instead of failing with a false "please log in" error!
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

function buildQuotaResult(response, models) {
    const resets = models.map(m => m.resetAt).filter(Boolean);
    const soonestReset = resets.length ? Math.min(...resets) : null;
    const peakUsed = models.length ? Math.max(...models.map(m => m.usedPercent || 0)) : 0;
    const weekly = {
        usedPercent: peakUsed,
        resetAt: soonestReset,
        resetIn: formatResetTime(soonestReset),
    };
    const plan = parsePlanSummary(response);
    return {
        available: true,
        models,
        weekly,
        ...(plan ? { plan } : {}),
        fetchedAt: new Date().toISOString()
    };
}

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

function describeDiscoveryFailure() {
    switch (lastDiag?.stage) {
        case 'probe_timeout':
            return '查询 Antigravity 配额接口超时（代理/网络较慢），请稍后点击刷新重试。';
        case 'no_port_ok':
            return `已找到语言服务进程但端口未返回配额（HTTP ${lastDiag.statuses?.join('/') || '无响应'}），请稍后重试或查看电脑端 /api/quota/diag。`;
        case 'no_process':
        case 'no_matching_candidate':
            return '未检测到正在运行的 Antigravity 语言服务进程（请确认电脑已打开 Antigravity）。';
        default:
            return '暂未能连接 Antigravity 配额服务，请点击刷新重试。';
    }
}

/**
 * Fetch quota data from Antigravity (deduplicated, self-healing, VPN-tolerant, stale-safe).
 */
export async function getQuota({ force = false } = {}) {
    if (!force && cachedQuota && Date.now() - lastFetch < CACHE_TTL) {
        return cachedQuota;
    }
    if (inflightQuota) return inflightQuota;

    inflightQuota = (async () => {
        const reqBody = {
            metadata: {
                ideName: 'antigravity',
                extensionName: 'antigravity',
                locale: 'en'
            }
        };

        try {
            let connection = await findLanguageServer(force);

            if (!connection) {
                return staleOrError(describeDiscoveryFailure());
            }

            let response = connection.initialResponse || null;
            if (!response) {
                try {
                    response = await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps, connection.hostname);
                } catch (firstErr) {
                    console.log(`[QuotaService] Cached port ${connection.port} failed (${firstErr.message}), rediscovering...`);
                    cachedConnection = null;
                    lastConnectionCheck = 0;
                    connection = await findLanguageServer(true);
                    if (!connection) {
                        return staleOrError(describeDiscoveryFailure());
                    }
                    response = connection.initialResponse ||
                        await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps, connection.hostname);
                }
            }

            let models = parseQuotaResponse(response);

            if (models.length === 0) {
                try {
                    const fallbackResp = await apiRequest(connection.port, connection.token, GET_COMMAND_MODEL_CONFIGS_PATH, reqBody, connection.isHttps, connection.hostname);
                    const fbModels = parseQuotaResponse(fallbackResp);
                    if (fbModels.length > 0) models = fbModels;
                } catch { /* ignore */ }
            }

            if (models.length === 0 && !force && !connection.initialResponse) {
                cachedConnection = null;
                lastConnectionCheck = 0;
                const rescanned = await findLanguageServer(true);
                if (rescanned?.initialResponse) {
                    const m2 = parseQuotaResponse(rescanned.initialResponse);
                    if (m2.length > 0) {
                        response = rescanned.initialResponse;
                        models = m2;
                    }
                }
            }

            lastRawUserStatus = response;

            if (models.length === 0) {
                const keys = Object.keys(response || {}).join(', ') || '空';
                lastDiag = { stage: 'empty_models', responseKeys: Object.keys(response || {}), updatedAt: new Date().toISOString() };
                return staleOrError(`已连通语言服务但未返回模型配额字段（顶层键：${keys}），请确认电脑端 Antigravity 账号状态或在电脑访问 /api/quota/raw 查看。`);
            }

            const result = buildQuotaResult(response, models);
            cachedQuota = result;
            lastFetch = Date.now();
            lastGoodQuota = result;
            lastGoodAt = Date.now();
            return result;
        } catch (e) {
            console.error('[QuotaService] Error:', e.message);
            cachedConnection = null;
            lastConnectionCheck = 0;
            return staleOrError(e.message);
        } finally {
            inflightQuota = null;
        }
    })();

    return inflightQuota;
}

/**
 * Start background warm-up & periodic refresh so mobile requests always hit a warm cache in 1ms.
 */
export function startBackgroundRefresh(intervalMs = 45000) {
    if (bgTimer) return;
    setTimeout(() => { getQuota().catch(() => {}); }, 2500).unref?.();
    bgTimer = setInterval(() => { getQuota().catch(() => {}); }, intervalMs);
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
    const connection = await findLanguageServer();
    return {
        available: !!connection,
        port: connection?.port,
        pid: connection?.pid
    };
}
