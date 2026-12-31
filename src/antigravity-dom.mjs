/**
 * Antigravity DOM map + structured chat extractor + full-history hydrator.
 *
 * ── WHY THIS FILE EXISTS ────────────────────────────────────────────────────
 * Antigravity ships frequent UI updates. 1.x exposed `#cascade`; 2.0+ dropped it
 * and switched to Tailwind atomic classes + virtualized scrolling for long chats.
 * Instead of mirroring fragile raw HTML+CSS, we extract a clean structured model
 * of the conversation and stitch/hydrate virtualized history so mobile always
 * sees the complete conversation.
 */

export const SELECTORS = {
    version: '2.42',

    // Most durable anchor: the chat panel itself (survives ask-prompts).
    conversationView: '[data-testid="conversation-view"]',

    // Stable element id of the composer/input box — secondary anchor.
    inputBoxId: 'antigravity.agentSidePanelInputBox',

    // Legacy 1.x anchors, tried as a fallback so older Antigravity still works.
    legacyContainerIds: ['cascade', 'conversation'],

    // A turn's message articles (ARIA — very stable).
    userMessage: '[role="article"][aria-label="User message"]',
    agentMessage: '[role="article"][aria-label="Agent response"]',

    // Inside an agent article.
    workedToggleText: /^(Worked for|Thought for|Working|已运行|思考了|思考中|处理中)/i,
    changeSummaryClass: 'gap-y-3',
    answerProseClass: 'leading-relaxed',

    // Activity step verbs used to classify the trajectory timeline.
    stepVerbs: /^(Edited|Ran|Explored|Searched|Read|Viewed|Analyzed|Created|Wrote|Grep|Listed|Thought|Build|Browsed|Proposed|Generated|Delegated|Launched|Scheduled|Called|Fetched|Inspected|Checked|Updated|Deleted|Moved|Fixed|Verified|Completed)/i,

    // Live action buttons we forward to the IDE (permission / command prompts).
    acceptLabels: /^(run|accept|allow once|allow this conversation|yes|continue|approve|confirm|ok|proceed|apply|keep|运行|接受|允许一次|本对话允许|是|继续|批准|确认|确定|应用|保留)\b/i,
    rejectLabels: /^(reject|deny|no|cancel|discard|undo|拒绝|禁止|否|取消|放弃|撤销)\b/i,

    // Model selector aria-label prefix ("Select model, current: <name>").
    modelLabelPrefix: 'Select model, current:',
};

/**
 * Shared browser-side helper block injected into both single-pass extraction
 * and multi-step virtualized history hydration.
 */
