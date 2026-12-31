/**
 * Local Transcript Reader — reads 100% complete, untruncated conversation history
 * directly from Antigravity's local transcript logs:
 *   ~/.gemini/antigravity/brain/<conversation-id>/.system_generated/logs/transcript.jsonl
 *   (and falls back to transcript_full.jsonl for any line with truncated content).
 *
 * This completely bypasses Electron/React DOM virtualization limits so mobile
 * always receives every single turn from Turn #1 to the latest message.
 */

import { existsSync, readdirSync, readFileSync, statSync } from 'fs';
import { join, basename } from 'path';
import { homedir } from 'os';

// Cache parsed transcripts by file path + mtime + size
const parseCache = new Map(); // filePath -> { mtimeMs, size, data }
const MAX_PARSE_CACHE = 40;

const MODEL_ID_LABELS = {
    'gemini-4-neon-high': 'Gemini Neon (High)',
    'gemini-4-neon-xhigh': 'Gemini Neon (Extra)',
    'gemini-4-neon-medium': 'Gemini Neon (Medium)',
    'gemini-4-neon-low': 'Gemini Neon (Low)',
    'gemini-4-carbon-high': 'Gemini Carbon (High)',
    'gemini-4-carbon-medium': 'Gemini Carbon (Medium)',
    'gemini-4-carbon-low': 'Gemini Carbon (Low)',
    'gemini-helium-high': 'Gemini Helium (High)',
    'gemini-helium-xhigh': 'Gemini Helium (Extra)',
    'gemini-helium-medium': 'Gemini Helium (Medium)',
    'gemini-helium-low': 'Gemini Helium (Low)',
    'gemini-hydrogen-high': 'Gemini Hydrogen (High)',
    'gemini-hydrogen-xhigh': 'Gemini Hydrogen (Extra)',
    'gemini-hydrogen-medium': 'Gemini Hydrogen (Medium)',
    'gemini-hydrogen-low': 'Gemini Hydrogen (Low)',
};

function formatModelId(raw) {
    if (!raw) return '';
    const key = String(raw).toLowerCase().trim();
    if (MODEL_ID_LABELS[key]) return MODEL_ID_LABELS[key];
    return String(raw);
}

/**
 * Find all Antigravity `brain` directories (default + any multi-account profile).
 */
export function getBrainDirs() {
    const dirs = [];
    if (process.env.ANTIGRAVITY_BRAIN_DIR && existsSync(process.env.ANTIGRAVITY_BRAIN_DIR)) {
        dirs.push(process.env.ANTIGRAVITY_BRAIN_DIR);
    }
    const geminiRoot = join(homedir(), '.gemini');
    if (existsSync(geminiRoot)) {
        const defaultBrain = join(geminiRoot, 'antigravity', 'brain');
        if (existsSync(defaultBrain) && !dirs.includes(defaultBrain)) {
            dirs.push(defaultBrain);
        }
        try {
            for (const entry of readdirSync(geminiRoot, { withFileTypes: true })) {
                if (entry.isDirectory() && entry.name.toLowerCase().startsWith('antigravity')) {
                    const b = join(geminiRoot, entry.name, 'brain');
                    if (existsSync(b) && !dirs.includes(b)) dirs.push(b);
                }
            }
        } catch { /* ignore */ }
    }
    return dirs;
}

function escapeHtml(str) {
    return String(str || '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;');
}

