/**
 * Live Chat Stream - Captures the Antigravity chat via CDP
 * 
 * Based on Antigravity-Shit-Chat-master approach:
 * - Finds execution contexts in webviews
 * - Locates the #cascade element (chat container)
 * - Captures and streams HTML changes
 */

import WebSocket from 'ws';
import * as TelegramBot from './telegram-bot.mjs';
import * as Config from './config.mjs';
import { clickElementByXPath, getPreferredWorkspace, candidatePorts } from './cdp-client.mjs';
import { extractStructured, extractConversations, switchConversation, newConversation, hydrateFullHistory } from './antigravity-dom.mjs';
import * as TranscriptReader from './transcript-reader.mjs';

// Notification state tracker (avoids duplicate alerts)
let lastNotifState = { inputNeeded: false, error: false, dialogError: false };
let lastHtmlForNotif = '';
let unchangedCount = 0;
let agentWasActive = false;
let recentlyClickedXpaths = new Set();
let autoAcceptCallback = null;
let debugCallback = null;
let errorCallback = null;
let notifyCallback = null;

export function setAutoAcceptCallback(cb) { autoAcceptCallback = cb; }
export function setDebugCallback(cb) { debugCallback = cb; }
export function setErrorCallback(cb) { errorCallback = cb; }
/** Fired on agent-status transitions ({ kind, message }) so the server can push
 *  them to mobile clients (input_needed | complete | error). Independent of Telegram. */
export function setNotifyCallback(cb) { notifyCallback = cb; }

const CDP_PORTS = [9222, 9333, 9000, 9001, 9002, 9003];

// State
let connection = null;
let onChatUpdate = null;
let pollInterval = null;
let lastHash = null;
let streamPollMs = 2000;
let reconnecting = false;

// Per-conversation full-history cache (survives virtualized unmounting & switch transitions)
const MAX_CACHED_CONVOS = 30;
const conversationCache = new Map(); // convId -> { messages, model, title, hydrated, updatedAt }
let lastActiveConvId = null;
let selectedConversationId = null; // explicitly chosen conversation from mobile or detected on desktop
let lastObservedDomConvId = null;
let pendingSwitch = null; // { id, at }
let lastNewConvoAt = 0;

/**
 * Fuse authoritative 100%-complete local transcript.jsonl history with live CDP DOM
 * (preserving live working spinner, clickable action buttons/xpaths, ask-prompts, and artifacts).
 */
function fuseDomWithTranscript(domModel) {
    const isFreshNewConvo = Date.now() - lastNewConvoAt < 6000;
    const domConvId = domModel?.conversationId || null;

    // Track desktop-side conversation switches automatically (unless mobile just initiated a switch)
    const switchInFlight = pendingSwitch && (Date.now() - pendingSwitch.at < 8000);
    if (domConvId && domConvId !== lastObservedDomConvId) {
        lastObservedDomConvId = domConvId;
        if (!switchInFlight || domConvId === pendingSwitch.id) {
            selectedConversationId = domConvId;
            if (pendingSwitch && domConvId === pendingSwitch.id) pendingSwitch = null;
        }
    }

    if (isFreshNewConvo && (!domModel?.messages || domModel.messages.length === 0)) {
        return domModel;
    }

    // 1. Resolve matching local transcript
    let transcript = null;
    if (switchInFlight && pendingSwitch?.id) {
        transcript = TranscriptReader.readTranscriptById(pendingSwitch.id);
    }
    if (!transcript && domConvId) {
        transcript = TranscriptReader.readTranscriptById(domConvId);
    }
    if (!transcript && domModel?.messages?.length > 0) {
        transcript = TranscriptReader.matchTranscriptFromDom(domModel);
        if (transcript) {
            selectedConversationId = transcript.conversationId;
        }
    }
    if (!transcript && selectedConversationId) {
        transcript = TranscriptReader.readTranscriptById(selectedConversationId);
    }
    if (!transcript && (!domModel || !domModel.messages || domModel.messages.length === 0)) {
        const recent = TranscriptReader.listLocalConversations(1);
        if (recent.length > 0) {
            transcript = TranscriptReader.readTranscriptById(recent[0].id);
            if (transcript) selectedConversationId = transcript.conversationId;
        }
    }

    // If no local transcript exists (e.g. legacy 1.x or unsaved draft), fall back to DOM + cache
    if (!transcript || !transcript.messages || transcript.messages.length === 0) {
        return domModel ? mergeWithCache(domModel) : null;
    }

    // 2. Clone full transcript messages and overlay live CDP state when viewing the same conversation
    const messages = transcript.messages.map(m => ({ ...m }));
    const sameAsDom = Boolean(domModel?.found && (!domConvId || domConvId === transcript.conversationId));
    const norm = (s) => String(s || '').replace(/<[^>]*>/g, '').replace(/\s+/g, ' ').trim();

    if (sameAsDom && Array.isArray(domModel.messages) && domModel.messages.length > 0) {
        const domTail = domModel.messages[domModel.messages.length - 1];
        const trTail = messages[messages.length - 1];

        if (domTail.role === 'user') {
            const domNorm = norm(domTail.text);
            const trNorm = trTail?.role === 'user' ? norm(trTail.text) : '';
            if (domNorm && domNorm !== trNorm && !trNorm.includes(domNorm.slice(0, 40))) {
                messages.push(domTail);
            }
        } else if (domTail.role === 'agent') {
            if (trTail && trTail.role === 'agent') {
                // Overlay live working indicator, clickable action buttons (with real xpaths!), changes & running tasks
                trTail.working = Boolean(domTail.working);
                if (domTail.worked) trTail.worked = domTail.worked;
                if (domTail.actions?.length) trTail.actions = domTail.actions;
                if (domTail.changes) trTail.changes = domTail.changes;
                if (domTail.runningTasks > 0) {
                    trTail.runningTasks = domTail.runningTasks;
                } else if (domTail.runningTasks === 0 && !trTail.runningTasks) {
                    trTail.runningTasks = 0;
                }
                // If agent is actively streaming text not yet flushed to transcript.jsonl, show the newer tail
                if (domTail.working && domTail.text) {
                    const domPlain = norm(domTail.text);
                    const trPlain = norm(trTail.text);
                    if (domPlain.length > 10 && !trPlain.includes(domPlain.slice(-40))) {
                        trTail.text = trTail.text ? `${trTail.text}\n${domTail.text}` : domTail.text;
                    }
                }
            } else {
                // Transcript ends with user message, agent just started replying in DOM
                messages.push(domTail);
            }
        }
    }

    const fused = {
        found: true,
        hydrated: true,
        hasEarlier: false,
        source: sameAsDom ? 'transcript+cdp' : 'transcript',
        version: domModel?.version || '2.42',
        conversationId: transcript.conversationId,
        title: (sameAsDom && domModel?.title) ? domModel.title : transcript.title,
        model: (sameAsDom && domModel?.model) ? domModel.model : transcript.model,
        messages,
        prompt: sameAsDom ? (domModel?.prompt || null) : null,
        artifact: sameAsDom ? (domModel?.artifact || null) : null,
    };

    lastActiveConvId = fused.conversationId;
    saveToCache(fused.conversationId, {
        messages: fused.messages,
        model: fused.model,
        title: fused.title,
        hydrated: true,
        updatedAt: Date.now(),
    });
    return fused;
}

function msgFingerprint(m) {
    const plain = (m?.text || '').replace(/<[^>]*>/g, '').replace(/\s+/g, ' ').trim();
    return `${m?.role || ''}|${plain.slice(0, 140)}|${plain.length}|${(m?.worked || '').slice(0, 40)}|img:${m?.images?.length || 0}`;
}