function buildSharedHelpers(sel) {
    return `
    const SEL = ${JSON.stringify({
        conversationView: sel.conversationView,
        inputBoxId: sel.inputBoxId,
        legacyContainerIds: sel.legacyContainerIds,
        userMessage: sel.userMessage,
        agentMessage: sel.agentMessage,
        changeSummaryClass: sel.changeSummaryClass,
        answerProseClass: sel.answerProseClass,
        modelLabelPrefix: sel.modelLabelPrefix,
    })};
    const workedRe = ${sel.workedToggleText.toString()};
    const stepRe = ${sel.stepVerbs.toString()};
    const acceptRe = ${sel.acceptLabels.toString()};
    const rejectRe = ${sel.rejectLabels.toString()};

    function isScrollable(el) {
        if (!el || el.nodeType !== 1) return false;
        const cs = getComputedStyle(el);
        return /(auto|scroll|overlay)/.test(cs.overflowY) && (el.scrollHeight > el.clientHeight + 2 || el.clientHeight > 120);
    }

    function scrollAncestor(node) {
        let n = node;
        while (n && n !== document.body && n !== document.documentElement) {
            if (isScrollable(n)) return n;
            n = n.parentElement;
        }
        return null;
    }

    function isInsideSidebar(el) {
        return !!(el && el.closest && el.closest('aside, nav, [data-testid*="sidebar"], [data-testid="conversation-row-sidebar"]'));
    }

    function queryArticles(root) {
        if (!root) return [];
        const strict = [...root.querySelectorAll(SEL.userMessage + ',' + SEL.agentMessage)].filter(e => !isInsideSidebar(e));
        if (strict.length > 0) return strict;
        // Broad fallback if Antigravity localizes or tweaks aria-label
        const broad = [...root.querySelectorAll('[role="article"], [data-testid*="user-message"], [data-testid*="agent-message"], [data-message-role]')]
            .filter(e => !isInsideSidebar(e));
        // Remove nested matches (keep outermost turn container)
        return broad.filter(el => !broad.some(other => other !== el && other.contains(el)));
    }

    function findChatRoots() {
        const conv = document.querySelector(SEL.conversationView);
        const input = document.getElementById(SEL.inputBoxId);
        let scope = conv || null;
        let scroll = null;

        // 1. Prefer the scrollable ancestor of the actual message articles inside conv/document
        const initialArts = queryArticles(conv || document);
        if (initialArts.length > 0) {
            const firstArtScroll = scrollAncestor(initialArts[0]);
            if (firstArtScroll && (!conv || conv.contains(firstArtScroll) || firstArtScroll.contains(conv))) {
                scroll = firstArtScroll;
            }
        }

        // 2. If not found via articles, inspect scrollable candidates inside conv and pick the largest / most-articles one
        if (!scroll && conv) {
            const scrollAnc = scrollAncestor(conv);
            const innerScrolls = [...conv.querySelectorAll('*')].filter(el => {
                if (isInsideSidebar(el)) return false;
                if (el.tagName === 'PRE' || el.tagName === 'CODE' || el.tagName === 'TEXTAREA') return false;
                const cs = getComputedStyle(el);
                return /(auto|scroll|overlay)/.test(cs.overflowY) && el.clientHeight > 120;
            });
            if (innerScrolls.length > 0) {
                innerScrolls.sort((a, b) => {
                    const artDiff = queryArticles(b).length - queryArticles(a).length;
                    if (artDiff !== 0) return artDiff;
                    return (b.scrollHeight * b.clientHeight) - (a.scrollHeight * a.clientHeight);
                });
                scroll = innerScrolls[0];
            } else if (scrollAnc) {
                scroll = scrollAnc;
            } else {
                scroll = conv;
            }
        }

        // 3. Fallback via composer input box
        if (!scroll && input) {
            scroll = scrollAncestor(input);
        }

        // 4. Fallback via radiogroup ask-card
        if (!scroll) {
            const rg = document.querySelector('[role="radiogroup"]');
            if (rg) scroll = scrollAncestor(rg);
        }

        // 5. Legacy 1.x fallback
        if (!scroll) {
            for (const id of SEL.legacyContainerIds) {
                const el = document.getElementById(id);
                if (el) { scroll = el; break; }
            }
        }

        if (!scope) scope = scroll;
        return { scope, scroll, conv };
    }

    function xpath(el) {
        if (!el || el === document.body) return '/html/body';
        const parts = [];
        let node = el;
        while (node && node.nodeType === 1 && node !== document.body) {
            let i = 1, sib = node.previousElementSibling;
            while (sib) { if (sib.tagName === node.tagName) i++; sib = sib.previousElementSibling; }
            parts.unshift(node.tagName.toLowerCase() + '[' + i + ']');
            node = node.parentElement;
        }
        return '/html/body/' + parts.join('/');
    }

    const ALLOWED = { P:1, BR:1, UL:1, OL:1, LI:1, CODE:1, PRE:1, STRONG:1, B:1, EM:1, I:1, A:1, H1:1, H2:1, H3:1, H4:1, H5:1, H6:1, BLOCKQUOTE:1, HR:1, TABLE:1, THEAD:1, TBODY:1, TR:1, TD:1, TH:1, DEL:1, INPUT:1, IMG:1 };
    function clean(node, skipSet) {
        if (!node) return '';
        if (skipSet && skipSet.has(node)) return '';
        if (node.nodeType === 3) return node.textContent.replace(/[<>&]/g, c => ({'<':'&lt;','>':'&gt;','&':'&amp;'}[c]));
        if (node.nodeType !== 1) return '';
        const tag = node.tagName;
        if (tag === 'STYLE' || tag === 'SCRIPT' || tag === 'BUTTON' || tag === 'SVG' || tag === 'NOSCRIPT') return '';
        let inner = '';
        node.childNodes.forEach(c => { inner += clean(c, skipSet); });
        if (!ALLOWED[tag]) return inner;
        const t = tag.toLowerCase();
        if (t === 'br' || t === 'hr') return '<' + t + '>';
        let attrs = '';
        if (t === 'a' && node.getAttribute('href')) attrs = ' href="' + node.getAttribute('href').replace(/"/g, '&quot;') + '" target="_blank" rel="noreferrer"';
        if (t === 'code') {
            const cls = (node.getAttribute('class') || '').match(/language-[a-zA-Z0-9_+#-]+/);
            if (cls) attrs = ' class="' + cls[0] + '"';
        }
        if (t === 'input' && node.type === 'checkbox') return '<input type="checkbox" disabled' + (node.checked ? ' checked' : '') + '>';
        if (t === 'img') {
            const src = node.getAttribute('src') || '';
            if (/^(https?:|data:|blob:)/.test(src)) return '<img src="' + src.replace(/"/g, '&quot;') + '" loading="lazy">';
            const alt = (node.getAttribute('alt') || 'image').replace(/[<>]/g, '');
            return '<span class="sc-img-missing">🖼️ ' + alt + '</span>';
        }
        return '<' + t + attrs + '>' + inner + '</' + t + '>';
    }

    function classifyStep(text) {
        const t = text.replace(/\\s+/g, ' ').trim();
        if (!t) return null;
        let kind = 'step';
        if (/^Edited/.test(t)) kind = 'edit';
        else if (/^(Ran|Build)/.test(t)) kind = 'run';
        else if (/^Thought/.test(t)) kind = 'thought';
        else if (/^(Explored|Searched|Read|Viewed|Grep|Listed|Browsed)/.test(t)) kind = 'explore';
        return { kind, text: t.slice(0, 220) };
    }

    function extractAgent(art) {
        const out = { role: 'agent', working: false, worked: '', activity: [], text: '', changes: null, actions: [], runningTasks: 0 };

        const buttons = [...art.querySelectorAll('button')];
        const workBtn = buttons.find(b => workedRe.test((b.innerText || '').trim()));
        let workRegion = null;
        if (workBtn) {
            out.worked = (workBtn.innerText || '').replace(/\\s+/g, ' ').trim();
            // Walk up only to the immediate trajectory block container (never the whole article)
            let candidate = workBtn.parentElement;
            if (candidate && candidate !== art && candidate.parentElement && candidate.parentElement !== art) {
                workRegion = candidate;
            } else {
                workRegion = workBtn.closest('div');
            }
            if (workRegion && workRegion !== art) {
                const seen = new Set();
                workRegion.querySelectorAll('.min-w-0.grow, [data-testid*="step"], li').forEach(row => {
                    const s = classifyStep(row.innerText || '');
                    if (s && s.text !== out.worked && !seen.has(s.text)) { seen.add(s.text); out.activity.push(s); }
                });
            }
        }

        // Collect ALL non-nested prose / markdown blocks inside the agent article (fixes truncation!)
        const proseSelector = '[class*="' + SEL.answerProseClass + '"], [class*="prose"], [class*="markdown"], [data-testid*="message-content"]';
        const rawProses = [...art.querySelectorAll(proseSelector)].filter(el => {
            if (workRegion && workRegion !== art && workRegion.contains(el)) return false;
            if (el.closest('button')) return false;
            return true;
        });
        const topProses = rawProses.filter(el => !rawProses.some(other => other !== el && other.contains(el)));
        if (topProses.length > 0) {
            const parts = [];
            const seenParts = new Set();
            for (const p of topProses) {
                const html = clean(p).trim();
                if (html && !seenParts.has(html)) {
                    seenParts.add(html);
                    parts.push(html);
                }
            }
            out.text = parts.join('\\n');
        }

        // Fallback: if CSS classes changed and no prose selector matched, extract article body minus trajectory/buttons
        if (!out.text) {
            const skipSet = new Set();
            if (workRegion && workRegion !== art) skipSet.add(workRegion);
            const fallbackHtml = clean(art, skipSet).trim();
            // Avoid returning raw change summary as prose if nothing else is there
            const plain = fallbackHtml.replace(/<[^>]*>/g, ' ').replace(/\\s+/g, ' ').trim();
            if (plain && !/^\\d+\\s+files?\\s+changed/i.test(plain) && plain !== out.worked) {
                out.text = fallbackHtml;
            }
        }

        // Change summary: "N files changed", +adds / -dels
        const txt = (art.innerText || '');
        const cm = txt.match(/(\\d+)\\s+files?\\s+changed/i);
        if (cm) {
            const adds = [...art.querySelectorAll('[class*="text-green-5"], [class*="text-emerald"]')].map(e => e.innerText).join(' ');
            const dels = [...art.querySelectorAll('[class*="text-red-5"], [class*="text-rose"]')].map(e => e.innerText).join(' ');
            out.changes = {
                summary: cm[0],
                add: (adds.match(/\\d+/) || [''])[0],
                del: (dels.match(/\\d+/) || [''])[0],
            };
        }

        // Running background tasks banner (ONLY inspect short non-prose UI status nodes so
        // agent prose mentioning "1 task running" or "1 个后台任务运行中" never false-positives!)
        const statusNodes = [...art.querySelectorAll('div, span, button, p')];
        for (const node of statusNodes) {
            if (topProses.some(p => p === node || p.contains(node))) continue;
            if (node.children.length > 2) continue;
            const nt = (node.innerText || '').replace(/\\s+/g, ' ').trim();
            if (!nt || nt.length > 36) continue;
            const rtMatch = nt.match(/^(\\d+)\\s+tasks?\\s+running$/i) || nt.match(/^(\\d+)\\s*个?(?:后台)?任务(?:正在)?运行中?$/i);
            if (rtMatch) {
                out.runningTasks = parseInt(rtMatch[1], 10) || 0;
                break;
            }
        }

        // Live action buttons (Run / Accept / Reject)
        buttons.forEach(b => {
            const label = (b.innerText || b.getAttribute('aria-label') || '').trim().slice(0, 40);
            if (!label) return;
            if (acceptRe.test(label)) out.actions.push({ label, xpath: xpath(b), kind: 'accept' });
            else if (rejectRe.test(label)) out.actions.push({ label, xpath: xpath(b), kind: 'reject' });
        });

        out.working = (!!out.worked && !out.text && out.actions.length === 0) || /^(Working|思考中|处理中)/i.test(out.worked);
        return out;
    }

    function extractVisibleMessages(scope, scroll) {
        const messages = [];
        const arts = queryArticles(scope || scroll || document);
        arts.forEach(a => {
            const label = a.getAttribute('aria-label') || '';
            const tid = a.getAttribute('data-testid') || '';
            const roleAttr = a.getAttribute('data-message-role') || '';
            const isUser = label === 'User message' || /user/i.test(label) || /用户/.test(label) || /user/i.test(tid) || roleAttr === 'user';
            if (isUser) {
                let ut = (a.innerText || '').replace(/\\u00a0/g, ' ').trim();
                ut = ut.replace(/\\s*(msg\\s*)?\\d{1,2}:\\d{2}\\s*(AM|PM)?\\s*(,?\\s*\\d{1,2}\\/\\d{1,2}\\/\\d{2,4})?\\s*$/i, '').trim();
                if (ut) messages.push({ role: 'user', text: ut.slice(0, 32000) });
            } else {
                const ag = extractAgent(a);
                if (ag.text || ag.worked || ag.activity.length || ag.actions.length || ag.changes || ag.runningTasks > 0) {
                    messages.push(ag);
                }
            }
        });
        return messages;
    }

    function detectConversationMeta() {
        const urlMatch = location.pathname.match(/\\/c\\/([0-9a-f-]+)/i);
        let conversationId = urlMatch ? urlMatch[1] : null;
        let title = '';
        if (conversationId) {
            const activeLink = document.querySelector('a[href*="/c/' + conversationId + '"]');
            if (activeLink) {
                title = (activeLink.getAttribute('aria-label') || activeLink.innerText || '').replace(/\\s+/g, ' ').replace(/\\s+\\d+[hdwm]$/i, '').trim().slice(0, 80);
            }
        }
        if (!conversationId) {
            // Try active sidebar row / pill
            const activeRow = document.querySelector('[data-testid="conversation-row-sidebar"][aria-current="page"] a, a[aria-current="page"][href*="/c/"]');
            if (activeRow) {
                const href = activeRow.getAttribute('href') || '';
                const m = href.match(/\\/c\\/([0-9a-f-]+)/i);
                if (m) conversationId = m[1];
                title = (activeRow.getAttribute('aria-label') || activeRow.innerText || '').replace(/\\s+/g, ' ').trim().slice(0, 80);
            }
        }
        return { conversationId, title };
    }

    function extractPromptAndArtifact() {
        let prompt = null;
        const rg = document.querySelector('[role="radiogroup"]');
        if (rg) {
            let card = rg;
            for (let i = 0; i < 8 && card; i++) { if (/\\b(Submit|提交)\\b/i.test(card.innerText || '')) break; card = card.parentElement; }
            card = card || rg.parentElement;

            let question = '';
            const proses = [...card.querySelectorAll('[class*="' + SEL.answerProseClass + '"], [class*="prose"]')];
            if (proses.length) question = (proses[0].innerText || '').replace(/\\s+/g, ' ').trim();

            const options = [];
            let otherXpath = null;
            rg.querySelectorAll('label').forEach(l => {
                const ta = l.querySelector('textarea, input[type="text"]');
                if (ta) { otherXpath = xpath(ta); return; }
                const label = (l.innerText || '').replace(/^\\s*\\d+\\s*/, '').replace(/\\s+/g, ' ').trim();
                if (label) options.push({ label, xpath: xpath(l) });
            });
            if (!otherXpath) {
                const ta = card.querySelector('textarea[placeholder*="Other"], textarea[placeholder*="write your answer"], textarea[placeholder*="其他"]');
                if (ta) otherXpath = xpath(ta);
            }

            let submitXpath = null, skipXpath = null;
            card.querySelectorAll('button').forEach(b => {
                const t = (b.innerText || '').trim();
                if (/^(Submit|提交)/i.test(t)) submitXpath = xpath(b);
                else if (/^(Skip|跳过)/i.test(t)) skipXpath = xpath(b);
            });

            if (options.length || otherXpath) {
                prompt = { type: 'choice', question, options, otherXpath, submitXpath, skipXpath };
            }
        }

        let artifact = null;
        const artScroll = document.querySelector('.jetski-scrollable-element')
            || document.querySelector('[data-testid*="artifact-content"], [data-testid*="artifact-viewer"]');
        if (artScroll && (artScroll.innerText || '').trim().length > 20) {
            let pane = artScroll;
            for (let i = 0; i < 6 && pane.parentElement; i++) pane = pane.parentElement;

            const heading = artScroll.querySelector('h1, h2');
            const title = heading ? (heading.innerText || '').trim().slice(0, 120) : 'Artifact';

            let prevXpath = null, nextXpath = null;
            pane.querySelectorAll('button').forEach(b => {
                const t = (b.innerText || '').trim();
                if (/^(Previous|上一个)$/i.test(t)) prevXpath = xpath(b);
                else if (/^(Next|下一个)$/i.test(t)) nextXpath = xpath(b);
            });

            artifact = { open: true, title, html: clean(artScroll).trim(), prevXpath, nextXpath };
        }

        let model = '';
        const ml = document.querySelector('[aria-label^="' + SEL.modelLabelPrefix + '"]');
        if (ml) {
            const rawAria = (ml.getAttribute('aria-label') || '').replace(SEL.modelLabelPrefix, '').trim();
            const cleanAria = rawAria.replace(/\.\s*Applies to.*$/i, '').trim();
            model = ((ml.innerText || '').trim().replace(/\s+/g, ' ')) || cleanAria;
        }

        return { prompt, artifact, model };
    }
`;
}

