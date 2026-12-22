package de.xyourp.antigravitymobile.ui.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.xyourp.antigravitymobile.net.CurrentConvMetrics
import de.xyourp.antigravitymobile.net.DashboardModelRow
import de.xyourp.antigravitymobile.net.DashboardResponse
import de.xyourp.antigravitymobile.net.HeatmapDay
import de.xyourp.antigravitymobile.net.IcebergDay
import de.xyourp.antigravitymobile.net.PunchHour
import de.xyourp.antigravitymobile.net.QuotaBucketPace
import de.xyourp.antigravitymobile.net.QuotaModelInfo
import de.xyourp.antigravitymobile.net.QuotaResponse
import de.xyourp.antigravitymobile.ui.theme.AcceptGreen
import de.xyourp.antigravitymobile.ui.theme.GitModifiedAmber
import de.xyourp.antigravitymobile.ui.theme.RejectRed
import java.util.Locale

fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", tokens / 1_000_000_000.0)
    tokens >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
    else -> tokens.toString()
}

fun formatUsd(usd: Double): String = when {
    usd >= 100.0 -> String.format(Locale.US, "\$%.0f", usd)
    usd >= 10.0 -> String.format(Locale.US, "\$%.1f", usd)
    else -> String.format(Locale.US, "\$%.2f", usd)
}