/**
 * Stitch previously cached earlier messages with the currently visible live DOM tail
 * so Antigravity's virtual scrolling never wipes earlier chat turns.
 */
function stitchMessages(cachedMsgs, liveMsgs) {
    if (!cachedMsgs || cachedMsgs.length === 0) return liveMsgs;
    if (!liveMsgs || liveMsgs.length === 0) return cachedMsgs;

    // If live already contains >= cached and starts from the same first turn, live is complete
    if (liveMsgs.length >= cachedMsgs.length && msgFingerprint(liveMsgs[0]) === msgFingerprint(cachedMsgs[0])) {
        return liveMsgs;
    }

    const cKeys = cachedMsgs.map(msgFingerprint);
    const lKeys = liveMsgs.map(msgFingerprint);

    // 1. Try matching the start of liveMsgs inside cachedMsgs (normal case: virtualized tail)
    const firstLiveKey = lKeys[0];
    let anchorIdx = cKeys.lastIndexOf(firstLiveKey);
    if (anchorIdx === -1 && liveMsgs.length >= 2) {
        // First visible turn might have changed slightly; match the second turn
        const idx2 = cKeys.lastIndexOf(lKeys[1]);
        if (idx2 >= 1) anchorIdx = idx2 - 1;
    }

    if (anchorIdx >= 0) {
        // Keep cached prefix [0 .. anchorIdx - 1] and replace [anchorIdx .. end] with fresh liveMsgs
        const prefix = cachedMsgs.slice(0, anchorIdx);
        // Preserve any richer text on overlapped turns if live had partial content
        const mergedTail = liveMsgs.map((lm, i) => {
            const cm = cachedMsgs[anchorIdx + i];
            if (cm && cm.role === lm.role && !lm.working && (cm.text || '').length > (lm.text || '').length + 80) {
                return { ...lm, text: cm.text };
            }
            return lm;
        });
        return [...prefix, ...mergedTail];
    }

    // 2. If live is strictly shorter and overlaps at the prefix (user scrolled up to top)
    if (cKeys[0] === lKeys[0] && liveMsgs.length < cachedMsgs.length) {
        const merged = cachedMsgs.slice();
        for (let i = 0; i < liveMsgs.length; i++) merged[i] = liveMsgs[i];
        return merged;
    }

    // 3. No overlap found (e.g., conversation jumped or completely changed):
    // If live has very few messages compared to a hydrated cache for the SAME convId,
    // check if any live message exists in cache; otherwise prefer live.
    const cSet = new Set(cKeys);
    const anyShared = lKeys.some(k => cSet.has(k));
    if (anyShared && liveMsgs.length < cachedMsgs.length) {
        const result = cachedMsgs.slice();
        for (let i = 0; i < liveMsgs.length; i++) {
            if (!cSet.has(lKeys[i])) result.push(liveMsgs[i]);
        }
        return result;
    }

    return liveMsgs;
}

function saveToCache(convId, entry) {
    if (!convId) return;
    if (conversationCache.has(convId)) conversationCache.delete(convId);
    conversationCache.set(convId, entry);
    while (conversationCache.size > MAX_CACHED_CONVOS) {
        const oldestKey = conversationCache.keys().next().value;
        conversationCache.delete(oldestKey);
    }
}

function mergeWithCache(rawModel) {
    if (!rawModel || !rawModel.found) return rawModel;

    const convId = rawModel.conversationId || (pendingSwitch && Date.now() - pendingSwitch.at < 5000 ? pendingSwitch.id : null) || '__default__';
    const cached = conversationCache.get(convId);
    const isFreshNewConvo = Date.now() - lastNewConvoAt < 6000;
    const liveMsgs = Array.isArray(rawModel.messages) ? rawModel.messages : [];

    // Clear stale pendingSwitch once live DOM confirms the target conversation
    if (pendingSwitch && rawModel.conversationId === pendingSwitch.id && liveMsgs.length > 0) {
        pendingSwitch = null;
    }

    // If DOM temporarily reports 0 messages (e.g., React re-rendering or switching)
    // and we didn't just click "New Conversation", serve cached messages instead of wiping UI!
    if (liveMsgs.length === 0) {
        if (!isFreshNewConvo && cached && cached.messages.length > 0) {
            return {
                ...rawModel,
                conversationId: convId === '__default__' ? rawModel.conversationId : convId,
                title: rawModel.title || cached.title || '',
                model: rawModel.model || cached.model || '',
                messages: cached.messages,
                hasEarlier: cached.hydrated ? false : Boolean(rawModel.hasEarlier),
                fromCache: true,
            };
        }
        return rawModel;
    }

    let finalMessages = liveMsgs;
    let hydrated = Boolean(rawModel.hydrated);

    if (rawModel.hydrated) {
        // Hydrated full sweep: stitch with cache only if cache somehow had even more turns
        finalMessages = (cached && cached.messages.length > liveMsgs.length)
            ? stitchMessages(cached.messages, liveMsgs)
            : liveMsgs;
        hydrated = true;
    } else if (cached && cached.messages.length > 0) {
        finalMessages = stitchMessages(cached.messages, liveMsgs);
        hydrated = cached.hydrated;
    }

    lastActiveConvId = convId;
    saveToCache(convId, {
        messages: finalMessages,
        model: rawModel.model || cached?.model || '',
        title: rawModel.title || cached?.title || '',
        hydrated,
        updatedAt: Date.now(),
    });

    return {
        ...rawModel,
        conversationId: convId === '__default__' ? rawModel.conversationId : convId,
        title: rawModel.title || cached?.title || '',
        messages: finalMessages,
        hasEarlier: hydrated ? false : Boolean(rawModel.hasEarlier),
    };
}

function scoreStructuredModel(model) {
    if (!model || !model.found) return -1;
    let score = 1;
    if (model.messages?.length > 0) score += 100 + Math.min(model.messages.length, 50);
    if (model.prompt) score += 40;
    if (model.artifact?.open) score += 30;
    if (model.conversationId) score += 20;
    if (model.model) score += 5;
    return score;
}

/**
 * Simple hash function
 */
function hashString(str) {
    let hash = 0;
    for (let i = 0; i < str.length; i++) {
        hash = ((hash << 5) - hash) + str.charCodeAt(i);
        hash = hash & hash;
    }
    return hash.toString(36);
}

/**
 * Find CDP workbench targets
 * If a preferred workspace is configured, filters to that workspace's window
 */
async function findTargets() {
    const targets = [];
    const preferred = getPreferredWorkspace();
    const ports = Array.from(new Set([...(candidatePorts?.() || []), ...CDP_PORTS]));

    for (const port of ports) {
        try {
            const res = await fetch(`http://127.0.0.1:${port}/json/list`, {
                signal: AbortSignal.timeout(2000)
            });
            const list = await res.json();

            // Look for workbench pages
            const workbenches = list.filter(t =>
                t.url?.includes('workbench.html') ||
                t.title?.includes('Antigravity') ||
                t.type === 'page'
            );

            workbenches.forEach(t => targets.push({ ...t, port }));
        } catch (e) { /* port not available */ }
    }

    // If preferred workspace is set, filter to matching targets
    if (preferred && targets.length > 0) {
        const preferredTargets = targets.filter(t =>
            t.title?.toLowerCase().startsWith(preferred.toLowerCase() + ' ') ||
            t.title?.toLowerCase().startsWith(preferred.toLowerCase() + ' —') ||
            t.title?.toLowerCase() === preferred.toLowerCase()
        );
        if (preferredTargets.length > 0) {
            console.log(`🎯 Chat stream targeting workspace "${preferred}" (${preferredTargets.length} targets)`);
            return preferredTargets;
        }
        console.log(`⚠️ Preferred workspace "${preferred}" not found in chat targets, using all ${targets.length}`);
    }

    return targets;
}