/**
 * Single-pass structured extraction script (fast, non-intrusive, never scrolls the desktop UI).
 */
function buildExtractionScript(sel) {
    return `(() => {
    ${buildSharedHelpers(sel)}

    const { scope, scroll } = findChatRoots();
    if (!scope && !scroll) return { found: false };

    const messages = extractVisibleMessages(scope, scroll);

    // Detect active run state from composer Stop/Cancel button (v2.30+ App)
    if (messages.length > 0 && messages[messages.length - 1].role === 'agent') {
        const stopBtn = document.querySelector('button[aria-label*="Stop" i], button[aria-label*="Cancel generation" i], [data-testid*="stop-button"]');
        if (stopBtn && !stopBtn.disabled && messages[messages.length - 1].actions.length === 0) {
            messages[messages.length - 1].working = true;
        }
    }

    const { conversationId, title } = detectConversationMeta();
    const { prompt, artifact, model } = extractPromptAndArtifact();

    // Detect whether earlier virtualized turns likely exist above the current scroll window
    const loadMoreBtn = (scope || document).querySelector('button[aria-label*="earlier" i], button[aria-label*="older" i]');
    const hasEarlier = Boolean(
        loadMoreBtn ||
        (scroll && scroll.scrollTop > 40) ||
        (scroll && scroll.scrollHeight > scroll.clientHeight + 300)
    );

    return {
        found: true,
        version: '${sel.version}',
        conversationId,
        title,
        model,
        messages,
        hasEarlier,
        prompt,
        artifact,
    };
    })()`;
}