function renderInlineMarkdown(text) {
    // Protect inline code spans first
    const codeSpans = [];
    let s = escapeHtml(text).replace(/`([^`\n]+)`/g, (_, code) => {
        const idx = codeSpans.length;
        codeSpans.push(`<code>${code}</code>`);
        return `\u0000CODE${idx}\u0000`;
    });

    // Links: [label](url)
    s = s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_, label, url) => {
        const safeUrl = url.replace(/"/g, '&quot;');
        if (/^(https?:|mailto:)/i.test(safeUrl)) {
            return `<a href="${safeUrl}" target="_blank" rel="noreferrer">${label}</a>`;
        }
        // Local file:// links aren't clickable on mobile; show as clean bold/code label
        return `<code>${label}</code>`;
    });

    // Bold, italic, strikethrough
    s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
    s = s.replace(/__([^_]+)__/g, '<strong>$1</strong>');
    s = s.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>');
    s = s.replace(/~~([^~]+)~~/g, '<del>$1</del>');

    // Restore inline code spans
    s = s.replace(/\u0000CODE(\d+)\u0000/g, (_, i) => codeSpans[Number(i)] || '');
    return s;
}

/**
 * Convert agent Markdown reply into clean whitelisted HTML matching antigravity-dom.mjs
 * (renders cleanly in both Web .sc-prose and Android HtmlCompat.fromHtml).
 */
export function markdownToHtml(md) {
    if (!md) return '';
    const src = String(md).replace(/\r\n/g, '\n').trim();
    if (!src) return '';

    const lines = src.split('\n');
    const out = [];
    let inCode = false;
    let codeBuf = [];
    let listType = null; // 'ul' | 'ol'
    let paraBuf = [];
    let tableRows = [];

    const flushPara = () => {
        if (paraBuf.length === 0) return;
        out.push(`<p>${paraBuf.map(renderInlineMarkdown).join('<br>')}</p>`);
        paraBuf = [];
    };
    const flushList = () => {
        if (!listType) return;
        out.push(`</${listType}>`);
        listType = null;
    };
    const flushTable = () => {
        if (tableRows.length === 0) return;
        const rows = tableRows.filter(r => !/^\s*\|?[\s:-]+(?:\|[\s:-]+)+\|?\s*$/.test(r));
        if (rows.length > 0) {
            const parseCells = (r) => r.replace(/^\s*\|/, '').replace(/\|\s*$/, '').split('|').map(c => c.trim());
            const head = parseCells(rows[0]);
            let html = '<table><thead><tr>' + head.map(c => `<th>${renderInlineMarkdown(c)}</th>`).join('') + '</tr></thead>';
            if (rows.length > 1) {
                html += '<tbody>' + rows.slice(1).map(r =>
                    '<tr>' + parseCells(r).map(c => `<td>${renderInlineMarkdown(c)}</td>`).join('') + '</tr>'
                ).join('') + '</tbody>';
            }
            html += '</table>';
            out.push(html);
        }
        tableRows = [];
    };

    for (const line of lines) {
        // Fenced code block
        if (/^\s*```/.test(line)) {
            if (inCode) {
                out.push(`<pre><code>${escapeHtml(codeBuf.join('\n'))}</code></pre>`);
                codeBuf = [];
                inCode = false;
            } else {
                flushPara(); flushList(); flushTable();
                inCode = true;
            }
            continue;
        }
        if (inCode) {
            codeBuf.push(line);
            continue;
        }

        // Table row
        if (/^\s*\|.+\|\s*$/.test(line)) {
            flushPara(); flushList();
            tableRows.push(line);
            continue;
        } else if (tableRows.length > 0) {
            flushTable();
        }

        // Blank line
        if (!line.trim()) {
            flushPara(); flushList();
            continue;
        }

        // Horizontal rule
        if (/^\s*([-*_])\1{2,}\s*$/.test(line)) {
            flushPara(); flushList();
            out.push('<hr>');
            continue;
        }

        // Heading
        const hm = line.match(/^\s*(#{1,6})\s+(.+)$/);
        if (hm) {
            flushPara(); flushList();
            const lvl = hm[1].length;
            out.push(`<h${lvl}>${renderInlineMarkdown(hm[2].trim())}</h${lvl}>`);
            continue;
        }

        // Blockquote
        const bq = line.match(/^\s*>\s?(.*)$/);
        if (bq) {
            flushPara(); flushList();
            out.push(`<blockquote>${renderInlineMarkdown(bq[1])}</blockquote>`);
            continue;
        }

        // Unordered list item
        const ulm = line.match(/^\s*[-*+]\s+(.+)$/);
        if (ulm) {
            flushPara();
            if (listType !== 'ul') { flushList(); out.push('<ul>'); listType = 'ul'; }
            out.push(`<li>${renderInlineMarkdown(ulm[1])}</li>`);
            continue;
        }

        // Ordered list item
        const olm = line.match(/^\s*\d+\.\s+(.+)$/);
        if (olm) {
            flushPara();
            if (listType !== 'ol') { flushList(); out.push('<ol>'); listType = 'ol'; }
            out.push(`<li>${renderInlineMarkdown(olm[1])}</li>`);
            continue;
        }

        // Regular paragraph line
        flushList();
        paraBuf.push(line);
    }

    if (inCode && codeBuf.length) {
        out.push(`<pre><code>${escapeHtml(codeBuf.join('\n'))}</code></pre>`);
    }
    flushPara(); flushList(); flushTable();
    return out.join('\n');
}