/**
 * Connect to CDP and track execution contexts (with per-call timeout & close cleanup)
 */
async function connectCDP(wsUrl) {
    const ws = new WebSocket(wsUrl);

    await new Promise((resolve, reject) => {
        ws.on('open', resolve);
        ws.on('error', reject);
        setTimeout(() => reject(new Error('Connection timeout')), 5000);
    });

    let idCounter = 1;
    const contexts = [];
    let cascadeContextId = null;
    const pending = new Map();

    // Call CDP method with timeout & close safety
    const call = (method, params, timeoutMs = 12000) => new Promise((resolve, reject) => {
        if (ws.readyState !== WebSocket.OPEN) {
            return reject(new Error('CDP socket closed'));
        }
        const id = idCounter++;
        const timer = setTimeout(() => {
            if (pending.has(id)) {
                pending.delete(id);
                reject(new Error(`CDP timeout: ${method}`));
            }
        }, timeoutMs);
        pending.set(id, {
            resolve: (v) => { clearTimeout(timer); resolve(v); },
            reject: (e) => { clearTimeout(timer); reject(e); },
        });
        try {
            ws.send(JSON.stringify({ id, method, params }));
        } catch (e) {
            clearTimeout(timer);
            pending.delete(id);
            reject(e);
        }
    });

    // Single message dispatcher for RPC replies + execution context tracking
    ws.on('message', (msg) => {
        try {
            const data = JSON.parse(msg.toString());
            if (data.id && pending.has(data.id)) {
                const p = pending.get(data.id);
                pending.delete(data.id);
                if (data.error) p.reject(new Error(data.error.message));
                else p.resolve(data.result);
                return;
            }
            if (data.method === 'Runtime.executionContextCreated') {
                contexts.push(data.params.context);
            } else if (data.method === 'Runtime.executionContextDestroyed') {
                const idx = contexts.findIndex(c => c.id === data.params.executionContextId);
                if (idx !== -1) contexts.splice(idx, 1);
                if (cascadeContextId === data.params.executionContextId) cascadeContextId = null;
            } else if (data.method === 'Runtime.executionContextsCleared') {
                contexts.length = 0;
                cascadeContextId = null;
            }
        } catch (e) { }
    });

    const rejectAll = (reason) => {
        for (const [, p] of pending) p.reject(new Error(reason));
        pending.clear();
    };

    const cdpObj = {
        ws,
        call,
        contexts,
        isOpen: () => ws.readyState === WebSocket.OPEN,
        getCascadeContextId: () => cascadeContextId,
        setCascadeContextId: (id) => { cascadeContextId = id; },
    };

    ws.on('close', () => {
        rejectAll('CDP socket closed');
        if (connection === cdpObj) connection = null;
    });
    ws.on('error', (err) => {
        rejectAll(err?.message || 'CDP socket error');
        if (connection === cdpObj) connection = null;
    });

    // Enable runtime to receive context events
    await call('Runtime.enable', {});
    await new Promise(r => setTimeout(r, 400)); // Let contexts load

    return cdpObj;
}

/**
 * Find the context that contains #cascade (the chat element)
 */
async function findCascadeContext(cdp) {
    const SCRIPT = `(() => {
        const cascade = document.getElementById('cascade') || document.getElementById('conversation');
        if (!cascade) return { found: false };
        return { 
            found: true,
            hasContent: cascade.children.length > 0
        };
    })()`;

    // Try cached context first
    if (cdp.getCascadeContextId()) {
        try {
            const res = await cdp.call('Runtime.evaluate', {
                expression: SCRIPT,
                returnByValue: true,
                contextId: cdp.getCascadeContextId()
            });
            if (res.result?.value?.found) {
                return cdp.getCascadeContextId();
            }
        } catch (e) {
            cdp.setCascadeContextId(null);
        }
    }

    // Search all contexts
    for (const ctx of cdp.contexts) {
        try {
            const result = await cdp.call('Runtime.evaluate', {
                expression: SCRIPT,
                returnByValue: true,
                contextId: ctx.id
            });
            if (result.result?.value?.found) {
                cdp.setCascadeContextId(ctx.id);
                return ctx.id;
            }
        } catch (e) { }
    }

    return null;
}

/**
 * Capture the chat HTML + CSS from #cascade
 * Returns raw HTML with CSS to preserve exact IDE styling
 */