/**
 * Full-history hydration script: walks the chat scroll container from top to bottom
 * (or bottom to top and back) so virtualized turns mount in DOM, collects every
 * unique turn in exact chronological order, and restores the user's scroll position.
 */
function buildHydrateHistoryScript(sel) {
    return `(async () => {
    ${buildSharedHelpers(sel)}

    const { scope, scroll } = findChatRoots();
    if (!scope && !scroll) return { found: false };

    const sleep = (ms) => new Promise(r => setTimeout(r, ms));
    const msgKey = (m) => {
        const plain = (m.text || '').replace(/<[^>]*>/g, '').replace(/\\s+/g, ' ').trim();
        return m.role + '|' + plain.slice(0, 140) + '|' + plain.length + '|' + (m.worked || '').slice(0, 40);
    };

    // Merge a newly visible slice into an ordered list of turns using overlap/anchor matching
    function mergeSlices(slicesTopToBottom) {
        let merged = [];
        for (const slice of slicesTopToBottom) {
            if (!slice || slice.length === 0) continue;
            if (merged.length === 0) {
                merged = slice.slice();
                continue;
            }
            const mergedKeys = merged.map(msgKey);
            const sliceKeys = slice.map(msgKey);
            // Find the largest overlap where a suffix of merged matches a prefix of slice
            let overlap = 0;
            const maxTry = Math.min(mergedKeys.length, sliceKeys.length);
            for (let k = maxTry; k >= 1; k--) {
                let match = true;
                for (let j = 0; j < k; j++) {
                    if (mergedKeys[mergedKeys.length - k + j] !== sliceKeys[j]) { match = false; break; }
                }
                if (match) { overlap = k; break; }
            }
            if (overlap > 0) {
                // Upgrade overlapped items if the newer slice has richer text (e.g. expanded)
                for (let j = 0; j < overlap; j++) {
                    const mIdx = merged.length - overlap + j;
                    if ((slice[j].text || '').length > (merged[mIdx].text || '').length) {
                        merged[mIdx] = slice[j];
                    }
                }
                for (let j = overlap; j < slice.length; j++) merged.push(slice[j]);
            } else {
                // Fallback: append only items whose fingerprint isn't already in the tail window
                const existing = new Set(mergedKeys);
                for (let j = 0; j < slice.length; j++) {
                    if (!existing.has(sliceKeys[j])) {
                        merged.push(slice[j]);
                        existing.add(sliceKeys[j]);
                    }
                }
            }
        }
        return merged;
    }

    const origScrollTop = scroll ? scroll.scrollTop : 0;
    const wasAtBottom = scroll ? (scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight < 80) : true;
    const slices = [];

    if (scroll && scroll.scrollHeight > scroll.clientHeight + 80) {
        // First scroll to top (and click any "load earlier" button up to 3 times)
        for (let tries = 0; tries < 3; tries++) {
            scroll.scrollTop = 0;
            scroll.dispatchEvent(new Event('scroll', { bubbles: true }));
            await sleep(160);
            const earlierBtn = [...(scope || scroll).querySelectorAll('button')].find(b =>
                /^(show earlier|load earlier|load more|older messages|加载更早|显示更早)/i.test((b.innerText || '').trim())
            );
            if (earlierBtn) {
                earlierBtn.click();
                await sleep(300);
            } else {
                break;
            }
        }

        // Sweep downward in overlapping steps so every virtualized turn mounts at least once
        const maxSteps = 28;
        let pos = 0;
        for (let step = 0; step < maxSteps; step++) {
            scroll.scrollTop = pos;
            scroll.dispatchEvent(new Event('scroll', { bubbles: true }));
            await sleep(110);
            slices.push(extractVisibleMessages(scope, scroll));
            const maxTop = Math.max(0, scroll.scrollHeight - scroll.clientHeight);
            if (pos >= maxTop - 10) break;
            const stride = Math.max(260, Math.floor(scroll.clientHeight * 0.65));
            pos = Math.min(maxTop, pos + stride);
        }

        // Restore scroll position cleanly
        scroll.scrollTop = wasAtBottom ? scroll.scrollHeight : origScrollTop;
        scroll.dispatchEvent(new Event('scroll', { bubbles: true }));
    } else {
        slices.push(extractVisibleMessages(scope, scroll));
    }

    const messages = mergeSlices(slices);

    if (messages.length > 0 && messages[messages.length - 1].role === 'agent') {
        const stopBtn = document.querySelector('button[aria-label*="Stop" i], button[aria-label*="Cancel generation" i], [data-testid*="stop-button"]');
        if (stopBtn && !stopBtn.disabled && messages[messages.length - 1].actions.length === 0) {
            messages[messages.length - 1].working = true;
        }
    }

    const { conversationId, title } = detectConversationMeta();
    const { prompt, artifact, model } = extractPromptAndArtifact();

    return {
        found: true,
        hydrated: true,
        hasEarlier: false,
        version: '${sel.version}',
        conversationId,
        title,
        model,
        messages,
        prompt,
        artifact,
    };
    })()`;
}

