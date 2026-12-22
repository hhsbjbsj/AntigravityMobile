/**
 * Dashboard Analytics Engine — Antigrative-Dashboard-grade local telemetry
 *
 * Reads all local Antigravity transcripts under ~/.gemini/antigravity/brain/<id>/.system_generated/logs/transcript.jsonl
 * (cached by file mtime for <2ms warm reads) and computes:
 *  - Active conversation live metrics (weighted TPS, last-turn TPS, cache hit rate,
 *    uncached input / cache read / output tokens, context window occupancy, cost USD)
 *  - Account-wide overview (total tokens, cache hit rate, total cost, weekly cost, today stats)
 *  - 84-day (12-week) UTC+8 daily contribution heatmap
 *  - 14-day iceberg chart (new tokens above axis vs cache reads below axis)
 *  - 24-hour activity punch card
 *  - Unified model breakdown table (Gemini Neon / Carbon / Helium / Hydrogen / Orchestrator / Claude / GPT)
 *  - Quota pace forecasts fused with QuotaService
 */

import { existsSync, readdirSync, readFileSync, statSync } from 'fs';
import { join } from 'path';
import { homedir } from 'os';
import * as QuotaService from './quota-service.mjs';

const BRAIN_DIR = join(homedir(), '.gemini', 'antigravity', 'brain');

// Per-file parsed stats cache: filePath -> { mtimeMs, size, summary }
const fileCache = new Map();

// Canonical model unification & official banded API pricing ($ per 1M tokens)
// Aligned with antigrative-dashboard v0.9.32 model catalog.
const MODEL_RULES = [
    { match: /orchestrator/i, name: 'Orchestrator', family: 'Gemini', ctx: 1_000_000, inRate: 2.00, inHighRate: 4.00, cacheRate: 0.20, cacheHighRate: 0.40, outRate: 12.00, outHighRate: 18.00, band: 200_000 },
    { match: /neon/i, name: 'Gemini Neon', family: 'Gemini', ctx: 1_000_000, inRate: 2.00, inHighRate: 4.00, cacheRate: 0.20, cacheHighRate: 0.40, outRate: 12.00, outHighRate: 18.00, band: 200_000 },
    { match: /carbon/i, name: 'Gemini Carbon', family: 'Gemini', ctx: 1_000_000, inRate: 1.25, inHighRate: 2.50, cacheRate: 0.125, cacheHighRate: 0.25, outRate: 10.00, outHighRate: 15.00, band: 200_000 },
    { match: /helium/i, name: 'Gemini Helium', family: 'Gemini', ctx: 1_000_000, inRate: 0.30, inHighRate: 0.60, cacheRate: 0.03, cacheHighRate: 0.06, outRate: 2.50, outHighRate: 5.00, band: 200_000 },
    { match: /hydrogen/i, name: 'Gemini Hydrogen', family: 'Gemini', ctx: 1_000_000, inRate: 0.15, inHighRate: 0.30, cacheRate: 0.015, cacheHighRate: 0.03, outRate: 0.60, outHighRate: 1.20, band: 200_000 },
    { match: /argon/i, name: 'Gemini Argon', family: 'Gemini', ctx: 1_000_000, inRate: 1.25, inHighRate: 2.50, cacheRate: 0.125, cacheHighRate: 0.25, outRate: 10.00, outHighRate: 15.00, band: 200_000 },
    { match: /gemini.*pro/i, name: 'Gemini Pro', family: 'Gemini', ctx: 1_000_000, inRate: 1.25, inHighRate: 2.50, cacheRate: 0.125, cacheHighRate: 0.25, outRate: 10.00, outHighRate: 15.00, band: 200_000 },
    { match: /gemini.*flash/i, name: 'Gemini Flash', family: 'Gemini', ctx: 1_000_000, inRate: 0.30, inHighRate: 0.60, cacheRate: 0.03, cacheHighRate: 0.06, outRate: 2.50, outHighRate: 5.00, band: 200_000 },
    { match: /claude.*opus|opus/i, name: 'Claude Opus', family: 'Claude', ctx: 200_000, inRate: 15.00, inHighRate: 15.00, cacheRate: 1.50, cacheHighRate: 1.50, outRate: 75.00, outHighRate: 75.00, band: 200_000 },
    { match: /claude.*sonnet|sonnet/i, name: 'Claude Sonnet', family: 'Claude', ctx: 200_000, inRate: 3.00, inHighRate: 6.00, cacheRate: 0.30, cacheHighRate: 0.60, outRate: 15.00, outHighRate: 22.50, band: 200_000 },
    { match: /claude.*haiku|haiku/i, name: 'Claude Haiku', family: 'Claude', ctx: 200_000, inRate: 0.80, inHighRate: 0.80, cacheRate: 0.08, cacheHighRate: 0.08, outRate: 4.00, outHighRate: 4.00, band: 200_000 },
    { match: /gpt[-_\s]?oss/i, name: 'GPT-OSS 120B', family: 'GPT', ctx: 128_000, inRate: 0.15, inHighRate: 0.15, cacheRate: 0.03, cacheHighRate: 0.03, outRate: 0.60, outHighRate: 0.60, band: 128_000 },
    { match: /gpt|openai|o[134]/i, name: 'GPT', family: 'GPT', ctx: 200_000, inRate: 2.50, inHighRate: 2.50, cacheRate: 0.25, cacheHighRate: 0.25, outRate: 10.00, outHighRate: 10.00, band: 200_000 },
];

