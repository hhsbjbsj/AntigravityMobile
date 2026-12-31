package de.xyourp.antigravitymobile.ui.chat

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import de.xyourp.antigravitymobile.net.ActionButton
import de.xyourp.antigravitymobile.net.Artifact
import de.xyourp.antigravitymobile.net.AskPrompt
import de.xyourp.antigravitymobile.net.DashboardResponse
import de.xyourp.antigravitymobile.net.StepPlanItem
import de.xyourp.antigravitymobile.net.StructuredMessage
import de.xyourp.antigravitymobile.net.TimerInfo
import de.xyourp.antigravitymobile.ui.components.EmptyState
import de.xyourp.antigravitymobile.ui.effortAccentColor
import de.xyourp.antigravitymobile.ui.effortLevelIndex
import de.xyourp.antigravitymobile.ui.effortShortZh
import de.xyourp.antigravitymobile.ui.theme.AcceptGreen
import de.xyourp.antigravitymobile.ui.theme.GitModifiedAmber
import de.xyourp.antigravitymobile.ui.theme.RejectRed
import de.xyourp.antigravitymobile.ui.usage.formatCompactTokens

@Composable
fun ChatScreen(
    vm: ChatViewModel,
    dashboard: DashboardResponse? = null,
    changedFileCount: Int = 0,
    currentModel: String? = null,
    currentBaseModel: String? = null,
    currentEffort: String? = null,
    resolveImageUrl: (String) -> String = { it },
    onOpenModelPicker: () -> Unit = {},
    onOpenChanges: () -> Unit = {},
    onOpenDashboard: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    val effectiveModelLabel = remember(currentModel, state.chat.model) {
        (currentModel?.takeIf { it.isNotBlank() && it != "Unknown" } ?: state.chat.model)
            .replace(Regex("\\.\\s*Applies to.*$", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            ChatTopBar(
                title = state.chat.title.ifBlank { "智能体" },
                model = effectiveModelLabel,
                hideCot = state.hideCot,
                hydrating = state.hydrating,
                changedFileCount = changedFileCount,
                onOpenModelPicker = onOpenModelPicker,
                onOpenChanges = onOpenChanges,
                onLoadFullHistory = vm::loadFullHistory,
                onToggleCot = vm::toggleCot,
                onOpenConversations = vm::openConversations,
            )

            Box(Modifier.weight(1f)) {
                val msgs = state.chat.messages
                when {
                    (state.loading && msgs.isEmpty()) || state.switching -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            if (state.switching) {
                                Text("正在切换对话并加载完整历史…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    msgs.isEmpty() && state.chat.prompt == null -> EmptyState(
                        icon = Icons.AutoMirrored.Filled.List,
                        title = if (state.error != null) "对话暂不可用" else "暂无消息",
                        subtitle = state.error ?: "发送消息以开始与智能体对话。",
                    )
                    else -> ChatBody(
                        state = state,
                        resolveImageUrl = resolveImageUrl,
                        onPreviewImage = { previewImageUrl = it },
                        onAction = vm::clickAction,
                        onOpenArtifact = vm::openArtifact,
                        onLoadFullHistory = vm::loadFullHistory,
                        onAnswerOption = vm::answerOption,
                        onAnswerOther = vm::answerOther,
                        onAnswerSkip = vm::answerSkip,
                    )
                }
            }

            dashboard?.let { dash ->
                LiveMetricsStrip(dashboard = dash, onClick = onOpenDashboard)
            }

            ChatInputBar(
                sending = state.sending,
                modelLabel = currentBaseModel?.takeIf { it.isNotBlank() } ?: effectiveModelLabel,
                effortLabel = currentEffort,
                onOpenModelPicker = onOpenModelPicker,
                onSend = { text, images ->
                    if (images.isEmpty()) vm.send(text) else vm.sendWithImages(context, text, images)
                },
            )
        }

        state.openArtifact?.let { art ->
            ArtifactViewer(art, onNav = vm::navArtifact, onClose = vm::closeArtifact)
        }

        previewImageUrl?.let { imgUrl ->
            BackHandler { previewImageUrl = null }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.94f))
                    .clickable { previewImageUrl = null },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = imgUrl,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                )
                Surface(
                    onClick = { previewImageUrl = null },
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭图片", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }

    if (state.showConversations) {
        ConversationSheet(
            state = state,
            onPick = vm::switchConversation,
            onNew = vm::newConversation,
            onDismiss = vm::closeConversations,
        )
    }
}

@Composable
private fun LiveMetricsStrip(dashboard: DashboardResponse, onClick: () -> Unit) {
    val cur = dashboard.current
    val firstQuota = dashboard.quotaBuckets.firstOrNull()
    if (cur == null && firstQuota == null) return

    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (cur != null) {
                if (cur.tps > 0.0) {
                    Text(
                        "⚡ ${cur.tps} t/s",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
                Text(
                    "📦 ${formatCompactTokens(cur.totalTokens)} (${cur.cacheHitRate.toInt()}%缓存)",
                    style = MaterialTheme.typography.labelSmall,
                    color = AcceptGreen,
                    maxLines = 1,
                )
                Text(
                    "🧠 ${cur.contextPercent.toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (cur.contextPercent >= 80) RejectRed else if (cur.contextPercent >= 55) GitModifiedAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            if (firstQuota != null) {
                val qColor = when {
                    firstQuota.remainingPercent >= 70 -> AcceptGreen
                    firstQuota.remainingPercent >= 30 -> GitModifiedAmber
                    else -> RejectRed
                }
                Text(
                    "🔋 ${firstQuota.remainingPercent}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = qColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ChatTopBar(
    title: String,
    model: String,
    hideCot: Boolean,
    hydrating: Boolean,
    changedFileCount: Int,
    onOpenModelPicker: () -> Unit,
    onOpenChanges: () -> Unit,
    onLoadFullHistory: () -> Unit,
    onToggleCot: () -> Unit,
    onOpenConversations: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenModelPicker() }
                        .padding(vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        model.ifBlank { "点击选择模型与推理强度" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = "切换模型",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (changedFileCount > 0) {
                Surface(
                    onClick = onOpenChanges,
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(Icons.Filled.Code, "查看代码变更", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("$changedFileCount", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            } else {
                IconButton(onClick = onOpenChanges) {
                    Icon(Icons.Filled.Code, "查看代码变更", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onLoadFullHistory, enabled = !hydrating) {
                if (hydrating) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                } else {
                    Icon(Icons.Filled.History, "加载完整历史记录", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onToggleCot) {
                Icon(
                    Icons.Filled.Psychology,
                    contentDescription = if (hideCot) "显示思考过程" else "隐藏思考过程",
                    tint = if (hideCot) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onOpenConversations) {
                Icon(Icons.AutoMirrored.Filled.List, "历史对话", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ChatBody(
    state: ChatState,
    resolveImageUrl: (String) -> String,
    onPreviewImage: (String) -> Unit,
    onAction: (String, String) -> Unit,
    onOpenArtifact: (Artifact) -> Unit,
    onLoadFullHistory: () -> Unit,
    onAnswerOption: (String, String?) -> Unit,
    onAnswerOther: (String, String, String?) -> Unit,
    onAnswerSkip: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    val msgs = state.chat.messages
    var lastConvId by remember { mutableStateOf<String?>(null) }

    // Only auto-scroll to the bottom when switching conversations, on initial load,
    // or when the user is already near the bottom — never yank them away while reading earlier messages!
    LaunchedEffect(
        state.chat.conversationId,
        msgs.size,
        msgs.lastOrNull()?.text,
        msgs.lastOrNull()?.steps,
        msgs.lastOrNull()?.timer,
        msgs.lastOrNull()?.runningTasks,
        state.chat.prompt,
    ) {
        val total = listState.layoutInfo.totalItemsCount
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        val convChanged = state.chat.conversationId != lastConvId
        val nearBottom = total == 0 || lastVisible >= total - 3
        lastConvId = state.chat.conversationId
        if ((convChanged || nearBottom) && msgs.isNotEmpty()) {
            val extraTop = (if (state.chat.hasEarlier) 1 else 0) + (if (state.chat.artifact?.open == true) 1 else 0)
            val extraBottom = if (state.chat.prompt != null) 1 else 0
            val target = (extraTop + msgs.size + extraBottom - 1).coerceAtLeast(0)
            if (convChanged) listState.scrollToItem(target) else listState.animateScrollToItem(target)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (state.chat.hasEarlier && msgs.isNotEmpty()) {
            item(key = "load-earlier") {
                Surface(
                    onClick = onLoadFullHistory,
                    enabled = !state.hydrating,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (state.hydrating) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("正在加载完整聊天记录…", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        } else {
                            Icon(Icons.Filled.History, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("加载更早的完整聊天记录", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        state.chat.artifact?.takeIf { it.open }?.let { art ->
            item(key = "artifact-banner") { ArtifactBanner(art) { onOpenArtifact(art) } }
        }
        itemsIndexed(msgs, key = { idx, m -> "${state.chat.conversationId ?: "c"}_${idx}_${m.role}" }) { _, msg ->
            if (msg.role == "user") UserBubble(msg.text, msg.images, resolveImageUrl, onPreviewImage)
            else AgentMessage(msg, hideCot = state.hideCot, onAction = onAction)
        }
        state.chat.prompt?.let { prompt ->
            item(key = "prompt") {
                PromptCard(prompt, onAnswerOption = onAnswerOption, onAnswerOther = onAnswerOther, onAnswerSkip = onAnswerSkip)
            }
        }
    }
}

@Composable
private fun UserBubble(
    text: String,
    images: List<String>,
    resolveImageUrl: (String) -> String,
    onPreviewImage: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            if (images.isNotEmpty()) {
                val resolved = images.map(resolveImageUrl)
                if (resolved.size == 1) {
                    val url = resolved[0]
                    Surface(
                        onClick = { onPreviewImage(url) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        AsyncImage(
                            model = url,
                            contentDescription = "已发送图片",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .widthIn(min = 120.dp, max = 230.dp)
                                .heightIn(min = 90.dp, max = 230.dp),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        resolved.forEach { url ->
                            Surface(
                                onClick = { onPreviewImage(url) },
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = "已发送图片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(120.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (text.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp),
                ) {
                    Text(
                        text,
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 21.5.sp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentMessage(msg: StructuredMessage, hideCot: Boolean, onAction: (String, String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (msg.worked.isNotBlank() || msg.activity.isNotEmpty() || msg.steps.isNotEmpty() || (msg.working && msg.focus.isNotBlank())) {
            WorkedPill(msg, hideCot)
        }
        if (msg.steps.isNotEmpty()) {
            StepsChecklistCard(msg.steps)
        }
        if (msg.text.isNotBlank()) RichMessageView(msg.text)
        msg.changes?.let { ChangesRow(it.summary, it.add, it.del) }
        if (msg.runningTasks > 0) RunningTasksBanner(msg.runningTasks)
        msg.timer?.let { LiveTimerBanner(it) }
        if (msg.actions.isNotEmpty()) ActionBar(msg.actions, onAction)
    }
}

@Composable
private fun RunningTasksBanner(count: Int) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = if (count == 1) "1 个后台任务运行中" else "$count 个后台任务运行中",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WorkedPill(msg: StructuredMessage, hideCot: Boolean) {
    var expanded by remember(hideCot) { mutableStateOf(!hideCot) }
    val hasSteps = msg.activity.isNotEmpty()
    val doneCount = msg.steps.count { it.status == "done" }
    Surface(
        onClick = { if (hasSteps) expanded = !expanded },
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (msg.working) {
                    CircularProgressIndicator(
                        Modifier.size(13.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(8.dp))
                val label = when {
                    msg.working && msg.focus.isNotBlank() -> msg.focus
                    msg.worked.isNotBlank() -> msg.worked
                    msg.working -> "处理中…"
                    else -> "已完成"
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (msg.steps.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                    ) {
                        Text(
                            "$doneCount/${msg.steps.size} 步骤",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                if (hasSteps) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (expanded) "收起步骤" else "展开步骤",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (expanded && hasSteps) {
                Spacer(Modifier.size(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    msg.activity.forEach { step ->
                        Row(verticalAlignment = Alignment.Top) {
                            Box(
                                Modifier
                                    .padding(top = 6.dp)
                                    .size(4.5.dp)
                                    .background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                        RoundedCornerShape(50),
                                    )
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                step.text,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepsChecklistCard(steps: List<StepPlanItem>) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            steps.forEach { step ->
                val isInProgress = step.status == "in_progress"
                val isDone = step.status == "done"
                val isFailed = step.status == "failed"
                val isSkipped = step.status == "skipped"
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Box(Modifier.padding(top = 2.dp)) {
                        when {
                            isInProgress -> CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            isDone -> Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = "已完成",
                                tint = AcceptGreen,
                                modifier = Modifier.size(16.dp),
                            )
                            isFailed -> Icon(
                                Icons.Filled.Cancel,
                                contentDescription = "失败",
                                tint = RejectRed,
                                modifier = Modifier.size(16.dp),
                            )
                            isSkipped -> Icon(
                                Icons.Filled.RemoveCircleOutline,
                                contentDescription = "已跳过",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(16.dp),
                            )
                            else -> Icon(
                                Icons.Filled.RadioButtonUnchecked,
                                contentDescription = "待处理",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            fontWeight = if (isInProgress) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = when {
                            isInProgress -> MaterialTheme.colorScheme.onSurface
                            isFailed -> RejectRed
                            isDone -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTimerBanner(timer: TimerInfo) {
    var nowMs by remember(timer.endAtMs) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(timer.endAtMs) {
        while (System.currentTimeMillis() < timer.endAtMs) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
        nowMs = System.currentTimeMillis()
    }
    val remainingSec = ((timer.endAtMs - nowMs) / 1000L).toInt()
    if (remainingSec <= 0) return

    fun fmtDuration(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return when {
            m > 0 && s > 0 -> "${m}分${s}秒"
            m > 0 -> "${m}分钟"
            else -> "${s}秒"
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Filled.HourglassTop,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "等待 ${fmtDuration(timer.durationSec)} 定时任务，剩余 ${fmtDuration(remainingSec)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ChangesRow(summary: String, add: String?, del: String?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Description, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!add.isNullOrBlank()) Text("+$add", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (!del.isNullOrBlank()) Text("−$del", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ActionBar(actions: List<ActionButton>, onAction: (String, String) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { a ->
            val accept = a.kind == "accept"
            val reject = a.kind == "reject"
            val bg = when {
                accept -> MaterialTheme.colorScheme.primary
                reject -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val fg = when {
                accept -> MaterialTheme.colorScheme.onPrimary
                reject -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val border = when {
                accept -> null
                reject -> BorderStroke(0.8.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
                else -> BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
            }
            Surface(
                onClick = { onAction(a.xpath, a.label) },
                shape = RoundedCornerShape(20.dp),
                color = bg,
                contentColor = fg,
                border = border,
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (accept) {
                        Icon(Icons.Filled.Check, null, modifier = Modifier.size(15.dp))
                    } else if (reject) {
                        Icon(Icons.Filled.Close, null, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        a.label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptCard(
    prompt: AskPrompt,
    onAnswerOption: (String, String?) -> Unit,
    onAnswerOther: (String, String, String?) -> Unit,
    onAnswerSkip: (String) -> Unit,
) {
    var other by remember(prompt.question) { mutableStateOf("") }
    var showOtherInput by remember(prompt.question) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Compact header bar: status dot + title + right-aligned subtle Skip button
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "请选择操作",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                prompt.skipXpath?.let { sx ->
                    Surface(
                        onClick = { onAnswerSkip(sx) },
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Transparent,
                    ) {
                        Text(
                            "跳过",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            if (prompt.question.isNotBlank()) {
                Text(
                    prompt.question,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }

            // Sleek, compact option pills with crisp A/B/C letter badges
            prompt.options.forEachIndexed { idx, opt ->
                val rawLabel = opt.label.trim()
                val isRecommended = rawLabel.contains("Recommended", ignoreCase = true) || rawLabel.contains("推荐")
                val cleanedLabel = rawLabel
                    .replace(Regex("^(\\d+[.)、]\\s*|[A-Za-z][.)、]\\s*)"), "")
                    .replace(Regex("\\s*\\(Recommended\\)\\s*", RegexOption.IGNORE_CASE), " ")
                    .trim()
                    .ifBlank { rawLabel }
                val badge = if (idx < 26) ('A' + idx).toString() else "${idx + 1}"

                Surface(
                    onClick = { onAnswerOption(opt.xpath, prompt.submitXpath) },
                    shape = RoundedCornerShape(11.dp),
                    color = if (isRecommended) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
                    },
                    border = BorderStroke(
                        0.6.dp,
                        if (isRecommended) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(21.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isRecommended) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surface,
                                ),
                        ) {
                            Text(
                                badge,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = if (isRecommended) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            cleanedLabel,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = if (isRecommended) FontWeight.Medium else FontWeight.Normal,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (isRecommended) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    "推荐",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Collapsible ultra-compact "Other / Custom reply" row (zero bulky permanent box!)
            prompt.otherXpath?.let { ox ->
                if (!showOtherInput) {
                    Surface(
                        onClick = { showOtherInput = true },
                        shape = RoundedCornerShape(11.dp),
                        color = Color.Transparent,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Filled.Edit,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                "其他（点此输入自定义回复）",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (other.isEmpty()) {
                                    Text(
                                        "输入自定义回复…",
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    )
                                }
                                BasicTextField(
                                    value = other,
                                    onValueChange = { other = it },
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    maxLines = 3,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Surface(
                                onClick = {
                                    if (other.isNotBlank()) {
                                        onAnswerOther(ox, other.trim(), prompt.submitXpath)
                                        other = ""
                                        showOtherInput = false
                                    }
                                },
                                enabled = other.isNotBlank(),
                                shape = CircleShape,
                                color = if (other.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.size(30.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "发送回复",
                                        tint = if (other.isNotBlank()) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtifactBanner(art: Artifact, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Description, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text(art.title.ifBlank { "产物" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("查看", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ArtifactViewer(art: Artifact, onNav: (String) -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "关闭产物") }
                    Text(art.title.ifBlank { "产物" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    art.prevXpath?.let { IconButton(onClick = { onNav(it) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一个") } }
                    art.nextXpath?.let { IconButton(onClick = { onNav(it) }) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一个") } }
                }
            }
            Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                RichMessageView(art.html)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationSheet(
    state: ChatState,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("历史对话", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Surface(
                    onClick = onNew,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("新建", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (state.conversations.isEmpty()) {
                Text("暂无历史对话", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(state.conversations, key = { it.id }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(c.id) }.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (c.active) {
                                Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)))
                                Spacer(Modifier.width(10.dp))
                            } else {
                                Spacer(Modifier.width(18.dp))
                            }
                            Text(
                                c.title.ifBlank { "无标题" },
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (c.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatInputBar(
    sending: Boolean,
    modelLabel: String,
    effortLabel: String?,
    onOpenModelPicker: () -> Unit,
    onSend: (String, List<Uri>) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var pendingImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(4),
    ) { picked ->
        if (picked.isNotEmpty()) {
            pendingImages = (pendingImages + picked).distinct().take(4)
        }
    }
    val effColor = effortAccentColor(effortLabel)
    val effShort = effortShortZh(effortLabel)
    val effDots = effortLevelIndex(effortLabel)

    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            // GPT-style Model & Reasoning Effort quick pill right above composer
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onOpenModelPicker,
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, effColor.copy(alpha = 0.35f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = effColor,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            modelLabel.ifBlank { "选择模型" },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (effShort.isNotBlank()) {
                            Text(
                                "·",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                effShort,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = effColor,
                            )
                            if (effDots > 0) {
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    for (i in 1..4) {
                                        Box(
                                            Modifier
                                                .size(4.5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (i <= effDots) effColor else MaterialTheme.colorScheme.outlineVariant,
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = "调节模型与推理强度",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            if (pendingImages.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    pendingImages.forEach { uri ->
                        Box(Modifier.size(64.dp)) {
                            AsyncImage(
                                model = uri,
                                contentDescription = "待发送图片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            )
                            Surface(
                                onClick = { pendingImages = pendingImages.filterNot { it == uri } },
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.72f),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                                    .size(20.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "移除图片",
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    enabled = !sending && pendingImages.size < 4,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Icons.Filled.AddPhotoAlternate,
                        contentDescription = "发送图片",
                        tint = if (pendingImages.isNotEmpty()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Spacer(Modifier.width(4.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(if (pendingImages.isNotEmpty()) "添加图片说明（可留空直接发图）…" else "发送消息给智能体…")
                    },
                    shape = RoundedCornerShape(20.dp),
                    maxLines = 5,
                )
                Spacer(Modifier.width(6.dp))
                val canSend = (text.isNotBlank() || pendingImages.isNotEmpty()) && !sending
                IconButton(
                    onClick = {
                        if (canSend) {
                            val imgs = pendingImages
                            val msg = text
                            text = ""
                            pendingImages = emptyList()
                            onSend(msg, imgs)
                        }
                    },
                    enabled = canSend,
                ) {
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    } else {
                        Icon(Icons.AutoMirrored.Filled.Send, "发送", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