export const SNAPSHOT_SCRIPT = buildExtractionScript(SELECTORS);
export const HYDRATE_HISTORY_SCRIPT = buildHydrateHistoryScript(SELECTORS);

/**
 * Browser-side script: list the conversation history + the active id.
 */
export const CONVERSATIONS_SCRIPT = `(() => {
    const m = location.pathname.match(/\\/c\\/([0-9a-f-]+)/i);
    const activeId = m ? m[1] : null;

    // Antigravity 2.0+ sidebar rows
    const rows = [...document.querySelectorAll('[data-testid="conversation-row-sidebar"]')];
    if (rows.length > 0) {
        const seen = new Set();
        const conversations = rows.map(r => {
            const link = r.querySelector('a') || r.closest('a');
            const href = link ? link.getAttribute('href') : '';
            const idMatch = href ? href.match(/\\/c\\/([0-9a-f-]+)/i) : null;
            const id = idMatch ? idMatch[1] : (r.getAttribute('data-conversation-id') || r.getAttribute('data-id') || '');
            let title = link ? link.getAttribute('aria-label') : '';
            if (!title) {
                title = (r.innerText || '').replace(/\\s+/g, ' ').trim();
            }
            title = title.replace(/\\s+\\d+[hdwm]$/i, '').trim().slice(0, 80);
            const active = id === activeId || r.getAttribute('aria-current') === 'page' || link?.getAttribute('aria-current') === 'page';
            return { id, title, active };
        }).filter(c => {
            if (!c.id || !c.title || seen.has(c.id)) return false;
            seen.add(c.id);
            return true;
        });
        if (conversations.length > 0) return { found: true, activeId, conversations };
    }

    // Fallback for redesigned sidebar links (Antigravity 2.39+)
    const navLinks = [...document.querySelectorAll('a[href*="/c/"]')];
    if (navLinks.length > 0) {
        const seen = new Set();
        const conversations = [];
        for (const link of navLinks) {
            const href = link.getAttribute('href') || '';
            const idMatch = href.match(/\\/c\\/([0-9a-f-]+)/i);
            const id = idMatch ? idMatch[1] : '';
            if (!id || seen.has(id)) continue;
            seen.add(id);
            let title = link.getAttribute('aria-label') || (link.innerText || '').replace(/\\s+/g, ' ').trim();
            title = title.replace(/\\s+\\d+[hdwm]$/i, '').trim().slice(0, 80);
            const active = id === activeId || link.getAttribute('aria-current') === 'page';
            if (title) conversations.push({ id, title, active });
        }
        if (conversations.length > 0) return { found: true, activeId, conversations };
    }

    // Fallback for 1.x pills
    const pills = [...document.querySelectorAll('[data-testid^="convo-pill-"]')];
    const conversations = pills.map(p => {
        const id = p.getAttribute('data-testid').replace('convo-pill-', '');
        const title = (p.textContent || '').replace(/\\s+/g, ' ').trim().slice(0, 80);
        return { id, title, active: id === activeId };
    }).filter(c => c.title);
    return { found: pills.length > 0, activeId, conversations };
})()`;