function classifyModel(rawModel) {
    const s = String(rawModel || '').trim();
    for (const r of MODEL_RULES) {
        if (r.match.test(s)) return r;
    }
    return {
        name: s ? s.replace(/[-_](?:low|medium|high|xhigh)$/i, '').replace(/[-_]+/g, ' ').trim() : 'Gemini',
        family: 'Other',
        ctx: 200_000,
        inRate: 1.00,
        inHighRate: 2.00,
        cacheRate: 0.10,
        cacheHighRate: 0.20,
        outRate: 5.00,
        outHighRate: 10.00,
        band: 200_000,
    };
}

function estimateTurnCostUsd(rule, uncachedIn, cacheRead, output) {
    const promptLen = uncachedIn + cacheRead;
    const high = promptLen > rule.band;
    const inCost = (uncachedIn / 1_000_000) * (high ? rule.inHighRate : rule.inRate);
    const cacheCost = (cacheRead / 1_000_000) * (high ? rule.cacheHighRate : rule.cacheRate);
    const outCost = (output / 1_000_000) * (high ? rule.outHighRate : rule.outRate);
    return inCost + cacheCost + outCost;
}

// Format a timestamp in UTC+8 (Asia/Shanghai) as YYYY-MM-DD and hour 0..23
const UTC8_OFFSET_MS = 8 * 3600 * 1000;
function toUtc8DateAndHour(ms) {
    const d = new Date(ms + UTC8_OFFSET_MS);
    const y = d.getUTCFullYear();
    const m = String(d.getUTCMonth() + 1).padStart(2, '0');
    const day = String(d.getUTCDate()).padStart(2, '0');
    return { date: `${y}-${m}-${day}`, hour: d.getUTCHours() };
}