function cleanUserContent(raw) {
    if (!raw) return '';
    const str = String(raw);
    const reqMatch = str.match(/<USER_REQUEST>\s*([\s\S]*?)\s*<\/USER_REQUEST>/);
    if (reqMatch) return reqMatch[1].trim();
    // Skip pure context summary / internal system handoffs
    if (/^\s*<CONTEXT_SUMMARY>/.test(str)) return '';
    return str
        .replace(/<ADDITIONAL_METADATA>[\s\S]*?<\/ADDITIONAL_METADATA>/g, '')
        .replace(/<USER_SETTINGS_CHANGE>[\s\S]*?<\/USER_SETTINGS_CHANGE>/g, '')
        .trim();
}

/**
 * Extract uploaded image URLs from Antigravity's <ADDITIONAL_METADATA> block
 * (e.g. "- C:/Users/.../brain/<convId>/.user_uploaded/media_xxx.jpg") so mobile
 * renders every user-uploaded image natively inside chat bubbles!
 */
function extractUserImages(raw, fallbackConvId) {
    if (!raw) return [];
    const str = String(raw);
    const urls = [];
    const seen = new Set();
    const imgExtRe = /\.(png|jpe?g|webp|gif|bmp)$/i;

    const addUrl = (u) => {
        if (u && !seen.has(u)) {
            seen.add(u);
            urls.push(u);
        }
    };

    const metaMatch = str.match(/<ADDITIONAL_METADATA>([\s\S]*?)<\/ADDITIONAL_METADATA>/);
    const searchPool = metaMatch ? metaMatch[1] : str;
    for (const line of searchPool.split(/\r?\n/)) {
        const m = line.match(/^\s*-\s+(.+?)\s*$/);
        if (!m) continue;
        const p = m[1].trim().replace(/^file:\/+/i, '');
        if (!imgExtRe.test(p)) continue;
        const norm = p.replace(/\\/g, '/');
        const uploadedMatch = norm.match(/\/brain\/([^/]+)\/\.user_uploaded\/([^/]+)$/i);
        if (uploadedMatch) {
            const cid = uploadedMatch[1];
            const fname = uploadedMatch[2];
            addUrl(`/api/chat/media/${encodeURIComponent(cid)}/${encodeURIComponent(fname)}`);
            continue;
        }
        const localUploadMatch = norm.match(/\/uploads\/([^/]+)$/i);
        if (localUploadMatch) {
            addUrl(`/uploads/${encodeURIComponent(localUploadMatch[1])}`);
            continue;
        }
        if (fallbackConvId && norm.includes('.user_uploaded/')) {
            const fname = basename(norm);
            if (fname && imgExtRe.test(fname)) {
                addUrl(`/api/chat/media/${encodeURIComponent(fallbackConvId)}/${encodeURIComponent(fname)}`);
            }
        }
    }
    return urls;
}

