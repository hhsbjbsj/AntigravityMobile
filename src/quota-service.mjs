/**
 * Quota Service - Fetches model quota data from Antigravity
 *
 * Improvements for Antigravity 2.42+:
 * - In-flight request deduplication (prevents concurrent WMI/netstat stampedes)
 * - Fast single-pass `netstat -ano -p TCP` port lookup (~50ms vs 3-5s PowerShell)
 * - Parallel HTTP/HTTPS port probing (completes in < 1.5s, well inside mobile 10s timeout)
 * - Multi-process scoring: prefers the signed-in language server returning actual model configs
 * - Automatic retry + rediscovery when a cached language server port restarts
 * - Stale-while-revalidate fallback so transient LS reloads never blank out the quota display
 * - Proto3 zero-omission fix (remainingFraction omitted when 0% + resetTime present)
 * - Supports camelCase & snake_case, resetTime & resetAt, GetUserStatus + GetCommandModelConfigs fallback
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
const CACHE_TTL = 15000; // 15 seconds

// Stale fallback kept up to 10 minutes so transient LS restarts don't blank the UI
let lastGoodQuota = null;
let lastGoodAt = 0;
const STALE_MAX_AGE = 10 * 60 * 1000;

let cachedConnection = null;
let lastConnectionCheck = 0;
const CONNECTION_CACHE_TTL = 60000; // 1 minute

// In-flight deduplication promises
let inflightQuota = null;
let inflightDiscovery = null;

// Last raw GetUserStatus payload (for /api/quota/raw diagnostics)
let lastRawUserStatus = null;
export function getRawUserStatus() { return lastRawUserStatus; }

/**
 * Parse all listening TCP ports per PID in one fast `netstat -ano -p TCP` call.
 * Returns Map<number, number[]> (pid -> sorted unique ports descending).
 */