async function captureChat(cdp, contextId) {
    const SCRIPT = `(async () => {
        const cascade = document.getElementById('cascade') || document.getElementById('conversation');
        if (!cascade) return { error: 'cascade not found' };
        
        // --- PREPARE CLONE ---
        
        // Handle Terminal Canvas elements (xterm.js uses WebGL which can't be captured easily)
        // xterm.js has an accessibility layer that contains the actual text
        const terminalContainers = cascade.querySelectorAll('.xterm, [class*="terminal"], [class*="Terminal"]');
        const terminalTexts = [];
        
        terminalContainers.forEach((container, i) => {
            try {
                let text = '';
                
                // Priority 1: Look for xterm accessibility layer (has actual text)
                const accessibilityLayer = container.querySelector('.xterm-accessibility, [class*="accessibility"]');
                if (accessibilityLayer) {
                    const rows = accessibilityLayer.querySelectorAll('[role="listitem"], div');
                    const lines = [];
                    rows.forEach(row => {
                        const rowText = row.textContent;
                        if (rowText && rowText.trim() && !rowText.includes('{') && !rowText.includes(':')) {
                            lines.push(rowText);
                        }
                    });
                    text = lines.join('\\n');
                }
                
                // Priority 2: Look for xterm-rows (visible text layer)
                if (!text.trim()) {
                    const rowsLayer = container.querySelector('.xterm-rows');
                    if (rowsLayer) {
                        const rows = rowsLayer.querySelectorAll('div > span');
                        const lines = [];
                        rows.forEach(row => {
                            const rowText = row.textContent;
                            // Filter out CSS-like content
                            if (rowText && rowText.trim() && 
                                !rowText.includes('{') && 
                                !rowText.includes('background:') &&
                                !rowText.includes('.xterm')) {
                                lines.push(rowText);
                            }
                        });
                        text = lines.join('\\n');
                    }
                }
                
                // Priority 3: Look for pre/code elements (non-xterm terminals)
                if (!text.trim()) {
                    const preCode = container.querySelector('pre, code');
                    if (preCode) {
                        text = preCode.textContent || '';
                        // Filter out CSS content
                        if (text.includes('.xterm') || text.includes('background:')) {
                            text = '';
                        }
                    }
                }
                
                if (text.trim()) {
                    terminalTexts.push({
                        index: i,
                        text: text.trim(),
                        container: container
                    });
                }
            } catch(e) {}
        });
        
        // --- ANNOTATE INTERACTIVE ELEMENTS WITH XPATH ---
        // Tag every button/expandable with a unique id + xpath so mobile can forward clicks via CDP
        function getXPath(el) {
            if (!el || el === document.body) return '/html/body';
            const parts = [];
            let node = el;
            while (node && node.nodeType === 1) {
                let idx = 1;
                let sib = node.previousElementSibling;
                while (sib) { if (sib.tagName === node.tagName) idx++; sib = sib.previousElementSibling; }
                parts.unshift(node.tagName.toLowerCase() + '[' + idx + ']');
                node = node.parentElement;
            }
            return '/' + parts.join('/');
        }
        let mobileIdCounter = 0;
        const interactiveSelector = 'button, [role="button"], [aria-expanded], [data-collapsed], summary';
        cascade.querySelectorAll(interactiveSelector).forEach(el => {
            const mid = 'mid_' + (mobileIdCounter++);
            el.setAttribute('data-mid', mid);
            el.setAttribute('data-xpath', getXPath(el));
        });

        // Clone the cascade
        const clone = cascade.cloneNode(true);

        
        // --- CONVERT LOCAL IMAGES TO DATA URLs ---
        // IDE file-type icons use local URLs (vscode-file://, file://) that mobile can't access
        // Use fetch() to properly convert them (canvas fails due to cross-origin tainting)
        const origImages = cascade.querySelectorAll('img');
        const clonedImages = clone.querySelectorAll('img');
        const imgPromises = [];
        origImages.forEach((origImg, i) => {
            const clonedImg = clonedImages[i];
            if (!clonedImg) return;
            const src = origImg.src || '';
            // Skip images already accessible via http/data/blob
            if (src.startsWith('data:') || src.startsWith('http://') || src.startsWith('https://') || src.startsWith('blob:')) return;
            if (!src) return;
            // Fetch the image as blob and convert to data URL
            const p = fetch(src)
                .then(res => res.blob())
                .then(blob => new Promise((resolve) => {
                    const reader = new FileReader();
                    reader.onloadend = () => resolve(reader.result);
                    reader.onerror = () => resolve(null);
                    reader.readAsDataURL(blob);
                }))
                .then(dataUrl => {
                    if (dataUrl && clonedImg) {
                        clonedImg.src = dataUrl;
                    }
                })
                .catch(() => {});
            imgPromises.push(p);
        });
        await Promise.all(imgPromises);
        
        // Replace terminal canvases with styled pre elements containing the text
        const clonedTerminals = clone.querySelectorAll('.xterm, [class*="terminal"], [class*="Terminal"]');
        terminalTexts.forEach(item => {
            if (clonedTerminals[item.index]) {
                const terminal = clonedTerminals[item.index];
                
                // Create a styled pre element with the terminal text
                const pre = document.createElement('pre');
                pre.textContent = item.text;
                pre.style.cssText = \`
                    background: #1e1e1e;
                    color: #d4d4d4;
                    font-family: 'Consolas', 'Monaco', 'Courier New', monospace;
                    font-size: 13px;
                    line-height: 1.4;
                    padding: 12px;
                    margin: 0;
                    overflow-x: auto;
                    white-space: pre-wrap;
                    word-break: break-all;
                    border-radius: 6px;
                \`;
                
                // Replace the canvas-based terminal with our text version
                const canvases = terminal.querySelectorAll('canvas');
                if (canvases.length > 0) {
                    // Replace the first canvas's parent or the canvas itself
                    canvases[0].parentNode.replaceChild(pre, canvases[0]);
                    // Remove other canvases (xterm has multiple layers)
                    for (let i = 1; i < canvases.length; i++) {
                        canvases[i].remove();
                    }
                }
            }
        });
        
        // Also handle any remaining canvases (charts, etc.) with the old method
        const remainingCanvases = cascade.querySelectorAll('canvas');
        const canvasReplacements = [];
        remainingCanvases.forEach((canvas, i) => {
            // Skip if already handled by terminal extraction
            if (canvas.closest('.xterm, [class*="terminal"], [class*="Terminal"]')) return;
            
            try {
                if (canvas.width > 0 && canvas.height > 0) {
                    const dataUrl = canvas.toDataURL();
                    if (dataUrl && dataUrl.length > 100) {
                        canvasReplacements.push({ index: i, dataUrl });
                    }
                }
            } catch(e) {}
        });
        
        // Apply non-terminal canvas replacements
        const clonedCanvases = clone.querySelectorAll('canvas');
        canvasReplacements.forEach(item => {
            if (clonedCanvases[item.index]) {
                const img = document.createElement('img');
                img.src = item.dataUrl;
                img.style.display = 'block';
                clonedCanvases[item.index].parentNode.replaceChild(img, clonedCanvases[item.index]);
            }
        });

        // --- MINIMAL CLEANUP ---

        // Find the contenteditable input and remove its parent container
        const contentEditable = clone.querySelector('[contenteditable="true"]');
        if (contentEditable) {
            // Walk up to find a reasonable container (the input bar wrapper)
            let container = contentEditable.parentElement;
            // Go up a few levels to get the whole input area
            for (let i = 0; i < 5 && container && container !== clone; i++) {
                if (container.querySelector('[contenteditable]') && 
                    (container.className.includes('input') || 
                     container.className.includes('Input') ||
                     container.className.includes('Composer') ||
                     container.style.position === 'sticky')) {
                    container.remove();
                    break;
                }
                container = container.parentElement;
            }
            // If we didn't find a good container, just remove the contenteditable itself
            if (clone.querySelector('[contenteditable="true"]')) {
                clone.querySelector('[contenteditable="true"]').remove();
            }
        }
        
        // Remove textarea/input elements
        clone.querySelectorAll('textarea, input').forEach(el => el.remove());
        
        // --- SAFE FOOTER REMOVAL (structural/position-based only, won't affect messages) ---
        
        // Remove feedback buttons ONLY (thumbs up/down - these are truly useless on mobile)
        clone.querySelectorAll('button').forEach(btn => {
            const text = btn.textContent.trim();
            if (text === 'Good' || text === 'Bad') {
                btn.remove();
            }
        });
        
        // Remove by attributes (structural - these can't be in chat messages)
        clone.querySelectorAll('[placeholder]').forEach(el => el.remove());
        clone.querySelectorAll('[data-placeholder]').forEach(el => el.remove());
        clone.querySelectorAll('[contenteditable]').forEach(el => {
            // Remove the contenteditable and walk up to find its container
            let container = el;
            for (let i = 0; i < 5 && container.parentElement && container.parentElement !== clone; i++) {
                container = container.parentElement;
            }
            container.remove();
        });
        
        // Remove by class patterns (structural)
        clone.querySelectorAll('[class*="Composer"], [class*="composer"]').forEach(el => el.remove());
        clone.querySelectorAll('[class*="InputBar"], [class*="inputBar"], [class*="input-bar"]').forEach(el => el.remove());
        clone.querySelectorAll('[class*="ChatInput"], [class*="chatInput"], [class*="chat-input"]').forEach(el => el.remove());
        
        // Remove position:sticky elements (the footer is sticky at bottom)
        clone.querySelectorAll('*').forEach(el => {
            const style = el.getAttribute('style') || '';
            if (style.includes('position: sticky') || style.includes('position:sticky')) {
                el.remove();
            }
        });
        
        // Remove the last child if it looks like an input container (has no actual message content)
        // This catches the footer bar by structure, not by text
        const lastChild = clone.lastElementChild;
        if (lastChild) {
            const hasMessageContent = lastChild.querySelector('[class*="message"], [class*="Message"], [data-message]');
            const hasInputElements = lastChild.querySelector('[contenteditable], [placeholder], button, select');
            if (!hasMessageContent && hasInputElements) {
                lastChild.remove();
            }
        }

        // --- PRE-EXPAND COLLAPSED SECTIONS ---
        // Open all <details> elements so content is visible on mobile
        clone.querySelectorAll('details').forEach(el => el.setAttribute('open', ''));
        
        // Mark all aria-expanded=false elements with a data attribute so mobile can identify and forward clicks
        clone.querySelectorAll('[aria-expanded="false"]').forEach((el, i) => {
            el.setAttribute('data-mobile-expandable', i.toString());
            el.setAttribute('aria-expanded', 'false'); // keep so mobile knows it's collapsed
        });
        // Also tag aria-expanded=true elements so mobile knows they're expanded
        clone.querySelectorAll('[aria-expanded="true"]').forEach((el, i) => {
            el.setAttribute('data-mobile-expandable-open', i.toString());
        });

        // --- CAPTURE CSS ---

        let css = '';
        for (const sheet of document.styleSheets) {
            try { 
                for (const rule of sheet.cssRules) {
                    let text = rule.cssText;
                    text = text.replace(/(^|[\\s,}])body(?=[\\s,{])/gi, '$1#cascade-container');
                    text = text.replace(/(^|[\\s,}])html(?=[\\s,{])/gi, '$1#cascade-container');
                    css += text + '\\n'; 
                }
            } catch (e) { }
        }
        
        const computed = window.getComputedStyle(document.body);
        let variables = ':root {';
        for (let i = 0; i < computed.length; i++) {
            const prop = computed[i];
            if (prop.startsWith('--')) {
                variables += \`\${prop}: \${computed.getPropertyValue(prop)};\`;
            }
        }
        variables += '}';
        
        // Final aggressive scrubbing of inline heights and overflows directly from the HTML string
        let finalHtml = clone.outerHTML;
        finalHtml = finalHtml.replace(/touch-action:\\s*none;?/gi, '');
        finalHtml = finalHtml.replace(/overflow:\\s*hidden;?/gi, '');
        
        // Strip the touch constraints from the exported stylesheet CSS
        let finalCss = variables + css;
        finalCss = finalCss.replace(/touch-action:\\s*none;?/gi, '');
        finalCss = finalCss.replace(/overscroll-behavior:\\s*none;?/gi, '');
        finalCss = finalCss.replace(/overflow:\\s*hidden;?/gi, '');
        
        return {
            html: finalHtml,
            css: finalCss,
            bodyBg: computed.backgroundColor,
            bodyColor: computed.color
        };
    })()`;

    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: SCRIPT,
            returnByValue: true,
            awaitPromise: true,
            contextId: contextId
        });

        if (result.result?.value && !result.result.value.error) {
            return result.result.value;
        }
    } catch (e) { }

    return null;
}