function parseTranscriptStats(convId, filePath) {
    let st;
    try {
        st = statSync(filePath);
    } catch {
        return null;
    }

    const cached = fileCache.get(filePath);
    if (cached && cached.mtimeMs === st.mtimeMs && cached.size === st.size) {
        return cached.summary;
    }

    let raw;
    try {
        raw = readFileSync(filePath, 'utf-8');
    } catch {
        return null;
    }

    const lines = raw.split(/\r?\n/);
    let inputTokens = 0;
    let cacheReadTokens = 0;
    let outputTokens = 0;
    let costUsd = 0;
    let turns = 0;
    let toolCalls = 0;
    let lastModel = '';
    let lastRule = null;
    let lastContextUsed = 0;
    let lastUpdatedMs = st.mtimeMs;

    // TPS estimation using consecutive step deltas (bounded to realistic 0.5s..120s model generation intervals)
    let weightedOutTokens = 0;
    let weightedGenSec = 0;
    let lastTps = 0;
    let prevStepMs = null;

    // Per-day, per-hour, per-model accumulators for this conversation
    const byDay = new Map();    // date -> { uncachedIn, cacheRead, output, costUsd, turns }
    const byHour = new Array(24).fill(null).map(() => ({ tokens: 0, turns: 0 }));
    const byModel = new Map();  // canonicalName -> { name, family, inputTokens, cacheReadTokens, outputTokens, costUsd, turns }

    for (const line of lines) {
        if (!line || !line.trim()) continue;
        let obj;
        try {
            obj = JSON.parse(line);
        } catch {
            continue;
        }

        const stepMs = obj.created_at ? Date.parse(obj.created_at) : NaN;
        if (Number.isFinite(stepMs) && stepMs > lastUpdatedMs) {
            lastUpdatedMs = stepMs;
        }

        if (obj.type === 'PLANNER_RESPONSE') {
            const uncachedIn = Number(obj.input_tokens || 0);
            const cacheRead = Number(obj.cache_read_tokens || 0);
            const output = Number(obj.output_tokens || 0);
            const rule = classifyModel(obj.model);

            const turnCost = estimateTurnCostUsd(rule, uncachedIn, cacheRead, output);
            inputTokens += uncachedIn;
            cacheReadTokens += cacheRead;
            outputTokens += output;
            costUsd += turnCost;
            turns += 1;
            if (Array.isArray(obj.tool_calls)) toolCalls += obj.tool_calls.length;

            lastModel = rule.name;
            lastRule = rule;
            lastContextUsed = uncachedIn + cacheRead;

            // Estimate TPS from step duration when valid
            if (output > 0 && Number.isFinite(stepMs) && prevStepMs != null) {
                const dtSec = (stepMs - prevStepMs) / 1000;
                if (dtSec >= 0.4 && dtSec <= 120) {
                    const tps = output / dtSec;
                    if (tps >= 1 && tps <= 400) {
                        weightedOutTokens += output;
                        weightedGenSec += dtSec;
                        lastTps = tps;
                    }
                }
            }

            // Day & hour buckets
            const ts = Number.isFinite(stepMs) ? stepMs : st.mtimeMs;
            const { date, hour } = toUtc8DateAndHour(ts);
            let dAcc = byDay.get(date);
            if (!dAcc) {
                dAcc = { uncachedIn: 0, cacheRead: 0, output: 0, costUsd: 0, turns: 0 };
                byDay.set(date, dAcc);
            }
            dAcc.uncachedIn += uncachedIn;
            dAcc.cacheRead += cacheRead;
            dAcc.output += output;
            dAcc.costUsd += turnCost;
            dAcc.turns += 1;

            byHour[hour].tokens += (uncachedIn + cacheRead + output);
            byHour[hour].turns += 1;

            // Model bucket
            let mAcc = byModel.get(rule.name);
            if (!mAcc) {
                mAcc = {
                    name: rule.name,
                    family: rule.family,
                    inputTokens: 0,
                    cacheReadTokens: 0,
                    outputTokens: 0,
                    costUsd: 0,
                    turns: 0,
                };
                byModel.set(rule.name, mAcc);
            }
            mAcc.inputTokens += uncachedIn;
            mAcc.cacheReadTokens += cacheRead;
            mAcc.outputTokens += output;
            mAcc.costUsd += turnCost;
            mAcc.turns += 1;
        }

        if (Number.isFinite(stepMs)) {
            prevStepMs = stepMs;
        }
    }

    const totalPrompt = inputTokens + cacheReadTokens;
    const cacheHitRate = totalPrompt > 0 ? Math.round((cacheReadTokens / totalPrompt) * 1000) / 10 : 0;
    const avgTps = weightedGenSec > 0 ? Math.round((weightedOutTokens / weightedGenSec) * 10) / 10 : 0;
    const contextLimit = lastRule?.ctx || 1_000_000;
    const contextPercent = contextLimit > 0
        ? Math.min(100, Math.round((lastContextUsed / contextLimit) * 1000) / 10)
        : 0;

    const summary = {
        conversationId: convId,
        model: lastModel || 'Gemini',
        turns,
        toolCalls,
        inputTokens,
        cacheReadTokens,
        outputTokens,
        totalTokens: inputTokens + cacheReadTokens + outputTokens,
        cacheHitRate,
        tps: avgTps,
        lastTps: Math.round(lastTps * 10) / 10,
        contextUsed: lastContextUsed,
        contextLimit,
        contextPercent,
        estimatedCostUsd: Math.round(costUsd * 10000) / 10000,
        lastUpdatedMs,
        byDay,
        byHour,
        byModel,
    };

    fileCache.set(filePath, { mtimeMs: st.mtimeMs, size: st.size, summary });
    return summary;
}

/**
 * Compute pace status for a quota bucket based on remaining % and reset countdown text.
 */