function summarizeToolCall(tc) {
    const name = tc?.name || '';
    const args = tc?.args || {};
    const unquote = (v) => {
        if (typeof v !== 'string') return '';
        const s = v.trim();
        if (s.startsWith('"') && s.endsWith('"')) {
            try { return JSON.parse(s); } catch { return s.slice(1, -1); }
        }
        return s;
    };

    if (/^(read_file|view_file|find_by_name|grep_search|list_dir|search_web)/i.test(name)) {
        const p = unquote(args.Path || args.path || args.query || '');
        const label = p ? basename(p) || p.slice(0, 60) : name;
        return { kind: 'explore', text: `读取 ${label}` };
    }
    if (/^(edit_file|write_file|replace_file_content|multi_replace)/i.test(name)) {
        const p = unquote(args.Path || args.path || args.TargetFile || '');
        const label = p ? basename(p) || p.slice(0, 60) : name;
        return { kind: 'edit', text: `编辑 ${label}` };
    }
    if (/^(run_command|execute)/i.test(name)) {
        const summary = unquote(args.toolSummary || args.CommandLine || '');
        return { kind: 'run', text: `执行 ${summary.slice(0, 80) || '命令'}` };
    }
    if (/^(update_focus|update_steps|manage_task|schedule)/i.test(name)) {
        return null; // internal UI meta calls — keep activity timeline clean
    }
    return { kind: 'step', text: name };
}

function locateTranscriptPaths(conversationId) {
    if (!conversationId) return null;
    for (const brainDir of getBrainDirs()) {
        const logDir = join(brainDir, conversationId, '.system_generated', 'logs');
        const compactPath = join(logDir, 'transcript.jsonl');
        if (existsSync(compactPath)) {
            const fullPath = join(logDir, 'transcript_full.jsonl');
            return {
                compactPath,
                fullPath: existsSync(fullPath) ? fullPath : null,
                convDir: join(brainDir, conversationId),
            };
        }
    }
    return null;
}

/**
 * Parse one conversation's transcript.jsonl (with targeted full-line lookup from
 * transcript_full.jsonl when an assistant or user message has truncated content).
 */