@Composable
private fun tierColor(remaining: Int): Color = when {
    remaining >= 70 -> AcceptGreen
    remaining >= 30 -> GitModifiedAmber
    else -> RejectRed
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageSheet(
    quota: QuotaResponse?,
    dashboard: DashboardResponse? = null,
    loading: Boolean,
    onRefresh: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember { mutableStateOf(0) } // 0 = 实时与配额, 1 = 用量仪表盘

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("用量仪表盘", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    dashboard?.quotaPlan?.let { plan ->
                        Text("当前套餐：$plan", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                IconButton(onClick = onRefresh, enabled = !loading) {
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    } else {
                        Icon(Icons.Filled.Refresh, "刷新仪表盘与配额", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // Two-tab segmented control: 实时与配额 | 图表与明细
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TabPill("实时与配额", selected = activeTab == 0, modifier = Modifier.weight(1f)) { activeTab = 0 }
                    TabPill("活动图表与明细", selected = activeTab == 1, modifier = Modifier.weight(1f)) { activeTab = 1 }
                }
            }

            if (loading && dashboard == null && quota == null) {
                Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else if (activeTab == 0) {
                LiveAndQuotaTab(dashboard = dashboard, quota = quota)
            } else {
                AnalyticsChartsTab(dashboard = dashboard)
            }
        }
    }
}

@Composable
private fun TabPill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        modifier = modifier,
    ) {
        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LiveAndQuotaTab(dashboard: DashboardResponse?, quota: QuotaResponse?) {
    // 1) Active conversation real-time card (Speed + Cache + Context)
    dashboard?.current?.let { cur ->
        CurrentConversationCard(cur)
    }

    // 2) Shared Quota & Pace Forecast
    Text("共享额度与消耗预测", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)

    val buckets = dashboard?.quotaBuckets.orEmpty()
    if (buckets.isNotEmpty()) {
        buckets.forEach { b -> QuotaPaceCard(b) }
    } else if (quota?.available == true && quota.models.isNotEmpty()) {
        fallbackBucketsFromQuota(quota.models).forEach { b -> QuotaPaceCard(b) }
    } else {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                dashboard?.quotaError ?: quota?.error ?: "暂未能读取到配额数据，点击右上角刷新重试。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
    }
}

@Composable
private fun CurrentConversationCard(cur: CurrentConvMetrics) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("当前对话实时统计", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "${cur.model} · ${cur.turns} 轮 / ${cur.toolCalls} 工具",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 3 compact KPI pills: Speed (TPS) | Cache Hit | Context Occupancy
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MiniKpi(
                    title = "生成速率",
                    value = if (cur.tps > 0) "${cur.tps} t/s" else "--",
                    sub = if (cur.lastTps > 0) "最近 ${cur.lastTps} t/s" else "等待响应",
                    modifier = Modifier.weight(1f),
                )
                MiniKpi(
                    title = "缓存命中",
                    value = "${cur.cacheHitRate}%",
                    sub = "总计 ${formatCompactTokens(cur.totalTokens)}",
                    modifier = Modifier.weight(1f),
                )
                MiniKpi(
                    title = "上下文占用",
                    value = "${cur.contextPercent}%",
                    sub = "${formatCompactTokens(cur.contextUsed)} / ${formatCompactTokens(cur.contextLimit)}",
                    modifier = Modifier.weight(1f),
                )
            }

            // Context occupancy bar
            val ctxFrac = (cur.contextPercent / 100.0).toFloat().coerceIn(0f, 1f)
            val ctxColor = when {
                cur.contextPercent >= 80 -> RejectRed
                cur.contextPercent >= 55 -> GitModifiedAmber
                else -> MaterialTheme.colorScheme.primary
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("上下文窗口", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "估算费用 ${formatUsd(cur.estimatedCostUsd)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface)) {
                    Box(Modifier.fillMaxWidth(ctxFrac).height(7.dp).clip(RoundedCornerShape(50)).background(ctxColor))
                }
            }

            // Token breakdown row (uncached input / cache read / output)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("新增输入 ${formatCompactTokens(cur.inputTokens)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("缓存读取 ${formatCompactTokens(cur.cacheReadTokens)}", style = MaterialTheme.typography.labelSmall, color = AcceptGreen)
                Text("输出 ${formatCompactTokens(cur.outputTokens)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MiniKpi(title: String, value: String, sub: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, modifier = modifier) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun QuotaPaceCard(b: QuotaBucketPace) {
    val color = tierColor(b.remainingPercent)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Gauge(remaining = b.remainingPercent, color = color)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(b.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Surface(shape = CircleShape, color = color.copy(alpha = 0.16f)) {
                        Text(
                            b.pace,
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface)) {
                    Box(Modifier.fillMaxWidth((b.usedPercent / 100f).coerceIn(0f, 1f)).height(8.dp).clip(RoundedCornerShape(50)).background(color))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("已用 ${b.usedPercent}% · 剩余 ${b.remainingPercent}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!b.resetIn.isNullOrBlank()) {
                        Text("重置：${b.resetIn}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsChartsTab(dashboard: DashboardResponse?) {
    if (dashboard == null) {
        Text("正在加载本地 Token 用量统计…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val ov = dashboard.overview

    // 1) 2x2 Overview KPI Grid
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MiniKpi("累计 Token", formatCompactTokens(ov.totalTokens), "${ov.conversationCount} 对话 / ${ov.turnCount} 轮", Modifier.weight(1f))
        MiniKpi("总缓存命中率", "${ov.cacheHitRate}%", "缓存读 ${formatCompactTokens(ov.cacheReadTokens)}", Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MiniKpi("累计换算金额", formatUsd(ov.totalCostUsd), "按官方 API 阶梯单价", Modifier.weight(1f))
        MiniKpi("近 7 天 / 今日", "${formatUsd(ov.weeklyCostUsd)} / ${formatUsd(ov.todayCostUsd)}", "今日 ${formatCompactTokens(ov.todayTokens)}", Modifier.weight(1f))
    }

    // 2) 84-day Contribution Heatmap (12 weeks x 7 days)
    if (dashboard.heatmap.isNotEmpty()) {
        HeatmapCard(dashboard.heatmap)
    }

    // 3) 14-day Iceberg Chart (New tokens above vs Cache reads below)
    if (dashboard.iceberg.isNotEmpty()) {
        IcebergCard(dashboard.iceberg)
    }

    // 4) 24-hour Activity Punch Card
    if (dashboard.punchCard.isNotEmpty()) {
        PunchCardChart(dashboard.punchCard)
    }

    // 5) Unified Model Breakdown Table
    if (dashboard.models.isNotEmpty()) {
        ModelBreakdownCard(dashboard.models)
    }
}

@Composable
private fun HeatmapCard(days: List<HeatmapDay>) {
    val base = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surface
    val activeDays = days.count { it.tokens > 0 }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("活动热力图（近 12 周）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("活跃 $activeDays 天", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Canvas(Modifier.fillMaxWidth().height(92.dp)) {
                val cols = 12
                val rows = 7
                val gap = 4.dp.toPx()
                val cellW = (size.width - gap * (cols - 1)) / cols
                val cellH = (size.height - gap * (rows - 1)) / rows
                val side = minOf(cellW, cellH)
                val xOff = (size.width - (side * cols + gap * (cols - 1))) / 2f
                days.takeLast(84).forEachIndexed { idx, d ->
                    val col = idx / rows
                    val row = idx % rows
                    val c = when (d.level) {
                        1 -> base.copy(alpha = 0.25f)
                        2 -> base.copy(alpha = 0.50f)
                        3 -> base.copy(alpha = 0.75f)
                        4 -> base
                        else -> empty
                    }
                    drawRoundRect(
                        color = c,
                        topLeft = Offset(xOff + col * (side + gap), row * (side + gap)),
                        size = Size(side, side),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(days.firstOrNull()?.date?.takeLast(5) ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("UTC+8 按日统计", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(days.lastOrNull()?.date?.takeLast(5) ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun IcebergCard(days: List<IcebergDay>) {
    val topColor = MaterialTheme.colorScheme.primary
    val bottomColor = AcceptGreen.copy(alpha = 0.72f)
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val maxNew = days.maxOfOrNull { it.newTokens }?.coerceAtLeast(1L) ?: 1L
    val maxCache = days.maxOfOrNull { it.cacheReadTokens }?.coerceAtLeast(1L) ?: 1L

    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("冰山图（近 14 天）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("上:新增 · 下:缓存读", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Canvas(Modifier.fillMaxWidth().height(110.dp)) {
                val midY = size.height * 0.48f
                val maxBarH = size.height * 0.42f
                drawLine(axisColor, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.dp.toPx())
                val count = days.size.coerceAtLeast(1)
                val gap = 4.dp.toPx()
                val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
                days.forEachIndexed { idx, d ->
                    val x = idx * (barW + gap)
                    val topH = (d.newTokens.toFloat() / maxNew.toFloat()) * maxBarH
                    val botH = (d.cacheReadTokens.toFloat() / maxCache.toFloat()) * maxBarH
                    if (topH > 1f) {
                        drawRoundRect(
                            color = topColor,
                            topLeft = Offset(x, midY - topH),
                            size = Size(barW, topH),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        )
                    }
                    if (botH > 1f) {
                        drawRoundRect(
                            color = bottomColor,
                            topLeft = Offset(x, midY + 1.dp.toPx()),
                            size = Size(barW, botH),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(days.firstOrNull()?.label ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("峰值新增 ${formatCompactTokens(maxNew)} · 峰值缓存 ${formatCompactTokens(maxCache)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(days.lastOrNull()?.label ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PunchCardChart(hours: List<PunchHour>) {
    val dotColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surface
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("24 小时活跃打孔卡", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val peak = hours.maxByOrNull { it.tokens }
                Text(
                    if (peak != null && peak.tokens > 0) "高峰 ${peak.hour}:00" else "暂无数据",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Canvas(Modifier.fillMaxWidth().height(44.dp)) {
                val cols = 24
                val step = size.width / cols
                val cy = size.height / 2f
                val maxR = (step * 0.42f).coerceAtMost(size.height * 0.44f)
                hours.take(24).forEachIndexed { idx, h ->
                    val cx = step * idx + step / 2f
                    drawCircle(trackColor, radius = 2.dp.toPx(), center = Offset(cx, cy))
                    if (h.intensity > 0.0) {
                        val r = (maxR * h.intensity.toFloat()).coerceAtLeast(2.5.dp.toPx())
                        drawCircle(dotColor.copy(alpha = (0.35f + 0.65f * h.intensity.toFloat()).coerceIn(0f, 1f)), radius = r, center = Offset(cx, cy))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("00:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("06:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("12:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("18:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("23:00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ModelBreakdownCard(models: List<DashboardModelRow>) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("按模型消耗明细（含缓存率与换算金额）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            models.forEachIndexed { idx, m ->
                if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(m.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(formatUsd(m.costUsd), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("总 ${formatCompactTokens(m.totalTokens)} (${m.turns} 轮)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("缓存率 ${m.cacheHitRate}%", style = MaterialTheme.typography.labelSmall, color = AcceptGreen, fontWeight = FontWeight.Medium)
                    }
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surface)) {
                        Box(Modifier.fillMaxWidth((m.cacheHitRate / 100.0).toFloat().coerceIn(0f, 1f)).height(5.dp).clip(RoundedCornerShape(50)).background(AcceptGreen))
                    }
                }
            }
        }
    }
}

private fun fallbackBucketsFromQuota(models: List<QuotaModelInfo>): List<QuotaBucketPace> {
    val map = linkedMapOf<String, QuotaBucketPace>()
    for (m in models) {
        val lower = m.name.lowercase()
        val key = when {
            listOf("claude", "opus", "sonnet", "haiku", "anthropic", "gpt", "openai").any { lower.contains(it) } ->
                if (lower.contains("week") || lower.contains("每周")) "Claude / GPT · 每周" else "Claude / GPT · 5小时"
            else ->
                if (lower.contains("week") || lower.contains("每周")) "Gemini · 每周" else "Gemini · 5小时"
        }
        val rem = m.remainingPercent.coerceIn(0, 100)
        val prev = map[key]
        if (prev == null || rem < prev.remainingPercent) {
            map[key] = QuotaBucketPace(
                name = key,
                remainingPercent = rem,
                usedPercent = 100 - rem,
                resetIn = m.resetIn ?: prev?.resetIn,
                tier = if (rem >= 70) "green" else if (rem >= 30) "yellow" else "red",
                pace = if (rem >= 70) "充裕" else if (rem >= 35) "平稳" else if (rem >= 15) "消耗偏快" else "即将耗尽",
            )
        }
    }
    return map.values.toList()
}

/** Circular remaining-quota gauge with the percentage in the centre. */
@Composable
private fun Gauge(remaining: Int, color: Color) {
    val pct = remaining.coerceIn(0, 100)
    val track = MaterialTheme.colorScheme.surface
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(64.dp)) {
            val stroke = 7.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(inset, inset)
            drawArc(track, 0f, 360f, false, topLeft = topLeft, size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(color, -90f, 360f * (pct / 100f), false, topLeft = topLeft, size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text("$pct%", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
    }
}
