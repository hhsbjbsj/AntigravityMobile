package de.xyourp.antigravitymobile.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.xyourp.antigravitymobile.net.GitCommit
import de.xyourp.antigravitymobile.net.GitFile
import de.xyourp.antigravitymobile.ui.theme.AcceptGreen
import de.xyourp.antigravitymobile.ui.theme.GitModifiedAmber
import de.xyourp.antigravitymobile.ui.theme.RejectRed
import kotlinx.coroutines.launch

/**
 * In-chat Code Changes & Commit Diff drawer:
 * shows uncommitted workspace edits AND recent git commits (so it's never awkwardly empty
 * right after an agent commits changes!). Tap any file or commit to view its colorized Diff.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionChangesSheet(
    files: List<GitFile>,
    branch: String?,
    onRefresh: () -> Unit,
    onLoadDiff: suspend (GitFile) -> String,
    onLoadRecentCommits: suspend () -> List<GitCommit>,
    onLoadCommitDiff: suspend (GitCommit) -> String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var diffTitle by remember { mutableStateOf<String?>(null) }
    var diffSubtitle by remember { mutableStateOf<String?>(null) }
    var diffText by remember { mutableStateOf<String?>(null) }
    var loadingDiff by remember { mutableStateOf(false) }

    var commits by remember { mutableStateOf<List<GitCommit>>(emptyList()) }
    var loadingCommits by remember { mutableStateOf(true) }

    fun reloadAll() {
        onRefresh()
        loadingCommits = true
        scope.launch {
            commits = runCatching { onLoadRecentCommits() }.getOrDefault(emptyList())
            loadingCommits = false
        }
    }

    LaunchedEffect(Unit) {
        commits = runCatching { onLoadRecentCommits() }.getOrDefault(emptyList())
        loadingCommits = false
    }

    val showingDiff = diffTitle != null

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 280.dp, max = 620.dp)
                .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    if (showingDiff) {
                        IconButton(
                            onClick = { diffTitle = null; diffSubtitle = null; diffText = null },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回列表")
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Column {
                        Text(
                            diffTitle ?: if (files.isNotEmpty()) "代码变更 (${files.size})" else "代码变更与提交记录",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = diffSubtitle ?: branch?.takeIf { it.isNotBlank() }?.let { "当前分支：$it" }
                        if (!sub.isNullOrBlank()) {
                            Text(
                                sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (!showingDiff) {
                    IconButton(onClick = { reloadAll() }) {
                        Icon(Icons.Filled.Refresh, "刷新变更列表", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (showingDiff) {
                if (loadingDiff) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    val lines = (diffText.orEmpty().ifBlank { "（暂无可显示的文本差异或为二进制文件）" }).lines()
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    ) {
                        Column(
                            Modifier
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            lines.take(500).forEach { line ->
                                val bg = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> AcceptGreen.copy(alpha = 0.16f)
                                    line.startsWith("-") && !line.startsWith("---") -> RejectRed.copy(alpha = 0.16f)
                                    line.startsWith("@@") || line.startsWith("diff --git") -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else -> Color.Transparent
                                }
                                val fg = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> AcceptGreen
                                    line.startsWith("-") && !line.startsWith("---") -> RejectRed
                                    line.startsWith("@@") || line.startsWith("diff --git") -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                                Text(
                                    text = line.ifEmpty { " " },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    color = fg,
                                    modifier = Modifier.background(bg).padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Section 1: Uncommitted Working Tree Files
                    if (files.isNotEmpty()) {
                        Text(
                            "未提交改动 (${files.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        files.forEach { file ->
                            val (badge, color) = when (file.type) {
                                "added", "untracked" -> "A" to AcceptGreen
                                "deleted" -> "D" to RejectRed
                                else -> "M" to GitModifiedAmber
                            }
                            Surface(
                                onClick = {
                                    diffTitle = file.path.substringAfterLast('/')
                                    diffSubtitle = file.path
                                    loadingDiff = true
                                    scope.launch {
                                        diffText = runCatching { onLoadDiff(file) }.getOrElse { "读取差异失败：${it.message}" }
                                        loadingDiff = false
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.18f)) {
                                        Text(
                                            badge,
                                            color = color,
                                            fontWeight = FontWeight.Bold,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                    Text(
                                        file.path,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text("Diff", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AcceptGreen.copy(alpha = 0.10f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "工作区干净（暂无未提交改动），下方可查看最近提交的代码 Diff：",
                                style = MaterialTheme.typography.labelMedium,
                                color = AcceptGreen,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    // Section 2: Recent Git Commits (tap to view commit patch Diff!)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Filled.History, null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "最近提交记录",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    when {
                        loadingCommits && commits.isEmpty() -> Box(Modifier.fillMaxWidth().padding(20.dp), Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                        commits.isEmpty() -> Text(
                            "当前目录不是 Git 仓库或暂无提交记录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                        else -> commits.forEach { c ->
                            Surface(
                                onClick = {
                                    diffTitle = "${c.shortHash} · ${c.subject}"
                                    diffSubtitle = listOfNotNull(
                                        c.author.takeIf { it.isNotBlank() },
                                        c.timeAgo.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ")
                                    loadingDiff = true
                                    scope.launch {
                                        diffText = runCatching { onLoadCommitDiff(c) }.getOrElse { "读取提交差异失败：${it.message}" }
                                        loadingDiff = false
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            c.shortHash.ifBlank { c.hash.take(7) },
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            c.subject.ifBlank { "（无提交说明）" },
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (c.timeAgo.isNotBlank()) {
                                            Text(
                                                c.timeAgo,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Text("Diff", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