async function getAllListeningPortsByPid(targetPids) {
    const pidSet = new Set(targetPids.map(Number));
    const map = new Map();
    for (const pid of pidSet) map.set(pid, new Set());

    // Fast path: netstat -ano -p TCP (~50ms on Windows)
    try {
        const { stdout } = await execAsync('netstat -ano -p TCP', { timeout: 4000, maxBuffer: 2 * 1024 * 1024 });
        const lines = stdout.split(/\r?\n/);
        for (const line of lines) {
            if (!line.includes('LISTENING')) continue;
            // Format: TCP  127.0.0.1:54321  0.0.0.0:0  LISTENING  12345
            const m = line.match(/^\s*TCP\s+\S+:(\d+)\s+\S+\s+LISTENING\s+(\d+)\s*$/i);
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

    // Fallback to PowerShell Get-NetTCPConnection only for PIDs that had 0 ports in netstat
    for (const pid of pidSet) {
        if (map.get(pid).size === 0) {
            try {
                const cmd = `powershell -NoProfile -NonInteractive -Command "$p = Get-NetTCPConnection -State Listen -OwningProcess ${pid} -ErrorAction SilentlyContinue | Select-Object -ExpandProperty LocalPort; if ($p) { $p | Sort-Object -Unique }"`;
                const { stdout } = await execAsync(cmd, { timeout: 5000 });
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

/**
 * Extract any explicit port numbers from a process command line as bonus candidates.
 */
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
 * Probe a single (port, proto) with GetUserStatus and return parsed quality score.
 */
function probePortProto(port, token, isHttps) {
    return new Promise((resolve) => {
        const proto = isHttps ? https : http;
        const data = JSON.stringify({
            metadata: { ideName: 'antigravity', extensionName: 'antigravity', locale: 'en' }
        });

        const options = {
            hostname: '127.0.0.1',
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
            timeout: 2200
        };

        const req = proto.request(options, (res) => {
            let body = '';
            res.on('data', chunk => { body += chunk; });
            res.on('end', () => {
                if (res.statusCode !== 200) {
                    return resolve(null);
                }
                try {
                    const json = JSON.parse(body);
                    const models = parseQuotaResponse(json);
                    const hasUserStatus = !!(json?.userStatus || json?.user_status);
                    if (!hasUserStatus && models.length === 0) return resolve(null);
                    // Strongly prefer a port/process that actually returns model configs!
                    const score = (models.length > 0 ? 100 + models.length : 10);
                    resolve({ port, isHttps, score, response: json, models });
                } catch {
                    resolve(null);
                }
            });
        });

        req.on('error', () => resolve(null));
        req.on('timeout', () => { req.destroy(); resolve(null); });
        req.write(data);
        req.end();
    });
}

/**
 * Scan running processes to find the best active Antigravity language server
 * and extract port + CSRF token. Deduplicated across concurrent callers.
 */
async function findLanguageServer(forceRescan = false) {
    if (!forceRescan && cachedConnection && Date.now() - lastConnectionCheck < CONNECTION_CACHE_TTL) {
        return cachedConnection;
    }
    if (inflightDiscovery) return inflightDiscovery;

    inflightDiscovery = (async () => {
        try {
            const command = `powershell -NoProfile -NonInteractive -Command "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'csrf_token' } | Select-Object ProcessId,Name,CommandLine | ConvertTo-Json -Compress"`;
            const { stdout } = await execAsync(command, { timeout: 12000, maxBuffer: 2 * 1024 * 1024 });

            if (!stdout || stdout.trim().length === 0) {
                console.log('[QuotaService] No language_server process found');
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
                console.log('[QuotaService] Failed to parse process list:', e.message);
                return null;
            }

            // Collect all candidate Antigravity / language_server processes (relaxed for v2.42+ Hub & IDE)
            const candidates = [];
            for (const proc of processes) {
                const cmdLine = proc.CommandLine || '';
                const name = proc.Name || '';
                if (!cmdLine.includes('--csrf_token')) continue;
                const isAntigravity = /antigravity/i.test(cmdLine) || /language_server/i.test(name) || /language_server/i.test(cmdLine);
                if (!isAntigravity) continue;

                const tokenMatch = cmdLine.match(/--csrf_token[=\s]+["']?([a-zA-Z0-9._-]+)["']?/i);
                if (!tokenMatch) continue;

                candidates.push({
                    pid: Number(proc.ProcessId),
                    name,
                    token: tokenMatch[1],
                    cmdPorts: extractCmdlinePorts(cmdLine),
                });
            }

            if (candidates.length === 0) {
                console.log('[QuotaService] No valid Antigravity language server candidate found');
                return null;
            }

            // Get all listening ports in a single fast netstat pass
            const portsByPid = await getAllListeningPortsByPid(candidates.map(c => c.pid));

            // Probe all (candidate, port, http/https) in parallel!
            const probeTasks = [];
            for (const c of candidates) {
                const allPorts = Array.from(new Set([...(portsByPid.get(c.pid) || []), ...c.cmdPorts]));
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

            const results = (await Promise.all(probeTasks)).filter(Boolean);
            if (results.length === 0) {
                console.log('[QuotaService] No listening language server port responded to GetUserStatus');
                return null;
            }

            // Pick highest-scoring result (prefers non-empty clientModelConfigs over empty 200 OK!)
            results.sort((a, b) => b.score - a.score);
            const best = results[0];
            const connection = {
                port: best.port,
                token: best.token,
                pid: best.pid,
                isHttps: best.isHttps,
                initialResponse: best.response,
            };
            cachedConnection = { port: best.port, token: best.token, pid: best.pid, isHttps: best.isHttps };
            lastConnectionCheck = Date.now();
            console.log(`[QuotaService] Selected API on port ${best.port} (HTTPS: ${best.isHttps}, PID: ${best.pid}, models: ${best.models.length})`);
            return connection;
        } catch (e) {
            console.error('[QuotaService] Error scanning processes:', e.message);
            return null;
        } finally {
            inflightDiscovery = null;
        }
    })();

    return inflightDiscovery;
}

/**
 * Make API request to the language server
 */
function apiRequest(port, token, path, body, isHttps = false) {
    return new Promise((resolve, reject) => {
        const data = JSON.stringify(body);
        const proto = isHttps ? https : http;

        const options = {
            hostname: '127.0.0.1',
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
            timeout: 6000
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
            reject(new Error('Request timed out'));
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

/**
 * Model name mapping (updated for Antigravity 2.42+ / Dec 2026)
 */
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

/**
 * Parse GetUserStatus / GetCommandModelConfigs response into normalized model quota entries.
 */
function parseQuotaResponse(response) {
    const models = [];
    const userStatus = response?.userStatus || response?.user_status || {};
    const cascadeData = userStatus.cascadeModelConfigData || userStatus.cascade_model_config_data || {};
    const clientConfigs =
        cascadeData.clientModelConfigs ||
        cascadeData.client_model_configs ||
        response?.clientModelConfigs ||
        response?.client_model_configs ||
        [];

    for (const config of clientConfigs) {
        const quotaInfo = config.quotaInfo || config.quota_info;
        const rawReset = quotaInfo?.resetTime ?? quotaInfo?.resetAt ?? quotaInfo?.reset_time ?? quotaInfo?.reset_at ?? null;
        const resetAt = parseTimestampMs(rawReset);

        // Proto3 JSON omits 0.0 fields! If quotaInfo exists and has a reset timestamp
        // but remainingFraction is omitted, the model is at 0% (exhausted), NOT 100%!
        const rawFraction = quotaInfo?.remainingFraction ?? quotaInfo?.remaining_fraction;
        let remainingFraction;
        if (typeof rawFraction === 'number' && Number.isFinite(rawFraction)) {
            remainingFraction = rawFraction;
        } else if (quotaInfo && rawReset != null) {
            remainingFraction = 0;
        } else {
            remainingFraction = 1;
        }

        const remainingPercent = Math.max(0, Math.min(100, Math.round(remainingFraction * 100)));
        const usedPercent = Math.max(0, Math.min(100, 100 - remainingPercent));

        const modelId = config.modelOrAlias?.model || config.model_or_alias?.model || config.modelOrAlias || config.model_or_alias || 'unknown';
        const label = config.label || getDisplayName(modelId);

        models.push({
            id: String(modelId),
            name: label,
            remaining: remainingPercent,
            limit: 100,
            remainingPercent,
            usedPercent,
            resetAt,
            resetIn: formatResetTime(resetAt),
            status: getStatus(remainingPercent)
        });
    }

    return models;
}

function parsePlanSummary(response) {
    const userStatus = response?.userStatus || response?.user_status || {};
    const planStatus = userStatus.planStatus || userStatus.plan_status;
    if (!planStatus) return null;
    const planInfo = planStatus.planInfo || planStatus.plan_info || {};
    return {
        planName: planInfo.planName || planInfo.plan_name || planInfo.teamsTier || null,
        availablePromptCredits: planStatus.availablePromptCredits ?? planStatus.available_prompt_credits ?? null,
        monthlyPromptCredits: planInfo.monthlyPromptCredits ?? planInfo.monthly_prompt_credits ?? null,
        availableFlowCredits: planStatus.availableFlowCredits ?? planStatus.available_flow_credits ?? null,
    };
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
        models: []
    };
}

/**
 * Fetch quota data from Antigravity (deduplicated, self-healing, stale-safe).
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
                return staleOrError('未找到 Antigravity 语言服务，请确认 Antigravity 已启动并登录。');
            }

            let response = connection.initialResponse || null;
            if (!response) {
                try {
                    response = await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps);
                } catch (firstErr) {
                    // Self-heal: cached LS port died/restarted -> force rediscovery and retry once!
                    console.log(`[QuotaService] Cached port ${connection.port} failed (${firstErr.message}), rediscovering...`);
                    cachedConnection = null;
                    lastConnectionCheck = 0;
                    connection = await findLanguageServer(true);
                    if (!connection) {
                        return staleOrError('Antigravity 语言服务暂不可用，请确认已启动并登录。');
                    }
                    response = connection.initialResponse ||
                        await apiRequest(connection.port, connection.token, GET_USER_STATUS_PATH, reqBody, connection.isHttps);
                }
            }

            let models = parseQuotaResponse(response);

            // Fallback endpoint if GetUserStatus returned empty model configs
            if (models.length === 0) {
                try {
                    const fallbackResp = await apiRequest(connection.port, connection.token, GET_COMMAND_MODEL_CONFIGS_PATH, reqBody, connection.isHttps);
                    const fbModels = parseQuotaResponse(fallbackResp);
                    if (fbModels.length > 0) models = fbModels;
                } catch { /* ignore fallback error */ }
            }

            // If still empty and we used a cached connection, force a fresh scan across all LS processes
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
                return staleOrError('暂未获取到模型配额数据，请确认 Antigravity 已登录。');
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
 * Clear all caches (called on account switch).
 */
export function clearCache() {
    cachedQuota = null;
    lastFetch = 0;
    lastGoodQuota = null;
    lastGoodAt = 0;
    cachedConnection = null;
    lastConnectionCheck = 0;
}

/**
 * Check if the service can connect
 */
export async function isAvailable() {
    const connection = await findLanguageServer();
    return {
        available: !!connection,
        port: connection?.port,
        pid: connection?.pid
    };
}