/**
 * Check captured chat HTML for state changes, auto-accept commands, and send Telegram notifications.
 * Only triggers on transitions (e.g., first error detection) to avoid spam.
 */
function checkAndNotify(html) {
    // Strip HTML tags for text analysis
    const text = html.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();

    // Extract button labels + xpaths for inline actions
    const hasButtons = html.includes('data-xpath');
    let buttons = [];
    if (hasButtons) {
        const btnRegex = /data-xpath="([^"]+)"[^>]*>([\s\S]{1,200}?)<\/(?:button|div|span|a|summary)\b/gi;
        let m;
        while ((m = btnRegex.exec(html)) !== null) {
            const label = m[2].replace(/<[^>]*>/g, '').trim();
            const xpath = m[1];
            if (label && xpath && label.length <= 60 && !label.includes('\n')) buttons.push({ label, xpath });
        }
    }

    // Auto-accept commands — runs independently of Telegram
    if (hasButtons && buttons.length > 0 && Config.getConfig('autoAcceptCommands')) {
        // Reject patterns — never auto-click these (they change permanent permissions)
        const rejectPatterns = /^(always run|always allow|ask every time)$/i;
        // Accept patterns — prefer exact matches for safer options
        const acceptPatterns = /^(run|accept|allow once|allow this conversation|yes|continue|approve|confirm|ok|allow|proceed)$/i;

        // Filter out reject buttons first
        const safeButtons = buttons.filter(b => !rejectPatterns.test(b.label));
        const btnLabels = safeButtons.map(b => b.label).join(', ');
        if (debugCallback) debugCallback(`Buttons found: [${btnLabels}]`);

        // Find all accept buttons (there may be multiple for simultaneous commands)
        const acceptBtns = safeButtons.filter(b => acceptPatterns.test(b.label));

        for (const acceptBtn of acceptBtns) {
            if (recentlyClickedXpaths.has(acceptBtn.xpath)) {
                if (debugCallback) debugCallback(`Skip: already clicked "${acceptBtn.label}"`);
                continue;
            }
            recentlyClickedXpaths.add(acceptBtn.xpath);
            if (debugCallback) debugCallback(`Auto-clicking: "${acceptBtn.label}"`);

            // Use increasing delays for simultaneous buttons to avoid race conditions
            const delay = 500 + (acceptBtns.indexOf(acceptBtn) * 800);
            setTimeout(async () => {
                try {
                    const result = await clickElementByXPath(acceptBtn.xpath);
                    if (result?.success) {
                        if (autoAcceptCallback) autoAcceptCallback(acceptBtn.label);
                    } else {
                        if (debugCallback) debugCallback(`Click failed: ${result?.error || 'unknown'}`);
                    }
                } catch (e) {
                    if (debugCallback) debugCallback(`Click error: ${e.message}`);
                }
                // Clean up after 10 seconds so future same buttons can be clicked
                setTimeout(() => recentlyClickedXpaths.delete(acceptBtn.xpath), 10000);
            }, delay);
        }

        if (acceptBtns.length === 0) {
            if (debugCallback) debugCallback(`No accept button matched in: [${btnLabels}]`);
        }
    }
    if (!hasButtons) recentlyClickedXpaths.clear();

    // --- Detect agent activity via text content changes (ignore dynamic HTML attrs) ---
    const textForCompare = text.slice(-500); // last 500 chars of text content to detect changes
    const htmlChanged = textForCompare !== lastHtmlForNotif;
    lastHtmlForNotif = textForCompare;
    if (htmlChanged) {
        unchangedCount = 0;
        agentWasActive = true;
    } else {
        unchangedCount++;
    }
    // Agent is considered stopped after 3 consecutive unchanged polls (~6 seconds)
    const agentJustStopped = agentWasActive && unchangedCount === 3;
    if (unchangedCount >= 3) agentWasActive = false;

    // Detect actionable input buttons (Run, Reject, Allow, Deny) via data-xpath
    const inputButtonPatterns = /^(run|reject|allow once|allow this conversation|always allow|deny|accept|yes|no|configure)\b/i;
    const actionButtons = buttons.filter(b => inputButtonPatterns.test(b.label));

    // Also detect command/permission dialogs via text patterns (these buttons lack data-xpath)
    const hasCommandDialog = /Run command\?/i.test(html) && /Waiting/i.test(html);
    const hasPermissionDialog = /needs permission/i.test(html) && /Waiting/i.test(html);
    const hasActionableInput = actionButtons.length > 0 || hasCommandDialog || hasPermissionDialog;

    // Save previous state, then update. Preserve dialogError, which is owned by
    // checkErrorDialogs() — otherwise it resets every poll and re-fires error alerts.
    const prevState = { ...lastNotifState };
    lastNotifState = { inputNeeded: hasActionableInput, dialogError: lastNotifState.dialogError };

    const inputNeededNow = hasActionableInput && !prevState.inputNeeded;

    // Build the input-needed message (shared by app + Telegram).
    let inputMsg = '智能体正在等待您的输入或确认。';
    if (hasCommandDialog) inputMsg = '需要您的确认 — 是否运行命令？';
    else if (hasPermissionDialog) inputMsg = '需要您的确认 — 智能体请求权限。';
    else if (actionButtons.length > 0) inputMsg = `需要您的确认 — ${actionButtons.map(b => b.label).join(', ')}`;

    // --- App notifications (WebSocket → phone) — independent of Telegram ---
    if (inputNeededNow) notifyCallback?.({ kind: 'input_needed', message: inputMsg });
    if (agentJustStopped) notifyCallback?.({ kind: 'complete', message: '智能体已完成当前任务。' });

    // --- Telegram notifications ---
    if (!TelegramBot.isRunning()) return;
    const tgConfig = Config.getConfig('telegram');
    if (!tgConfig?.enabled) return;
    const notifications = tgConfig.notifications || {};

    // 1. Input needed: actionable buttons or dialogs just appeared
    if (inputNeededNow && notifications.onInputNeeded !== false) {
        if (debugCallback) debugCallback('正在发送需要输入通知');
        TelegramBot.sendNotification('input_needed', inputMsg, null, actionButtons);
    }

    // 2. Agent just stopped (HTML unchanged for 3 polls after activity) — completion only
    //    Error detection is handled separately by checkErrorDialogs() which looks at actual UI dialogs
    if (agentJustStopped && notifications.onComplete !== false) {
        if (debugCallback) debugCallback('正在发送任务完成通知');
        TelegramBot.sendNotification('complete', '智能体已完成当前任务。');
    }
}

