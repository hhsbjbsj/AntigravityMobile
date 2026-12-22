package de.xyourp.antigravitymobile.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// ============================================================================
// Lightweight Native Compose HTML/Markdown Block Renderer
// Replaces cramped Android TextView + HtmlCompat.fromHtml(COMPACT) with clean,
// ChatGPT/Claude-grade mobile typography: clear headings, airy line height,
// hanging-indent lists, inline code pills, copyable code cards, blockquotes,
// and horizontally scrollable tables.
// ============================================================================

private sealed class RichBlock {
    data class Heading(val level: Int, val inlines: List<InlineNode>) : RichBlock()
    data class Paragraph(val inlines: List<InlineNode>) : RichBlock()
    data class ListBlock(val ordered: Boolean, val items: List<ListItemData>) : RichBlock()
    data class CodeBlock(val code: String, val lang: String? = null) : RichBlock()
    data class QuoteBlock(val children: List<RichBlock>) : RichBlock()
    data class TableBlock(val headers: List<List<InlineNode>>, val rows: List<List<List<InlineNode>>>) : RichBlock()
    data object Divider : RichBlock()
}

private data class ListItemData(
    val inlines: List<InlineNode>,
    val children: List<RichBlock> = emptyList(),
    val checked: Boolean? = null,
)

private sealed class InlineNode {
    data class Text(val text: String) : InlineNode()
    data class Bold(val children: List<InlineNode>) : InlineNode()
    data class Italic(val children: List<InlineNode>) : InlineNode()
    data class Strike(val children: List<InlineNode>) : InlineNode()
    data class Code(val code: String) : InlineNode()
    data class Link(val url: String, val children: List<InlineNode>) : InlineNode()
    data object LineBreak : InlineNode()
}

// --- Minimal fault-tolerant HTML DOM ---

private sealed class HtmlNode {
    data class Text(val value: String) : HtmlNode()
    data class Element(
        val tag: String,
        val attrs: Map<String, String>,
        val children: MutableList<HtmlNode> = mutableListOf(),
    ) : HtmlNode()
}

private val VOID_TAGS = setOf("br", "hr", "img", "input", "meta", "link", "area", "base", "col", "embed", "source", "track", "wbr")

private fun decodeHtmlEntities(s: String): String {
    if (!s.contains('&')) return s
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        if (s[i] == '&') {
            val semi = s.indexOf(';', i + 1)
            if (semi > i + 1 && semi - i <= 12) {
                val ent = s.substring(i + 1, semi)
                val decoded: String? = when {
                    ent == "lt" -> "<"
                    ent == "gt" -> ">"
                    ent == "amp" -> "&"
                    ent == "quot" -> "\""
                    ent == "apos" || ent == "#39" || ent == "#x27" -> "'"
                    ent == "nbsp" -> " "
                    ent == "mdash" -> "—"
                    ent == "ndash" -> "–"
                    ent == "middot" -> "·"
                    ent == "rarr" -> "→"
                    ent == "larr" -> "←"
                    ent == "hellip" -> "…"
                    ent.startsWith("#x", ignoreCase = true) -> {
                        ent.substring(2).toIntOrNull(16)?.let { code ->
                            runCatching { String(Character.toChars(code)) }.getOrNull()
                        }
                    }
                    ent.startsWith("#") -> {
                        ent.substring(1).toIntOrNull()?.let { code ->
                            runCatching { String(Character.toChars(code)) }.getOrNull()
                        }
                    }
                    else -> null
                }
                if (decoded != null) {
                    sb.append(decoded)
                    i = semi + 1
                    continue
                }
            }
        }
        sb.append(s[i])
        i++
    }
    return sb.toString()
}