function buildQuotaPace(models) {
    if (!Array.isArray(models) || models.length === 0) return [];
    const groups = new Map();

    for (const m of models) {
        const name = String(m.name || '');
        const lower = name.toLowerCase();
        const isClaude = /claude|opus|sonnet|haiku|anthropic/.test(lower);
        const isGpt = /gpt|openai|oss/.test(lower);
        const isWeekly = /week|每周|本周/.test(lower);
        const is5h = /5-hour|5h|5小时/.test(lower);

        let key;
        if (isClaude || isGpt) {
            key = isWeekly ? 'Claude / GPT · 每周' : 'Claude / GPT · 5小时';
        } else {
            key = isWeekly ? 'Gemini · 每周' : (is5h ? 'Gemini · 5小时' : 'Gemini · 5小时');
        }

        const existing = groups.get(key);
        const rem = Math.max(0, Math.min(100, Number(m.remainingPercent ?? 100)));
        if (!existing || rem < existing.remainingPercent) {
            const tier = rem >= 70 ? 'green' : rem >= 30 ? 'yellow' : 'red';
            const pace = rem >= 70 ? '充裕' : rem >= 35 ? '平稳' : rem >= 15 ? '消耗偏快' : '即将耗尽';
            groups.set(key, {
                name: key,
                remainingPercent: rem,
                usedPercent: 100 - rem,
                resetIn: m.resetIn || existing?.resetIn || null,
                tier,
                pace,
            });
        }
    }

    const order = ['Gemini · 5小时', 'Gemini · 每周', 'Claude / GPT · 5小时', 'Claude / GPT · 每周'];
    return [...groups.values()].sort((a, b) => {
        const ia = order.indexOf(a.name);
        const ib = order.indexOf(b.name);
        return (ia < 0 ? 99 : ia) - (ib < 0 ? 99 : ib);
    });
}

/**
 * Build the complete Antigrative-Dashboard payload.
 */