/**
 * Antigravity 2.x structured-model equivalent of checkAndNotify():
 * - Runs Auto-Accept on safe action buttons (never clicks permanent permission toggles)
 * - Detects input_needed (action buttons or multiple-choice ask prompts)
 * - Detects completion when agent transitions from working -> idle
 * - Dispatches WebSocket (Android) + Telegram notifications
 */
let lastStructuredWorking = false;
function checkAndNotifyStructured(model) {
    const msgs = model?.messages || [];
    const lastAgent = [...msgs].reverse().find(m => m.role === 'agent');
    const buttons = (lastAgent?.actions || []).map(a => ({ label: a.label, xpath: a.xpath, kind: a.kind }));

    // 1. Auto-accept safe buttons (independent of Telegram)
    if (buttons.length > 0 && Config.getConfig('autoAcceptCommands')) {
        const rejectPatterns = /^(always run|always allow|ask every time|总是运行|始终允许|每次询问)$/i;
        const acceptPatterns = /^(run|accept|allow once|allow this conversation|yes|continue|approve|confirm|ok|allow|proceed|运行|接受|允许一次|本对话允许|是|继续|批准|确认|确定)$/i;
        const safeAccepts = buttons.filter(b => b.kind === 'accept' && !rejectPatterns.test(b.label) && acceptPatterns.test(b.label));

        for (const btn of safeAccepts) {
            if (recentlyClickedXpaths.has(btn.xpath)) continue;
            recentlyClickedXpaths.add(btn.xpath);
            if (debugCallback) debugCallback(`自动点击: "${btn.label}"`);
            const delay = 500 + (safeAccepts.indexOf(btn) * 800);
            setTimeout(async () => {
                try {
                    const result = await clickElementByXPath(btn.xpath);
                    if (result?.success) {
                        if (autoAcceptCallback) autoAcceptCallback(btn.label);
                    } else if (debugCallback) {
                        debugCallback(`自动点击失败: ${result?.error || '未知错误'}`);
                    }
                } catch (e) {
                    if (debugCallback) debugCallback(`自动点击异常: ${e.message}`);
                }
                setTimeout(() => recentlyClickedXpaths.delete(btn.xpath), 10000);
            }, delay);
        }
    }
    if (buttons.length === 0) recentlyClickedXpaths.clear();

    // 2. Detect input_needed (action buttons or pending choice prompt)
    const hasPrompt = !!(model?.prompt && ((model.prompt.options?.length || 0) > 0 || model.prompt.otherXpath));
    const hasActionableInput = buttons.length > 0 || hasPrompt;

    // 3. Detect working -> finished transition
    const isWorking = !!lastAgent?.working;
    const textDigest = (lastAgent?.text || '').slice(-300) + '|' + (lastAgent?.worked || '');
    const changed = textDigest !== lastHtmlForNotif;
    lastHtmlForNotif = textDigest;
    if (changed || isWorking) {
        unchangedCount = 0;
        if (isWorking || changed) agentWasActive = true;
    } else {
        unchangedCount++;
    }
    const agentJustStarted = isWorking && !lastStructuredWorking;
    const agentJustStopped = (lastStructuredWorking && !isWorking && !hasActionableInput)
        || (agentWasActive && !isWorking && !hasActionableInput && unchangedCount === 3);
    if (unchangedCount >= 3 && !isWorking) agentWasActive = false;
    lastStructuredWorking = isWorking;

    const prevState = { ...lastNotifState };
    lastNotifState = { inputNeeded: hasActionableInput, dialogError: lastNotifState.dialogError };
    const inputNeededNow = hasActionableInput && !prevState.inputNeeded;

    let inputMsg = '智能体正在等待您的输入或确认。';
    if (hasPrompt) {
        inputMsg = `智能体向您提问：${(model.prompt.question || '请选择选项').slice(0, 120)}`;
    } else if (buttons.length > 0) {
        inputMsg = `需要您的确认 — ${buttons.map(b => b.label).join(', ')}`;
    }

    // Push to Android / WebSocket (with structured prompt options + working state for Live Updates)
    if (agentJustStarted) {
        notifyCallback?.({
            kind: 'working',
            message: model?.title ? `正在处理：${model.title.slice(0, 60)}` : '智能体正在处理任务…',
        });
    }
    if (inputNeededNow) {
        notifyCallback?.({
            kind: hasPrompt ? 'prompt' : 'input_needed',
            message: inputMsg,
            prompt: hasPrompt ? {
                question: model.prompt.question || '',
                options: (model.prompt.options || []).slice(0, 3).map(o => ({
                    label: String(o.label || '').slice(0, 28),
                    xpath: o.xpath || '',
                })),
                otherXpath: model.prompt.otherXpath || null,
                submitXpath: model.prompt.submitXpath || null,
                skipXpath: model.prompt.skipXpath || null,
            } : null,
        });
    }
    if (agentJustStopped) notifyCallback?.({ kind: 'complete', message: '智能体已完成当前任务。' });

    // Push to Telegram (if enabled)
    if (!TelegramBot.isRunning()) return;
    const tgConfig = Config.getConfig('telegram');
    if (!tgConfig?.enabled) return;
    const notifications = tgConfig.notifications || {};

    if (inputNeededNow && notifications.onInputNeeded !== false) {
        TelegramBot.sendNotification('input_needed', inputMsg, null, buttons);
    }
    if (agentJustStopped && notifications.onComplete !== false) {
        TelegramBot.sendNotification('complete', '智能体已完成当前任务。');
    }
}

/**
 * Check for full-page error dialogs (modal overlays outside #cascade).
 * These include "Agent terminated due to error", "Model quota reached", etc.
 * Runs every poll cycle and sends Telegram notifications on transition.
 */