private fun parseAttributes(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    val map = mutableMapOf<String, String>()
    val regex = Regex("""([a-zA-Z0-9_-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
    for (m in regex.findAll(raw)) {
        val k = m.groupValues[1].lowercase()
        val v = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
        map[k] = decodeHtmlEntities(v)
    }
    return map
}

private fun parseHtmlTree(html: String): List<HtmlNode> {
    val root = HtmlNode.Element("root", emptyMap())
    val stack = ArrayDeque<HtmlNode.Element>()
    stack.addLast(root)

    var i = 0
    val n = html.length
    while (i < n) {
        val lt = html.indexOf('<', i)
        if (lt == -1) {
            val txt = decodeHtmlEntities(html.substring(i))
            if (txt.isNotEmpty()) stack.last().children.add(HtmlNode.Text(txt))
            break
        }
        if (lt > i) {
            val txt = decodeHtmlEntities(html.substring(i, lt))
            if (txt.isNotEmpty()) stack.last().children.add(HtmlNode.Text(txt))
        }
        // Comment <!-- ... -->
        if (html.startsWith("<!--", lt)) {
            val end = html.indexOf("-->", lt + 4)
            i = if (end == -1) n else end + 3
            continue
        }
        val gt = html.indexOf('>', lt + 1)
        if (gt == -1) {
            val txt = decodeHtmlEntities(html.substring(lt))
            if (txt.isNotEmpty()) stack.last().children.add(HtmlNode.Text(txt))
            break
        }
        val inner = html.substring(lt + 1, gt).trim()
        i = gt + 1
        if (inner.isEmpty()) continue

        if (inner.startsWith("/")) {
            val closeTag = inner.substring(1).trim().lowercase().takeWhile { it.isLetterOrDigit() }
            // Pop back to matching open tag if present on stack
            val idx = stack.indexOfLast { it.tag == closeTag }
            if (idx > 0) {
                while (stack.size > idx) stack.removeLast()
            }
        } else {
            val selfClosing = inner.endsWith("/")
            val body = if (selfClosing) inner.dropLast(1).trim() else inner
            val nameEnd = body.indexOfFirst { it.isWhitespace() }.let { if (it == -1) body.length else it }
            val tag = body.substring(0, nameEnd).lowercase()
            if (tag.isEmpty() || !tag[0].isLetter()) {
                stack.last().children.add(HtmlNode.Text("<$inner>"))
                continue
            }
            val attrs = if (nameEnd < body.length) parseAttributes(body.substring(nameEnd)) else emptyMap()
            val el = HtmlNode.Element(tag, attrs)
            // Implicitly close sibling <li> / <p> / <tr> / <td> / <th> if left unclosed
            val top = stack.last().tag
            if ((tag == "li" && top == "li") ||
                (tag == "p" && top == "p") ||
                ((tag == "td" || tag == "th") && (top == "td" || top == "th")) ||
                (tag == "tr" && top == "tr")
            ) {
                if (stack.size > 1) stack.removeLast()
            }
            stack.last().children.add(el)
            if (!selfClosing && tag !in VOID_TAGS) {
                stack.addLast(el)
            }
        }
    }
    return root.children
}

// --- Convert HTML DOM -> RichBlock AST ---

private val BLOCK_TAGS = setOf(
    "p", "div", "ul", "ol", "pre", "blockquote", "hr", "table",
    "h1", "h2", "h3", "h4", "h5", "h6",
)

private fun extractPlainText(nodes: List<HtmlNode>, preserveWhitespace: Boolean = false): String {
    val sb = StringBuilder()
    fun walk(n: HtmlNode) {
        when (n) {
            is HtmlNode.Text -> sb.append(n.value)
            is HtmlNode.Element -> {
                if (n.tag == "br") sb.append('\n')
                else n.children.forEach(::walk)
            }
        }
    }
    nodes.forEach(::walk)
    return if (preserveWhitespace) sb.toString() else sb.toString().replace(Regex("\\s+"), " ").trim()
}

private fun nodesToInlines(nodes: List<HtmlNode>): List<InlineNode> {
    val out = mutableListOf<InlineNode>()
    for (node in nodes) {
        when (node) {
            is HtmlNode.Text -> {
                val collapsed = node.value.replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex(" {2,}"), " ")
                if (collapsed.isNotEmpty()) out.add(InlineNode.Text(collapsed))
            }
            is HtmlNode.Element -> when (node.tag) {
                "br" -> out.add(InlineNode.LineBreak)
                "strong", "b" -> {
                    val c = nodesToInlines(node.children)
                    if (c.isNotEmpty()) out.add(InlineNode.Bold(c))
                }
                "em", "i" -> {
                    val c = nodesToInlines(node.children)
                    if (c.isNotEmpty()) out.add(InlineNode.Italic(c))
                }
                "del", "s", "strike" -> {
                    val c = nodesToInlines(node.children)
                    if (c.isNotEmpty()) out.add(InlineNode.Strike(c))
                }
                "code" -> {
                    val raw = extractPlainText(node.children, preserveWhitespace = true).trim()
                    if (raw.isNotEmpty()) out.add(InlineNode.Code(raw))
                }
                "a" -> {
                    val href = node.attrs["href"].orEmpty()
                    val c = nodesToInlines(node.children)
                    if (c.isNotEmpty()) {
                        if (href.isNotBlank()) out.add(InlineNode.Link(href, c)) else out.addAll(c)
                    }
                }
                "img" -> {
                    val alt = node.attrs["alt"].orEmpty().ifBlank { "图片" }
                    out.add(InlineNode.Text("🖼️ $alt"))
                }
                "input" -> {
                    // Handled at list item level; ignore standalone checkbox
                }
                else -> out.addAll(nodesToInlines(node.children))
            }
        }
    }
    return trimInlines(out)
}

private fun trimInlines(nodes: List<InlineNode>): List<InlineNode> {
    if (nodes.isEmpty()) return emptyList()
    val list = nodes.toMutableList()
    while (list.isNotEmpty()) {
        val first = list.first()
        if (first is InlineNode.Text) {
            val t = first.text.trimStart()
            if (t.isEmpty()) list.removeAt(0)
            else { list[0] = InlineNode.Text(t); break }
        } else if (first is InlineNode.LineBreak) {
            list.removeAt(0)
        } else break
    }
    while (list.isNotEmpty()) {
        val last = list.last()
        if (last is InlineNode.Text) {
            val t = last.text.trimEnd()
            if (t.isEmpty()) list.removeAt(list.lastIndex)
            else { list[list.lastIndex] = InlineNode.Text(t); break }
        } else if (last is InlineNode.LineBreak) {
            list.removeAt(list.lastIndex)
        } else break
    }
    return list
}

private fun hasMeaningfulInline(inlines: List<InlineNode>): Boolean = inlines.any {
    when (it) {
        is InlineNode.Text -> it.text.isNotBlank()
        is InlineNode.Code -> it.code.isNotBlank()
        is InlineNode.Bold -> hasMeaningfulInline(it.children)
        is InlineNode.Italic -> hasMeaningfulInline(it.children)
        is InlineNode.Strike -> hasMeaningfulInline(it.children)
        is InlineNode.Link -> hasMeaningfulInline(it.children)
        InlineNode.LineBreak -> false
    }
}

private fun nodesToBlocks(nodes: List<HtmlNode>): List<RichBlock> {
    val out = mutableListOf<RichBlock>()
    val inlineBuf = mutableListOf<HtmlNode>()

    fun flushInlineBuf() {
        if (inlineBuf.isEmpty()) return
        val inlines = nodesToInlines(inlineBuf)
        inlineBuf.clear()
        if (hasMeaningfulInline(inlines)) {
            out.add(RichBlock.Paragraph(inlines))
        }
    }

    for (node in nodes) {
        when (node) {
            is HtmlNode.Text -> {
                if (node.value.isNotBlank() || inlineBuf.isNotEmpty()) {
                    inlineBuf.add(node)
                }
            }
            is HtmlNode.Element -> {
                if (node.tag in BLOCK_TAGS) {
                    flushInlineBuf()
                    when (node.tag) {
                        "h1", "h2", "h3", "h4", "h5", "h6" -> {
                            val lvl = node.tag.substring(1).toIntOrNull() ?: 3
                            val inl = nodesToInlines(node.children)
                            if (hasMeaningfulInline(inl)) out.add(RichBlock.Heading(lvl, inl))
                        }
                        "p" -> {
                            val inl = nodesToInlines(node.children)
                            if (hasMeaningfulInline(inl)) out.add(RichBlock.Paragraph(inl))
                        }
                        "div" -> {
                            out.addAll(nodesToBlocks(node.children))
                        }
                        "pre" -> {
                            val codeEl = node.children.filterIsInstance<HtmlNode.Element>().firstOrNull { it.tag == "code" }
                            val raw = extractPlainText(codeEl?.children ?: node.children, preserveWhitespace = true)
                                .trim('\n', '\r')
                            val langClass = codeEl?.attrs?.get("class").orEmpty()
                            val lang = Regex("language-([a-zA-Z0-9_+#-]+)").find(langClass)?.groupValues?.get(1)
                            if (raw.isNotBlank()) out.add(RichBlock.CodeBlock(raw, lang))
                        }
                        "ul", "ol" -> {
                            val items = mutableListOf<ListItemData>()
                            for (child in node.children) {
                                if (child is HtmlNode.Element && child.tag == "li") {
                                    items.add(parseListItem(child))
                                }
                            }
                            if (items.isNotEmpty()) {
                                out.add(RichBlock.ListBlock(ordered = node.tag == "ol", items = items))
                            }
                        }
                        "blockquote" -> {
                            val inner = nodesToBlocks(node.children)
                            if (inner.isNotEmpty()) out.add(RichBlock.QuoteBlock(inner))
                        }
                        "hr" -> out.add(RichBlock.Divider)
                        "table" -> {
                            parseTable(node)?.let { out.add(it) }
                        }
                    }
                } else {
                    inlineBuf.add(node)
                }
            }
        }
    }
    flushInlineBuf()
    return out
}

private fun parseListItem(li: HtmlNode.Element): ListItemData {
    var checked: Boolean? = null
    val inlinePart = mutableListOf<HtmlNode>()
    val blockPart = mutableListOf<HtmlNode>()

    for (c in li.children) {
        if (c is HtmlNode.Element && c.tag == "input" && c.attrs["type"] == "checkbox") {
            checked = c.attrs.containsKey("checked")
            continue
        }
        if (c is HtmlNode.Element && (c.tag == "ul" || c.tag == "ol" || c.tag == "pre" || c.tag == "blockquote" || c.tag == "table")) {
            blockPart.add(c)
        } else if (c is HtmlNode.Element && c.tag == "p" && inlinePart.isEmpty() && blockPart.isEmpty()) {
            inlinePart.addAll(c.children)
        } else if (c is HtmlNode.Element && c.tag == "p") {
            blockPart.add(c)
        } else {
            inlinePart.add(c)
        }
    }
    return ListItemData(
        inlines = nodesToInlines(inlinePart),
        children = if (blockPart.isNotEmpty()) nodesToBlocks(blockPart) else emptyList(),
        checked = checked,
    )
}

private fun parseTable(table: HtmlNode.Element): RichBlock.TableBlock? {
    val allRows = mutableListOf<HtmlNode.Element>()
    fun collectRows(n: HtmlNode) {
        if (n is HtmlNode.Element) {
            if (n.tag == "tr") allRows.add(n)
            else n.children.forEach(::collectRows)
        }
    }
    table.children.forEach(::collectRows)
    if (allRows.isEmpty()) return null

    var headers: List<List<InlineNode>> = emptyList()
    val bodyRows = mutableListOf<List<List<InlineNode>>>()

    allRows.forEachIndexed { idx, tr ->
        val cells = tr.children.filterIsInstance<HtmlNode.Element>().filter { it.tag == "th" || it.tag == "td" }
        val isHeaderRow = idx == 0 && cells.any { it.tag == "th" }
        val parsedCells = cells.map { nodesToInlines(it.children) }
        if (isHeaderRow) headers = parsedCells
        else if (parsedCells.isNotEmpty()) bodyRows.add(parsedCells)
    }
    if (headers.isEmpty() && bodyRows.isEmpty()) return null
    return RichBlock.TableBlock(headers, bodyRows)
}

private fun parseRichHtml(html: String): List<RichBlock> {
    val trimmed = html.trim()
    if (trimmed.isEmpty()) return emptyList()
    // If the text contains no HTML tags at all, split double newlines into clean paragraphs
    if (!trimmed.contains('<')) {
        return trimmed.split(Regex("\\n\\s*\\n")).mapNotNull { para ->
            val p = para.trim()
            if (p.isEmpty()) null else RichBlock.Paragraph(listOf(InlineNode.Text(p)))
        }
    }
    val tree = parseHtmlTree(trimmed)
    return nodesToBlocks(tree)
}

// ============================================================================
// Composable Renderer
// ============================================================================

@Composable
fun RichMessageView(
    html: String,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(html) { parseRichHtml(html) }
    if (blocks.isEmpty()) return

    SelectionContainer(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            blocks.forEach { block ->
                RenderBlock(block)
            }
        }
    }
}

@Composable
private fun RenderBlock(block: RichBlock) {
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVar = MaterialTheme.colorScheme.onSurfaceVariant
    val codeBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    val codeFg = MaterialTheme.colorScheme.primary

    when (block) {
        is RichBlock.Heading -> {
            val (fontSize, lineHeight, topPad) = when (block.level) {
                1 -> Triple(17.5.sp, 24.sp, 6.dp)
                2 -> Triple(16.sp, 22.5.sp, 6.dp)
                3 -> Triple(15.sp, 21.sp, 4.dp)
                else -> Triple(14.5.sp, 20.sp, 2.dp)
            }
            Column(Modifier.fillMaxWidth().padding(top = topPad)) {
                Text(
                    text = buildInlineString(block.inlines, primary, codeBg, codeFg, onSurfaceVar),
                    style = TextStyle(
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = FontWeight.Bold,
                        color = onSurface,
                    ),
                )
                if (block.level <= 2) {
                    Spacer(Modifier.height(4.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
            }
        }

        is RichBlock.Paragraph -> {
            Text(
                text = buildInlineString(block.inlines, primary, codeBg, codeFg, onSurfaceVar),
                style = TextStyle(
                    fontSize = 14.5.sp,
                    lineHeight = 23.sp,
                    color = onSurface,
                ),
            )
        }

        is RichBlock.ListBlock -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                block.items.forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        val marker = when {
                            item.checked == true -> "☑"
                            item.checked == false -> "☐"
                            block.ordered -> "${idx + 1}."
                            else -> "•"
                        }
                        Text(
                            text = marker,
                            style = TextStyle(
                                fontSize = if (block.ordered) 13.5.sp else 15.sp,
                                lineHeight = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = primary.copy(alpha = 0.85f),
                            ),
                            modifier = Modifier.width(if (block.ordered) 24.dp else 18.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (hasMeaningfulInline(item.inlines)) {
                                Text(
                                    text = buildInlineString(item.inlines, primary, codeBg, codeFg, onSurfaceVar),
                                    style = TextStyle(
                                        fontSize = 14.5.sp,
                                        lineHeight = 23.sp,
                                        color = onSurface,
                                    ),
                                )
                            }
                            item.children.forEach { child -> RenderBlock(child) }
                        }
                    }
                }
            }
        }

        is RichBlock.CodeBlock -> {
            CodeBlockCard(code = block.code, lang = block.lang)
        }

        is RichBlock.QuoteBlock -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .width(3.5.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
                            .background(primary.copy(alpha = 0.75f)),
                    )
                    Column(
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        block.children.forEach { child -> RenderBlock(child) }
                    }
                }
            }
        }

        is RichBlock.TableBlock -> {
            RichTableCard(block, primary, onSurface, onSurfaceVar, codeBg, codeFg)
        }

        RichBlock.Divider -> {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
        }
    }
}

@Composable
private fun CodeBlockCard(code: String, lang: String?) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            // Compact code header with language badge + 1-tap copy
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = lang?.ifBlank { null } ?: "代码",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                        copied = true
                    },
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Transparent,
                ) {
                    Row(
                        Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentDescription = "复制代码",
                            tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            if (copied) "已复制" else "复制",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = code,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RichTableCard(
    table: RichBlock.TableBlock,
    primary: Color,
    onSurface: Color,
    onSurfaceVar: Color,
    codeBg: Color,
    codeFg: Color,
) {
    val colCount = maxOf(
        table.headers.size,
        table.rows.maxOfOrNull { it.size } ?: 0,
    ).coerceAtLeast(1)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            if (table.headers.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f))
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                ) {
                    for (c in 0 until colCount) {
                        val cell = table.headers.getOrNull(c).orEmpty()
                        Text(
                            text = buildInlineString(cell, primary, codeBg, codeFg, onSurfaceVar),
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = onSurface,
                            ),
                            modifier = Modifier.width(136.dp).padding(horizontal = 6.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
            }
            table.rows.forEachIndexed { rIdx, row ->
                val bg = if (rIdx % 2 == 1) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f) else Color.Transparent
                Row(
                    modifier = Modifier
                        .background(bg)
                        .padding(vertical = 7.dp, horizontal = 6.dp),
                ) {
                    for (c in 0 until colCount) {
                        val cell = row.getOrNull(c).orEmpty()
                        Text(
                            text = buildInlineString(cell, primary, codeBg, codeFg, onSurfaceVar),
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = onSurface,
                            ),
                            modifier = Modifier.width(136.dp).padding(horizontal = 6.dp),
                        )
                    }
                }
                if (rIdx < table.rows.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
            }
        }
    }
}

private fun buildInlineString(
    nodes: List<InlineNode>,
    linkColor: Color,
    codeBg: Color,
    codeFg: Color,
    mutedColor: Color,
): AnnotatedString = buildAnnotatedString {
    fun appendNodes(list: List<InlineNode>) {
        for (node in list) {
            when (node) {
                is InlineNode.Text -> append(node.text)
                InlineNode.LineBreak -> append('\n')
                is InlineNode.Bold -> {
                    val start = length
                    appendNodes(node.children)
                    addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
                }
                is InlineNode.Italic -> {
                    val start = length
                    appendNodes(node.children)
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                }
                is InlineNode.Strike -> {
                    val start = length
                    appendNodes(node.children)
                    addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = mutedColor), start, length)
                }
                is InlineNode.Code -> {
                    val start = length
                    // Thin space padding makes inline code pills visually breathe inside Chinese prose
                    append("\u2009")
                    append(node.code)
                    append("\u2009")
                    addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            color = codeFg,
                            background = codeBg,
                        ),
                        start,
                        length,
                    )
                }
                is InlineNode.Link -> {
                    val isExternal = node.url.startsWith("http://", ignoreCase = true) ||
                        node.url.startsWith("https://", ignoreCase = true) ||
                        node.url.startsWith("mailto:", ignoreCase = true)
                    if (isExternal) {
                        val start = length
                        appendNodes(node.children)
                        addLink(
                            LinkAnnotation.Url(
                                url = node.url,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = linkColor,
                                        textDecoration = TextDecoration.Underline,
                                    ),
                                ),
                            ),
                            start,
                            length,
                        )
                    } else {
                        // Local file:// links from Antigravity render as clean monospace code chips
                        val start = length
                        append("\u2009")
                        appendNodes(node.children)
                        append("\u2009")
                        addStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                color = codeFg,
                                background = codeBg,
                            ),
                            start,
                            length,
                        )
                    }
                }
            }
        }
    }
    appendNodes(nodes)
}