/**
 * List conversations (history) from a CDP context.
 * @returns {Promise<object|null>} { found, activeId, conversations } or null
 */
export async function extractConversations(cdp, contextId) {
    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: CONVERSATIONS_SCRIPT, returnByValue: true, contextId,
        });
        const v = result.result?.value;
        if (v && v.found) return v;
    } catch (e) { /* not the right context */ }
    return null;
}

/**
 * Browser-side script template: reliably click a conversation row/link by id to switch to it.
 */
export function buildSwitchConversationScript(id) {
    return `(() => {
        function activate(el) {
            if (!el) return false;
            try { el.scrollIntoView({ block: 'nearest' }); } catch {}
            try {
                el.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, cancelable: true }));
                el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true }));
                el.dispatchEvent(new PointerEvent('pointerup', { bubbles: true, cancelable: true }));
                el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true }));
            } catch {}
            el.click();
            return true;
        }

        // Antigravity 2.0+ sidebar rows
        const rows = [...document.querySelectorAll('[data-testid="conversation-row-sidebar"]')];
        for (const r of rows) {
            const link = r.querySelector('a') || r.closest('a');
            const href = link ? (link.getAttribute('href') || '') : '';
            const dataId = r.getAttribute('data-conversation-id') || r.getAttribute('data-id') || '';
            if (href.includes(${JSON.stringify(id)}) || dataId === ${JSON.stringify(id)}) {
                activate(link || r);
                return { found: true };
            }
        }

        // Fallback for redesigned sidebar links (Antigravity 2.39+)
        const directLink = document.querySelector('a[href*="/c/' + ${JSON.stringify(id)} + '"]');
        if (directLink) { activate(directLink); return { found: true }; }

        // Fallback for 1.x pills
        const pill = document.querySelector('[data-testid="convo-pill-' + ${JSON.stringify(id)} + '"]');
        if (!pill) return { found: false };
        let target = pill;
        for (let i = 0; i < 5 && target; i++) {
            if (target.tagName === 'A' || target.tagName === 'BUTTON' || target.getAttribute('role') === 'button') break;
            if (target.parentElement && target.parentElement.querySelector('[data-testid^="convo-pill-"]')) { target = target.parentElement; continue; }
            target = target.parentElement || target;
            break;
        }
        activate(target || pill);
        return { found: true };
    })()`;
}