async function checkErrorDialogs(cdp, contextId) {
    // Run the scan if either the app (notifyCallback) or Telegram wants errors.
    const tgConfig = Config.getConfig('telegram');
    const tgWantsErrors = TelegramBot.isRunning() && tgConfig?.enabled && tgConfig.notifications?.onError !== false;
    if (!notifyCallback && !tgWantsErrors) return;

    const DIALOG_SCRIPT = `(function() {
        // Look for dialog/modal elements with error text
        const dialogs = document.querySelectorAll('[role="dialog"], .dialog-shadow, .monaco-dialog-box, [class*="dialog"], [class*="notification"]');
        for (const d of dialogs) {
            const text = (d.innerText || '').toLowerCase();
            if (text.includes('terminated due to error')) return { error: '智能体因错误终止', type: 'terminated' };
            if (text.includes('model quota reached') || text.includes('quota reached')) return { error: '模型配额已达上限', type: 'quota' };
            if (text.includes('quota exhausted') || text.includes('quota exceeded')) return { error: '模型配额已耗尽', type: 'quota' };
            if (text.includes('rate limit') || text.includes('too many requests')) return { error: '触发请求频率限制', type: 'quota' };
            if (text.includes('high traffic')) return { error: '服务器当前负载过高', type: 'error' };
            if (text.includes('internal server error')) return { error: '服务器内部错误', type: 'error' };
        }
        return null;
    })()`;

    try {
        let dialogError = null;

        // Scan ALL contexts — the error dialog can appear in any context
        // (main VS Code page, webview, or other frames)
        const contextsToCheck = [contextId, ...cdp.contexts.map(c => c.id)];
        const seen = new Set();

        for (const ctxId of contextsToCheck) {
            if (!ctxId || seen.has(ctxId)) continue;
            seen.add(ctxId);
            try {
                const result = await cdp.call('Runtime.evaluate', {
                    expression: DIALOG_SCRIPT,
                    returnByValue: true,
                    contextId: ctxId
                });
                if (result.result?.value) {
                    dialogError = result.result.value;
                    break;
                }
            } catch (e) { /* context may be invalid */ }
        }

        if (dialogError && !lastNotifState.dialogError) {
            // New error dialog detected — send notification
            lastNotifState.dialogError = true;
            if (debugCallback) debugCallback(`Error dialog detected: ${dialogError.error}`);
            if (errorCallback) errorCallback(dialogError.error);
            notifyCallback?.({ kind: 'error', message: dialogError.error });
            if (tgWantsErrors) TelegramBot.sendNotification('error', dialogError.error);
        } else if (!dialogError && lastNotifState.dialogError) {
            // Dialog dismissed
            lastNotifState.dialogError = false;
        }
    } catch (e) {
        // Silently fail — dialog check is best-effort
    }
}

/**
 * Start streaming chat updates
 */
export async function startChatStream(updateCallback, pollMs = 2000) {
    // Prevent leaked intervals / duplicate connections when multiple clients call /api/chat/start
    if (connection && connection.isOpen() && pollInterval) {
        onChatUpdate = updateCallback;
        return { success: true, alreadyRunning: true };
    }
    stopChatStream();
    onChatUpdate = updateCallback;
    streamPollMs = pollMs;

    // Find and connect to best target (preferring targets with actual messages over empty shells)
    const targets = await findTargets();
    if (targets.length === 0) {
        return { success: false, error: 'No CDP targets found' };
    }

    let bestMatch = null;
    for (const target of targets) {
        try {
            console.log(`🔍 Checking ${target.title}`);
            const cdp = await connectCDP(target.webSocketDebuggerUrl);
            let contextId = await findCascadeContext(cdp);
            let is2_0 = false;
            let score = contextId ? 150 : -1;

            if (!contextId) {
                const structured = await findStructuredContext(cdp);
                if (structured) {
                    contextId = structured.contextId;
                    is2_0 = true;
                    score = scoreStructuredModel(structured.model);
                }
            }

            if (contextId) {
                if (!bestMatch || score > bestMatch.score) {
                    if (bestMatch) { try { bestMatch.cdp.ws.close(); } catch {} }
                    bestMatch = { cdp, contextId, is2_0, target, score };
                } else {
                    try { cdp.ws.close(); } catch {}
                }
                // If we already found a target with actual messages, use it immediately
                if (score >= 100) break;
            } else {
                try { cdp.ws.close(); } catch {}
            }
        } catch (e) {
            console.error(`Failed: ${e.message}`);
        }
    }

    if (!bestMatch) {
        return { success: false, error: 'No chat container found in any target' };
    }

    let { cdp, contextId, is2_0, target } = bestMatch;
    console.log(`✅ Found chat in context ${contextId} (Antigravity 2.0: ${is2_0}, target: ${target.title})`);
    connection = cdp;

    const poll = async () => {
        // Auto-heal if the CDP socket dropped (e.g., Antigravity restarted or window reloaded)
        if (!connection || !connection.isOpen()) {
            if (!reconnecting && onChatUpdate) {
                reconnecting = true;
                try {
                    const savedCb = onChatUpdate;
                    await startChatStream(savedCb, streamPollMs);
                } catch {}
                reconnecting = false;
            }
            return;
        }

        if (is2_0) {
            try {
                let rawModel = contextId ? await extractStructured(connection, contextId) : null;
                // Re-discover context if switching conversations destroyed the old execution context
                if (!rawModel || !rawModel.found) {
                    const rediscovered = await findStructuredContext(connection);
                    if (rediscovered) {
                        contextId = rediscovered.contextId;
                        rawModel = rediscovered.model;
                    }
                }
                if (rawModel && rawModel.found) {
                    const model = fuseDomWithTranscript(rawModel);
                    if (model && model.found) {
                        const hash = hashString(JSON.stringify({
                            c: model.conversationId,
                            n: model.messages.length,
                            m: model.messages.slice(-4).map(x => [
                                x.role,
                                (x.text || '').length,
                                x.worked,
                                x.working,
                                x.focus || '',
                                (x.steps || []).map(s => `${s.status}:${s.title}`).join('|'),
                                x.timer?.endAtMs || 0,
                                (x.actions || []).length,
                            ]),
                            p: model.prompt?.question || '',
                            a: model.artifact?.title || ''
                        }));
                        if (hash !== lastHash) {
                            lastHash = hash;
                            if (onChatUpdate) {
                                const htmlSummary = model.messages.slice(-12).map(m =>
                                    m.role === 'user' ? `<p>User: ${m.text}</p>` : `<div>${m.worked || ''} ${m.text || ''}</div>`
                                ).join('\n');
                                onChatUpdate({
                                    conversationId: model.conversationId,
                                    messageCount: model.messages.length,
                                    messages: model.messages,
                                    html: htmlSummary,
                                });
                            }
                        }
                        checkAndNotifyStructured(model);
                    }
                }
            } catch (e) { }
        } else {
            const curCtxId = await findCascadeContext(connection);
            if (!curCtxId) return;

            const chat = await captureChat(connection, curCtxId);
            if (chat && chat.html) {
                const hash = hashString(chat.html);
                if (hash !== lastHash) {
                    lastHash = hash;
                    if (onChatUpdate) {
                        onChatUpdate(chat);
                    }
                    checkAndNotify(chat.html);
                }
            }
        }

        await checkErrorDialogs(connection, contextId);
    };

    await poll();
    pollInterval = setInterval(poll, pollMs);
    return { success: true, target: target.title };
}

/**
 * Stop streaming
 */
export function stopChatStream() {
    if (pollInterval) {
        clearInterval(pollInterval);
        pollInterval = null;
    }
    if (connection) {
        connection.ws.close();
        connection = null;
    }
    lastHash = null;
    onChatUpdate = null;
}

/**
 * Get current chat snapshot
 */
export async function getChatSnapshot() {
    if (!connection) {
        // Try to get a one-shot snapshot
        const targets = await findTargets();
        for (const target of targets) {
            try {
                const cdp = await connectCDP(target.webSocketDebuggerUrl);
                const contextId = await findCascadeContext(cdp);
                if (contextId) {
                    const chat = await captureChat(cdp, contextId);
                    cdp.ws.close();
                    return chat;
                }
                cdp.ws.close();
            } catch (e) { }
        }
        return null;
    }

    const contextId = await findCascadeContext(connection);
    if (!contextId) return null;
    return await captureChat(connection, contextId);
}

/**
 * Check if stream is active
 */
