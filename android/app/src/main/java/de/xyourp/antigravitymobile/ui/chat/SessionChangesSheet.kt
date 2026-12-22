package de.xyourp.antigravitymobile.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import de.xyourp.antigravitymobile.net.GitFile
import de.xyourp.antigravitymobile.ui.theme.AcceptGreen
import de.xyourp.antigravitymobile.ui.theme.GitModifiedAmber
import de.xyourp.antigravitymobile.ui.theme.RejectRed
import kotlinx.coroutines.launch

/**
 * Compact in-chat Changes & Diff drawer (inspired by Multigravity's Session Changes drawer):
 * inspect modified workspace files and colorized line-by-line diffs without leaving the Chat tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionChangesSheet(
    files: List<GitFile>,
    branch: String?,
    onRefresh: () -> Unit,
    onLoadDiff: suspend (GitFile) -> String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var selectedFile by remember { mutableStateOf<GitFile?>(null) }
    var diffText by remember { mutableStateOf<String?>(null) }
    var loadingDiff by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 260.dp, max = 600.dp)
                .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    if (selectedFile != null) {
                        IconButton(onClick = { selectedFile = null; diffText = null }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回文件列表")
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Column {
                        Text(
                            selectedFile?.path?.substringAfterLast('/') ?: "工作区变更 (${files.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selectedFile == null && !branch.isNullOrBlank()) {
                            Text("当前分支：$branch", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (selectedFile != null) {
                            Text(selectedFile!!.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (selectedFile == null) {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Filled.Refresh, "刷新变更列表", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (selectedFile != null) {
                if (loadingDiff) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    val lines = (diffText.orEmpty().ifBlank { "（该文件暂无可显示的文本差异或为新文件）" }).lines()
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
                            lines.take(400).forEach { line ->
                                val bg = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> AcceptGreen.copy(alpha = 0.16f)
                                    line.startsWith("-") && !line.startsWith("---") -> RejectRed.copy(alpha = 0.16f)
                                    line.startsWith("@@") -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else -> Color.Transparent
                                }
                                val fg = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> AcceptGreen
                                    line.startsWith("-") && !line.startsWith("---") -> RejectRed
                                    line.startsWith("@@") -> MaterialTheme.colorScheme.primary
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
            } else if (files.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(28.dp), Alignment.Center) {
                    Text("当前工作区暂无未提交的代码变更。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    files.forEach { file ->
                        val (badge, color) = when (file.type) {
                            "added", "untracked" -> "A" to AcceptGreen
                            "deleted" -> "D" to RejectRed
                            else -> "M" to GitModifiedAmber
                        }
                        Surface(
                            onClick = {
                                selectedFile = file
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
                                Text("查看 Diff", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}