/**
 * Switch the IDE to a conversation by id (clicks its history row/link).
 */
export async function switchConversation(cdp, contextId, id) {
    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: buildSwitchConversationScript(id), returnByValue: true, contextId,
        });
        return !!result.result?.value?.found;
    } catch (e) { return false; }
}

/** Click the IDE's "New Conversation" button. */
export const NEW_CONVERSATION_SCRIPT = `(() => {
    const btn2 = document.querySelector('[data-testid="new-conversation-button"]');
    if (btn2) { btn2.click(); return { found: true }; }

    const btn = document.querySelector('[aria-label="New Conversation"]')
        || document.querySelector('[aria-label="新建对话"], [aria-label="新对话"]')
        || [...document.querySelectorAll('button, a')].find(b => /^(new conversation|新建对话|新对话)$/i.test((b.innerText || '').trim()));
    if (!btn) return { found: false };
    btn.click();
    return { found: true };
})()`;

export async function newConversation(cdp, contextId) {
    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: NEW_CONVERSATION_SCRIPT, returnByValue: true, contextId,
        });
        return !!result.result?.value?.found;
    } catch (e) { return false; }
}

/**
 * Run the fast structured extractor against a CDP context.
 */
export async function extractStructured(cdp, contextId) {
    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: SNAPSHOT_SCRIPT,
            returnByValue: true,
            awaitPromise: true,
            contextId,
        });
        const v = result.result?.value;
        if (v && v.found) return v;
    } catch (e) { /* context invalid / not the chat */ }
    return null;
}

/**
 * Run the full-history hydrator (sweeps virtualized scroll container to recover all turns).
 */
export async function hydrateFullHistory(cdp, contextId) {
    try {
        const result = await cdp.call('Runtime.evaluate', {
            expression: HYDRATE_HISTORY_SCRIPT,
            returnByValue: true,
            awaitPromise: true,
            contextId,
        });
        const v = result.result?.value;
        if (v && v.found) return v;
    } catch (e) { /* context invalid / timed out */ }
    return null;
}