export function readTranscriptById(conversationId) {
    const paths = locateTranscriptPaths(conversationId);
    if (!paths) return null;

    let st;
    try { st = statSync(paths.compactPath); } catch { return null; }

    const cached = parseCache.get(paths.compactPath);
    if (cached && cached.mtimeMs === st.mtimeMs && cached.size === st.size) {
        return cached.data;
    }

    let rawLines;
    try {
        rawLines = readFileSync(paths.compactPath, 'utf-8').split(/\r?\n/);
    } catch {
        return null;
    }

    let fullLines = null;
    const getFullLine = (lineIdx) => {
        if (!paths.fullPath) return null;
        if (fullLines === null) {
            try { fullLines = readFileSync(paths.fullPath, 'utf-8').split(/\r?\n/); }
            catch { fullLines = []; }
        }
        const raw = fullLines[lineIdx];
        if (!raw) return null;
        try { return JSON.parse(raw); } catch { return null; }
    };

    const messages = [];
    let latestModel = '';
    let firstUserText = '';
    let currentAgent = null;
    const runningTaskIds = new Set();
    const timerTaskIds = new Set();
    const pendingToolQueue = [];

    const unquoteStr = (v) => {
        if (typeof v !== 'string') return '';
        const s = v.trim();
        if (s.startsWith('"') && s.endsWith('"')) {
            try { return JSON.parse(s); } catch { return s.slice(1, -1); }
        }
        return s;
    };

    const parseStepsArg = (rawSteps, lineIdx) => {
        if (Array.isArray(rawSteps)) return rawSteps;
        if (typeof rawSteps === 'string') {
            try {
                const parsed = JSON.parse(rawSteps);
                if (Array.isArray(parsed)) return parsed;
            } catch {
                // Might have been truncated in compact transcript; fall back to full line
                const full = getFullLine(lineIdx);
                if (Array.isArray(full?.tool_calls)) {
                    const tcFull = full.tool_calls.find(t => t?.name === 'update_steps');
                    const fullSteps = tcFull?.args?.steps;
                    if (Array.isArray(fullSteps)) return fullSteps;
                    if (typeof fullSteps === 'string') {
                        try {
                            const p2 = JSON.parse(fullSteps);
                            if (Array.isArray(p2)) return p2;
                        } catch { /* ignore */ }
                    }
                }
            }
        }
        return null;
    };

    const flushAgent = (isFinalTurn = false) => {
        if (!currentAgent) return;
        const textHtml = currentAgent.proseParts.map(markdownToHtml).filter(Boolean).join('\n');
        const stepCount = currentAgent.activity.length;
        const worked = stepCount > 0
            ? `已执行 ${stepCount} 个步骤`
            : (currentAgent.steps.length > 0 ? '任务进度' : (currentAgent.hasThinking ? '已思考' : ''));
        // Only expose live timer / runningTasks / working state on the latest turn
        const activeTimer = isFinalTurn && currentAgent.timer && currentAgent.timer.endAtMs > Date.now()
            ? currentAgent.timer
            : null;
        const activeTasks = isFinalTurn ? runningTaskIds.size : 0;
        const isWorking = isFinalTurn && currentAgent.lastWasToolCall && !activeTimer;

        if (textHtml || stepCount > 0 || currentAgent.steps.length > 0 || activeTimer || activeTasks > 0 || isWorking) {
            messages.push({
                role: 'agent',
                working: isWorking,
                worked,
                activity: currentAgent.activity.slice(-30),
                steps: currentAgent.steps,
                focus: isFinalTurn ? currentAgent.focus : '',
                timer: activeTimer,
                runningTasks: activeTasks,
                text: textHtml,
                changes: null,
                actions: [],
            });
        }
        currentAgent = null;
    };

    for (let i = 0; i < rawLines.length; i++) {
        const line = rawLines[i];
        if (!line || line[0] !== '{') continue;
        let entry;
        try { entry = JSON.parse(line); } catch { continue; }

        if (entry.type === 'USER_INPUT' && entry.source === 'USER_EXPLICIT') {
            flushAgent(false);
            let content = entry.content;
            if (Array.isArray(entry.truncated_fields) && entry.truncated_fields.includes('content')) {
                const full = getFullLine(i);
                if (full?.content) content = full.content;
            }
            const userText = cleanUserContent(content);
            const userImages = extractUserImages(content, conversationId);
            if (userText || userImages.length > 0) {
                if (!firstUserText) firstUserText = userText || '[图片]';
                messages.push({
                    role: 'user',
                    text: userText.slice(0, 32000),
                    ...(userImages.length > 0 ? { images: userImages } : {}),
                });
            }
            continue;
        }

        // Track background task launch entries (MUST have status === 'RUNNING' and start cleanly
        // at line 2 right after "Created At:" so normal command stdout quoting logs never false-positives!)
        if (entry.type === 'GENERIC' && typeof entry.content === 'string') {
            const toolName = pendingToolQueue.shift() || '';
            if (entry.status === 'RUNNING') {
                const tidMatch = entry.content.match(/^Created At:[^\n]*\r?\nTool is running as a background task with task id:\s*([0-9a-f-]+\/task-\d+)/i);
                if (tidMatch) {
                    const tid = tidMatch[1].trim();
                    if (toolName === 'schedule') {
                        timerTaskIds.add(tid);
                    } else {
                        runningTaskIds.add(tid);
                    }
                }
            }
            continue;
        }

        // System wakeup (timer fired, background task completed, or server restart)
        if (entry.source === 'SYSTEM') {
            let sysContent = entry.content;
            if (Array.isArray(entry.truncated_fields) && entry.truncated_fields.includes('content')) {
                const full = getFullLine(i);
                if (full?.content) sysContent = full.content;
            }
            const sysText = typeof sysContent === 'string' ? sysContent : '';
            const isStillRunningHeartbeat = /Background command is still running/i.test(sysText);
            if (/All your subagents and background tasks have been stopped/i.test(sysText)) {
                runningTaskIds.clear();
                timerTaskIds.clear();
            } else if (!isStillRunningHeartbeat) {
                const finMatch = sysText.match(/Task id\s+"([^"]+)"\s+finished/i);
                if (finMatch) {
                    runningTaskIds.delete(finMatch[1]);
                    timerTaskIds.delete(finMatch[1]);
                }
                const senderMatch = sysText.match(/sender=([^\s]+)/i);
                if (senderMatch) {
                    runningTaskIds.delete(senderMatch[1]);
                    timerTaskIds.delete(senderMatch[1]);
                }
            }
            if (currentAgent && !isStillRunningHeartbeat) {
                currentAgent.timer = null;
            }
            continue;
        }

        if (entry.type === 'PLANNER_RESPONSE' && entry.source === 'MODEL') {
            if (entry.model) latestModel = formatModelId(entry.model);
            if (!currentAgent) {
                currentAgent = {
                    proseParts: [],
                    activity: [],
                    seenSteps: new Set(),
                    steps: [],
                    focus: '',
                    timer: null,
                    hasThinking: false,
                    lastWasToolCall: false,
                };
            }
            if (entry.thinking) currentAgent.hasThinking = true;

            const hasTools = Array.isArray(entry.tool_calls) && entry.tool_calls.length > 0;
            currentAgent.lastWasToolCall = hasTools;
            pendingToolQueue.length = 0;

            if (hasTools) {
                for (const tc of entry.tool_calls) {
                    const tcName = tc?.name || '';
                    pendingToolQueue.push(tcName);
                    if (tcName === 'update_steps') {
                        const parsedSteps = parseStepsArg(tc?.args?.steps, i);
                        if (parsedSteps && parsedSteps.length > 0) {
                            currentAgent.steps = parsedSteps
                                .filter(s => s && typeof s.title === 'string' && s.title.trim())
                                .map(s => ({
                                    title: s.title.trim(),
                                    status: String(s.status || 'pending').trim().toLowerCase(),
                                }));
                        }
                        continue;
                    }
                    if (tcName === 'update_focus') {
                        const f = unquoteStr(tc?.args?.focus || '');
                        if (f) currentAgent.focus = f;
                        continue;
                    }
                    if (tcName === 'schedule') {
                        const durSec = parseInt(unquoteStr(String(tc?.args?.DurationSeconds || '')), 10);
                        const createdMs = Date.parse(entry.created_at || entry.timestamp || '');
                        if (durSec > 0 && Number.isFinite(createdMs)) {
                            currentAgent.timer = {
                                durationSec: durSec,
                                endAtMs: createdMs + durSec * 1000,
                            };
                        }
                        continue;
                    }
                    if (tcName === 'manage_task') {
                        const act = unquoteStr(tc?.args?.Action || '').toLowerCase();
                        const killId = unquoteStr(tc?.args?.TaskId || '');
                        if (act === 'kill') {
                            currentAgent.timer = null;
                            if (killId) {
                                runningTaskIds.delete(killId);
                                timerTaskIds.delete(killId);
                            }
                        }
                        continue;
                    }
                    const step = summarizeToolCall(tc);
                    if (step && !currentAgent.seenSteps.has(step.text)) {
                        currentAgent.seenSteps.add(step.text);
                        currentAgent.activity.push(step);
                    }
                }
            }

            if (entry.content) {
                let content = entry.content;
                if (Array.isArray(entry.truncated_fields) && entry.truncated_fields.includes('content')) {
                    const full = getFullLine(i);
                    if (full?.content) content = full.content;
                }
                const trimmed = String(content).trim();
                if (trimmed) {
                    currentAgent.proseParts.push(trimmed);
                    // A visible text reply without tool calls means the turn yielded to the user (or timer)
                    if (!hasTools) currentAgent.lastWasToolCall = false;
                }
            }
        }
    }
    flushAgent(true);

    // Derive clean title
    let title = firstUserText.replace(/\s+/g, ' ').trim().slice(0, 60);
    if (!title) {
        const taskPath = join(paths.convDir, 'task.md');
        if (existsSync(taskPath)) {
            try {
                const firstLine = readFileSync(taskPath, 'utf-8').split(/\r?\n/).find(l => l.trim());
                if (firstLine) title = firstLine.replace(/^#+\s*/, '').trim().slice(0, 60);
            } catch { /* ignore */ }
        }
    }

    const data = {
        found: messages.length > 0,
        conversationId,
        title: title || conversationId.slice(0, 8),
        model: latestModel,
        messages,
        updatedAt: st.mtimeMs,
    };

    parseCache.set(paths.compactPath, { mtimeMs: st.mtimeMs, size: st.size, data });
    while (parseCache.size > MAX_PARSE_CACHE) {
        const oldestKey = parseCache.keys().next().value;
        parseCache.delete(oldestKey);
    }
    return data;
}