export async function getDashboardData({ conversationId = null, forceQuota = false } = {}) {
    const conversations = [];
    if (existsSync(BRAIN_DIR)) {
        let entries = [];
        try {
            entries = readdirSync(BRAIN_DIR, { withFileTypes: true });
        } catch { /* ignore */ }

        for (const ent of entries) {
            if (!ent.isDirectory()) continue;
            const trPath = join(BRAIN_DIR, ent.name, '.system_generated', 'logs', 'transcript.jsonl');
            if (!existsSync(trPath)) continue;
            const stats = parseTranscriptStats(ent.name, trPath);
            if (stats && stats.turns > 0) {
                conversations.push(stats);
            }
        }
    }

    conversations.sort((a, b) => b.lastUpdatedMs - a.lastUpdatedMs);

    // Resolve active conversation metrics
    const activeConv = (conversationId
        ? conversations.find(c => c.conversationId === conversationId)
        : null) || conversations[0] || null;

    // Aggregate account-wide metrics
    let totalInput = 0;
    let totalCacheRead = 0;
    let totalOutput = 0;
    let totalCostUsd = 0;
    let totalTurns = 0;

    const dayMap = new Map();
    const hourBuckets = new Array(24).fill(null).map((_, hour) => ({ hour, tokens: 0, turns: 0 }));
    const modelMap = new Map();

    for (const c of conversations) {
        totalInput += c.inputTokens;
        totalCacheRead += c.cacheReadTokens;
        totalOutput += c.outputTokens;
        totalCostUsd += c.estimatedCostUsd;
        totalTurns += c.turns;

        for (const [date, d] of c.byDay.entries()) {
            let acc = dayMap.get(date);
            if (!acc) {
                acc = { uncachedIn: 0, cacheRead: 0, output: 0, costUsd: 0, turns: 0 };
                dayMap.set(date, acc);
            }
            acc.uncachedIn += d.uncachedIn;
            acc.cacheRead += d.cacheRead;
            acc.output += d.output;
            acc.costUsd += d.costUsd;
            acc.turns += d.turns;
        }

        for (let h = 0; h < 24; h++) {
            hourBuckets[h].tokens += c.byHour[h].tokens;
            hourBuckets[h].turns += c.byHour[h].turns;
        }

        for (const [name, m] of c.byModel.entries()) {
            let acc = modelMap.get(name);
            if (!acc) {
                acc = {
                    name: m.name,
                    family: m.family,
                    inputTokens: 0,
                    cacheReadTokens: 0,
                    outputTokens: 0,
                    costUsd: 0,
                    turns: 0,
                };
                modelMap.set(name, acc);
            }
            acc.inputTokens += m.inputTokens;
            acc.cacheReadTokens += m.cacheReadTokens;
            acc.outputTokens += m.outputTokens;
            acc.costUsd += m.costUsd;
            acc.turns += m.turns;
        }
    }

    // Build 84-day (12-week) heatmap + 14-day iceberg + today/weekly KPIs in UTC+8
    const nowMs = Date.now();
    const todayInfo = toUtc8DateAndHour(nowMs);
    const todayDate = todayInfo.date;

    const heatmapRaw = [];
    let weeklyCostUsd = 0;
    let weeklyTokens = 0;

    for (let offset = 83; offset >= 0; offset--) {
        const dMs = nowMs - offset * 86400_000;
        const { date } = toUtc8DateAndHour(dMs);
        const rec = dayMap.get(date);
        const uncachedIn = rec?.uncachedIn || 0;
        const cacheRead = rec?.cacheRead || 0;
        const output = rec?.output || 0;
        const tokens = uncachedIn + cacheRead + output;
        const cost = rec?.costUsd || 0;
        if (offset < 7) {
            weeklyCostUsd += cost;
            weeklyTokens += tokens;
        }
        heatmapRaw.push({ date, tokens, newTokens: uncachedIn + output, cacheReadTokens: cacheRead, costUsd: Math.round(cost * 100) / 100 });
    }

    const maxDayTokens = Math.max(1, ...heatmapRaw.map(d => d.tokens));
    const heatmap = heatmapRaw.map(d => {
        let level = 0;
        if (d.tokens > 0) {
            const r = d.tokens / maxDayTokens;
            level = r >= 0.75 ? 4 : r >= 0.45 ? 3 : r >= 0.18 ? 2 : 1;
        }
        return { date: d.date, tokens: d.tokens, costUsd: d.costUsd, level };
    });

    const iceberg = heatmapRaw.slice(-14).map(d => ({
        date: d.date,
        label: d.date.slice(5), // MM-DD
        newTokens: d.newTokens,
        cacheReadTokens: d.cacheReadTokens,
    }));

    const maxHourTokens = Math.max(1, ...hourBuckets.map(h => h.tokens));
    const punchCard = hourBuckets.map(h => ({
        hour: h.hour,
        tokens: h.tokens,
        turns: h.turns,
        intensity: h.tokens > 0 ? Math.max(0.15, Math.round((h.tokens / maxHourTokens) * 100) / 100) : 0,
    }));

    const models = [...modelMap.values()]
        .map(m => {
            const prompt = m.inputTokens + m.cacheReadTokens;
            return {
                name: m.name,
                family: m.family,
                inputTokens: m.inputTokens,
                cacheReadTokens: m.cacheReadTokens,
                outputTokens: m.outputTokens,
                totalTokens: m.inputTokens + m.cacheReadTokens + m.outputTokens,
                cacheHitRate: prompt > 0 ? Math.round((m.cacheReadTokens / prompt) * 1000) / 10 : 0,
                costUsd: Math.round(m.costUsd * 100) / 100,
                turns: m.turns,
            };
        })
        .sort((a, b) => b.totalTokens - a.totalTokens);

    const todayRec = dayMap.get(todayDate);
    const todayTokens = todayRec ? (todayRec.uncachedIn + todayRec.cacheRead + todayRec.output) : 0;
    const todayCostUsd = todayRec ? Math.round(todayRec.costUsd * 100) / 100 : 0;
    const totalPrompt = totalInput + totalCacheRead;
    const totalCacheHitRate = totalPrompt > 0 ? Math.round((totalCacheRead / totalPrompt) * 1000) / 10 : 0;

    // Fuse live quota (background-safe unless forceQuota=true)
    const quota = await QuotaService.getQuota({ force: forceQuota, background: !forceQuota }).catch(() => null);
    const quotaBuckets = quota?.available ? buildQuotaPace(quota.models) : [];

    return {
        updatedAt: new Date().toISOString(),
        current: activeConv ? {
            conversationId: activeConv.conversationId,
            model: activeConv.model,
            turns: activeConv.turns,
            toolCalls: activeConv.toolCalls,
            tps: activeConv.tps,
            lastTps: activeConv.lastTps,
            inputTokens: activeConv.inputTokens,
            cacheReadTokens: activeConv.cacheReadTokens,
            outputTokens: activeConv.outputTokens,
            totalTokens: activeConv.totalTokens,
            cacheHitRate: activeConv.cacheHitRate,
            contextUsed: activeConv.contextUsed,
            contextLimit: activeConv.contextLimit,
            contextPercent: activeConv.contextPercent,
            estimatedCostUsd: Math.round(activeConv.estimatedCostUsd * 100) / 100,
        } : null,
        overview: {
            totalTokens: totalInput + totalCacheRead + totalOutput,
            inputTokens: totalInput,
            cacheReadTokens: totalCacheRead,
            outputTokens: totalOutput,
            cacheHitRate: totalCacheHitRate,
            totalCostUsd: Math.round(totalCostUsd * 100) / 100,
            weeklyTokens,
            weeklyCostUsd: Math.round(weeklyCostUsd * 100) / 100,
            todayTokens,
            todayCostUsd,
            conversationCount: conversations.length,
            turnCount: totalTurns,
        },
        heatmap,
        iceberg,
        punchCard,
        models,
        quotaAvailable: Boolean(quota?.available),
        quotaError: quota?.available ? null : (quota?.error || null),
        quotaPlan: quota?.plan?.planName || null,
        quotaBuckets,
    };
}