export function isStreaming() {
    return connection !== null && pollInterval !== null;
}

/**
 * Find the execution context that contains the chat by running the structured
 * extractor against each context, preferring the context with the most content
 * rather than stopping at an empty shell.
 */
async function findStructuredContext(cdp) {
    let best = null;
    let bestScore = -1;
    const ctxList = [...cdp.contexts];
    for (const ctx of ctxList) {
        const model = await extractStructured(cdp, ctx.id);
        const score = scoreStructuredModel(model);
        if (score > bestScore) {
            bestScore = score;
            best = { contextId: ctx.id, model };
        }
        if (score >= 100) break;
    }
    return best;
}

/**
 * Get a structured snapshot of the conversation (clean JSON model).
 * Reuses the live connection if present, merges with per-conversation cache
 * so virtualized turns & switch transitions never blank out the chat.
 * Pass { full: true } to run the scroll-sweep hydrator and recover 100% of history.
 */
export async function getStructuredSnapshot({ full = false } = {}) {
    const runOnCdp = async (cdp) => {
        const found = await findStructuredContext(cdp);
        if (!found) return null;
        if (full) {
            // Prefer authoritative local transcript first; only scroll-sweep DOM if no transcript exists
            const fused = fuseDomWithTranscript(found.model);
            if (fused && fused.source?.startsWith('transcript') && fused.messages.length > 0) {
                return fused;
            }
            const hydrated = await hydrateFullHistory(cdp, found.contextId);
            if (hydrated && hydrated.found) return fuseDomWithTranscript(hydrated);
        }
        return fuseDomWithTranscript(found.model);
    };

    // Reuse active stream connection if open
    if (connection && connection.isOpen()) {
        const model = await runOnCdp(connection);
        if (model && (model.messages?.length > 0 || model.prompt || model.artifact)) {
            return model;
        }
        if (model && model.found) {
            const targets = await findTargets();
            if (targets.length <= 1) return model;
        }
    }

    // Scan targets and pick the best
    const targets = await findTargets();
    let bestModel = null;
    let bestScore = -1;
    for (const target of targets) {
        try {
            const cdp = await connectCDP(target.webSocketDebuggerUrl);
            const model = await runOnCdp(cdp);
            try { cdp.ws.close(); } catch {}
            const score = scoreStructuredModel(model);
            if (score > bestScore) {
                bestScore = score;
                bestModel = model;
            }
            if (score >= 100) break;
        } catch (e) { /* try next target */ }
    }

    // Even if CDP is temporarily unreachable or empty, serve the complete local transcript!
    if (!bestModel || bestModel.messages?.length === 0) {
        const fallback = fuseDomWithTranscript(bestModel);
        if (fallback && fallback.found) return fallback;
    }
    return bestModel;
}

/**
 * Explicitly hydrate and cache the complete history of the active conversation
 * (sweeps virtualized scroll container from top to bottom and restores scroll).
 */
export async function loadFullConversationHistory() {
    const model = await getStructuredSnapshot({ full: true });
    if (model && model.found && onChatUpdate) {
        lastHash = null;
        onChatUpdate({
            conversationId: model.conversationId,
            messageCount: model.messages.length,
            messages: model.messages,
        });
    }
    return model;
}

/**
 * Find a context that can list conversations.
 */
async function findConversationsContext(cdp) {
    for (const ctx of [...cdp.contexts]) {
        const conv = await extractConversations(cdp, ctx.id);
        if (conv && conv.found) return { contextId: ctx.id, conv };
    }
    return null;
}

/**
 * List conversations (chat history) for the picker.
 * Merges live CDP sidebar entries with ALL local brain/ transcripts so older
 * conversations scrolled out of the sidebar are still listed and selectable.
 */
export async function getConversations() {
    let cdpConv = null;
    if (connection && connection.isOpen()) {
        const found = await findConversationsContext(connection);
        if (found) cdpConv = found.conv;
    }
    if (!cdpConv) {
        const targets = await findTargets();
        for (const target of targets) {
            try {
                const cdp = await connectCDP(target.webSocketDebuggerUrl);
                const found = await findConversationsContext(cdp);
                try { cdp.ws.close(); } catch {}
                if (found) { cdpConv = found.conv; break; }
            } catch (e) { /* next */ }
        }
    }

    const localConvos = TranscriptReader.listLocalConversations(60);
    const activeId = selectedConversationId || cdpConv?.activeId || lastActiveConvId || localConvos[0]?.id || null;
    const byId = new Map();

    // First add CDP sidebar items (they carry Antigravity's auto-generated concise titles)
    if (cdpConv?.conversations) {
        for (const c of cdpConv.conversations) {
            if (!c.id) continue;
            byId.set(c.id, { id: c.id, title: c.title, active: c.id === activeId });
        }
    }
    // Merge all local transcripts so every saved conversation is accessible
    for (const lc of localConvos) {
        if (byId.has(lc.id)) {
            const existing = byId.get(lc.id);
            existing.active = lc.id === activeId;
        } else {
            byId.set(lc.id, { id: lc.id, title: lc.title, active: lc.id === activeId });
        }
    }

    const conversations = [...byId.values()];
    if (conversations.length === 0) return cdpConv;
    return { found: true, activeId, conversations };
}

/**
 * Switch the IDE to a conversation by id, AND immediately bind selectedConversationId
 * so local transcript history loads instantaneously without ever blanking out!
 */
export async function switchToConversation(id) {
    selectedConversationId = id;
    pendingSwitch = { id, at: Date.now() };
    lastHash = null;

    // Preload complete local transcript immediately if present
    const localTranscript = TranscriptReader.readTranscriptById(id);

    const doSwitch = async (cdp) => {
        const found = await findConversationsContext(cdp);
        if (!found) return false;
        const ok = await switchConversation(cdp, found.contextId, id);
        if (!ok) return false;
        // Brief settle wait so Antigravity updates the desktop view
        await new Promise(r => setTimeout(r, 350));
        return true;
    };

    let cdpSwitched = false;
    if (connection && connection.isOpen()) {
        cdpSwitched = await doSwitch(connection);
    }
    if (!cdpSwitched) {
        const targets = await findTargets();
        for (const target of targets) {
            try {
                const cdp = await connectCDP(target.webSocketDebuggerUrl);
                cdpSwitched = await doSwitch(cdp);
                try { cdp.ws.close(); } catch {}
                if (cdpSwitched) break;
            } catch (e) { /* next */ }
        }
    }

    if (localTranscript?.found && onChatUpdate) {
        onChatUpdate({
            conversationId: id,
            messageCount: localTranscript.messages.length,
            messages: localTranscript.messages,
        });
    }

    return cdpSwitched || Boolean(localTranscript?.found);
}

/**
 * Start a new conversation (clicks the IDE's "New Conversation" button).
 */
export async function startNewConversation() {
    lastNewConvoAt = Date.now();
    selectedConversationId = null;
    pendingSwitch = null;
    lastHash = null;

    const doNew = async (cdp) => {
        const found = await findConversationsContext(cdp);
        const ctxId = found ? found.contextId : (await findStructuredContext(cdp))?.contextId;
        if (!ctxId) return false;
        return newConversation(cdp, ctxId);
    };
    if (connection && connection.isOpen()) {
        if (await doNew(connection)) return true;
    }
    const targets = await findTargets();
    for (const target of targets) {
        try {
            const cdp = await connectCDP(target.webSocketDebuggerUrl);
            const ok = await doNew(cdp);
            try { cdp.ws.close(); } catch {}
            if (ok) return true;
        } catch (e) { /* next */ }
    }
    return false;
}