/**
 * List local Antigravity conversations from ~/.gemini/antigravity/brain/,
 * sorted newest first.
 */
export function listLocalConversations(limit = 50) {
    const entries = [];
    const seen = new Set();

    for (const brainDir of getBrainDirs()) {
        let subdirs;
        try { subdirs = readdirSync(brainDir, { withFileTypes: true }); } catch { continue; }
        for (const d of subdirs) {
            if (!d.isDirectory()) continue;
            const id = d.name;
            if (seen.has(id) || !/^[0-9a-f-]{8,}$/i.test(id)) continue;
            const tPath = join(brainDir, id, '.system_generated', 'logs', 'transcript.jsonl');
            if (!existsSync(tPath)) continue;
            try {
                const st = statSync(tPath);
                seen.add(id);
                entries.push({ id, mtimeMs: st.mtimeMs });
            } catch { /* ignore */ }
        }
    }

    entries.sort((a, b) => b.mtimeMs - a.mtimeMs);
    const out = [];
    for (const e of entries.slice(0, limit)) {
        const parsed = readTranscriptById(e.id);
        if (parsed && parsed.messages.length > 0) {
            out.push({
                id: e.id,
                title: parsed.title,
                updatedAt: e.mtimeMs,
                messageCount: parsed.messages.length,
            });
        }
    }
    return out;
}

/**
 * Match visible DOM messages against the most recently modified local transcripts
 * when the CDP URL/DOM does not expose a conversation UUID directly.
 */
export function matchTranscriptFromDom(domModel) {
    if (domModel?.conversationId) {
        const direct = readTranscriptById(domModel.conversationId);
        if (direct && direct.messages.length > 0) return direct;
    }

    const domMsgs = domModel?.messages || [];
    if (domMsgs.length === 0) return null;

    // Build normalized snippets from the last couple of user/agent DOM messages
    const norm = (s) => String(s || '').replace(/<[^>]*>/g, '').replace(/\s+/g, ' ').trim();
    const probes = [];
    for (let i = domMsgs.length - 1; i >= 0 && probes.length < 3; i--) {
        const t = norm(domMsgs[i].text);
        if (t.length >= 12) probes.push({ role: domMsgs[i].role, snippet: t.slice(0, 60) });
    }
    if (probes.length === 0) return null;

    const recent = listLocalConversations(15);
    for (const c of recent) {
        const parsed = readTranscriptById(c.id);
        if (!parsed) continue;
        const matched = probes.some(p =>
            parsed.messages.some(m => m.role === p.role && norm(m.text).includes(p.snippet))
        );
        if (matched) return parsed;
    }
    return null;
}
